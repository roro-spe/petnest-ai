package com.petnest.admin;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** D1 定时提醒：临近离店、照护到期、异常跟进、健康疫苗/驱虫到期提醒与失败通知重试；基于事件键去重。 */
@Component
@ConditionalOnProperty(name = "petnest.notification.scheduling-enabled", havingValue = "true", matchIfMissing = true)
public class NotificationScheduler {
    private static final Logger log = LoggerFactory.getLogger(NotificationScheduler.class);
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private final JdbcTemplate db;
    private final NotificationService notifications;
    private final Clock clock;
    private final NotificationDeliveryService deliveries;
    private final int healthReminderDays;

    public NotificationScheduler(JdbcTemplate db, NotificationService notifications, Clock clock) {
        this(db, notifications, clock, null, 30);
    }

    @Autowired
    public NotificationScheduler(JdbcTemplate db, NotificationService notifications, Clock clock,
            NotificationDeliveryService deliveries,
            @Value("${petnest.health.expiry-reminder-days:30}") int healthReminderDays) {
        this.db = db;
        this.notifications = notifications;
        this.clock = clock;
        this.deliveries = deliveries;
        this.healthReminderDays = healthReminderDays >= 1 && healthReminderDays <= 365 ? healthReminderDays : 30;
    }

    @Scheduled(initialDelayString = "${petnest.notification.initial-delay-ms:8000}",
            fixedDelayString = "${petnest.notification.interval-ms:60000}")
    public void run() {
        try {
            remindDepartures();
            remindCareTasks();
            remindIncidentFollowUps();
            remindHealthExpiry();
            if (deliveries != null) deliveries.retryDue();
        } catch (RuntimeException e) {
            log.warn("Notification scheduler failed: {}", e.getClass().getSimpleName());
        }
    }

    public void remindDepartures() {
        LocalDate tomorrow = LocalDate.now(clock.withZone(ZONE)).plusDays(1);
        var rows = db.queryForList("""
                select o.id,o.order_no,o.owner_id,o.departure,p.name pet_name
                from pn_order o join pn_pet p on p.id=o.pet_id
                where o.status='CHECKED_IN' and o.departure=?
                """, tomorrow);
        for (var row : rows) {
            long orderId = ((Number) row.get("id")).longValue();
            long ownerId = ((Number) row.get("owner_id")).longValue();
            notifications.notifyOwner(ownerId, "DEPARTURE_REMINDER:" + orderId + ":" + row.get("departure"), "DEPARTURE",
                    "临近离店提醒", "宠物 " + row.get("pet_name") + " 的订单 " + row.get("order_no") + " 预计 " + row.get("departure") + " 离店，请提前安排接回。", orderId);
        }
    }

    public void remindCareTasks() {
        Timestamp now = Timestamp.from(clock.instant().truncatedTo(ChronoUnit.SECONDS));
        var rows = db.queryForList("""
                select t.id,t.order_id,t.item_code,t.scheduled_at,o.order_no,p.name pet_name,i.label
                from pn_care_task t join pn_order o on o.id=t.order_id join pn_pet p on p.id=o.pet_id
                join pn_care_plan_item i on i.order_id=t.order_id and i.code=t.item_code
                where o.status='CHECKED_IN' and t.status in ('PENDING','NEEDS_REVIEW') and t.scheduled_at<=?
                order by t.scheduled_at limit 50
                """, now);
        for (var row : rows) {
            long taskId = ((Number) row.get("id")).longValue();
            long orderId = ((Number) row.get("order_id")).longValue();
            notifications.notifyStaff("CARE_DUE:" + taskId, "CARE_DUE", "照护任务到期",
                    "订单 " + row.get("order_no") + "（" + row.get("pet_name") + "）的 " + row.get("label") + " 任务已到执行时间。", orderId);
        }
    }

    /** 异常跟进到期提醒：优先提醒责任人，未分配时提醒全部在岗员工；按异常与跟进时间去重。 */
    public void remindIncidentFollowUps() {
        Timestamp now = Timestamp.from(clock.instant().truncatedTo(ChronoUnit.SECONDS));
        var rows = db.queryForList("""
                select i.id,i.order_id,i.handler_id,i.follow_up_at,o.order_no,p.name pet_name
                from pn_care_incident i join pn_order o on o.id=i.order_id join pn_pet p on p.id=i.pet_id
                where i.status in ('OPEN','FOLLOWING') and i.follow_up_at is not null and i.follow_up_at<=?
                order by i.follow_up_at limit 50
                """, now);
        for (var row : rows) {
            long incidentId = ((Number) row.get("id")).longValue();
            Long orderId = row.get("order_id") == null ? null : ((Number) row.get("order_id")).longValue();
            String eventKey = "INCIDENT_FOLLOW_UP:" + incidentId + ":" + ((Timestamp) row.get("follow_up_at")).toInstant();
            String body = "订单 " + row.get("order_no") + "（" + row.get("pet_name") + "）的异常记录已到跟进时间，请及时处理。";
            if (row.get("handler_id") != null) {
                notifications.notify("STAFF", ((Number) row.get("handler_id")).longValue(), eventKey, "INCIDENT_DUE", "异常跟进到期提醒", body, orderId);
            } else {
                notifications.notifyStaff(eventKey, "INCIDENT_DUE", "异常跟进到期提醒", body, orderId);
            }
        }
    }

    /** 健康档案到期提醒：按每只宠物每个项目的最新记录，提前 N 天提醒即将到期，过期后提醒一次；主人与员工同时收到。 */
    public void remindHealthExpiry() {
        LocalDate today = LocalDate.now(clock.withZone(ZONE));
        var rows = db.queryForList("""
                select p.id pet_id,p.name pet_name,p.owner_id,r.id record_id,r.record_type,r.name record_name,r.valid_until
                from pn_pet p join pn_owner o on o.id=p.owner_id and o.active=true
                join pn_account a on a.id=o.account_id and a.enabled=true and a.account_type='OWNER'
                join pn_pet_health_record r on r.pet_id=p.id
                where p.active=true
                order by p.id, r.record_type, r.valid_until desc, r.id desc
                """);
        var seen = new java.util.HashSet<String>();
        for (var row : rows) {
            long petId = ((Number) row.get("pet_id")).longValue();
            String type = String.valueOf(row.get("record_type"));
            if (!seen.add(petId + ":" + type)) continue;
            long recordId = ((Number) row.get("record_id")).longValue();
            long ownerId = ((Number) row.get("owner_id")).longValue();
            String petName = String.valueOf(row.get("pet_name"));
            LocalDate validUntil = LocalDate.parse(row.get("valid_until").toString());
            long daysLeft = ChronoUnit.DAYS.between(today, validUntil);
            if (daysLeft > healthReminderDays) continue;
            String label = "VACCINE".equals(type) ? "疫苗" : "驱虫";
            String recordName = row.get("record_name") == null ? label : String.valueOf(row.get("record_name"));
            String eventKey;
            String title;
            String body;
            String staffTail;
            if (daysLeft < 0) {
                eventKey = "HEALTH_EXPIRED:" + recordId + ":" + validUntil;
                title = "宠物" + label + "已过期";
                body = "宠物 " + petName + " 的" + label + "记录「" + recordName + "」已于 " + validUntil + " 到期（已过期 " + (-daysLeft) + " 天），请尽快补种或更新健康档案。";
                staffTail = "已过期 " + (-daysLeft) + " 天";
            } else {
                eventKey = "HEALTH_DUE_SOON:" + recordId + ":" + validUntil;
                title = "宠物" + label + "即将到期";
                body = daysLeft == 0
                        ? "宠物 " + petName + " 的" + label + "记录「" + recordName + "」今天到期，请尽快安排补种或更新健康档案。"
                        : "宠物 " + petName + " 的" + label + "记录「" + recordName + "」将于 " + validUntil + " 到期（剩余 " + daysLeft + " 天），请提前安排。";
                staffTail = daysLeft == 0 ? "今天到期" : "将在 " + daysLeft + " 天后到期";
            }
            notifications.notifyOwner(ownerId, eventKey, "HEALTH", title, body, null);
            notifications.notifyStaff(eventKey, "HEALTH", "健康档案到期提醒",
                    "宠物 " + petName + " 的" + label + "记录「" + recordName + "」" + staffTail + "，请跟进提醒主人。", null);
        }
    }
}
