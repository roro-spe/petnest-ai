package com.petnest.admin;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** 按夜计费：房型基础价 + 日期覆盖规则，逐夜生成价格快照。 */
@Service
public class PricingService {
    static final ZoneId STORE_ZONE = ZoneId.of("Asia/Shanghai");
    private final JdbcTemplate jdbc;
    private final Clock clock;

    public PricingService(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public record NightPrice(LocalDate night, Long basePriceCents, Long priceRuleId, String ruleNote, long priceCents) {}
    public record Snapshot(long roomTypeId, String roomTypeName, LocalDate arrival, LocalDate departure,
                           List<NightPrice> nights, long totalCents) {}

    public Snapshot quote(long slotId, LocalDate arrival, LocalDate departure, boolean rejectExpired) {
        if (arrival == null || departure == null || !departure.isAfter(arrival) || ChronoUnit.DAYS.between(arrival, departure) > 365) {
            throw new BookingService.Failure(422, "INVALID_DATE_RANGE");
        }
        if (rejectExpired && !departure.isAfter(LocalDate.now(clock.withZone(STORE_ZONE)))) {
            throw new BookingService.Failure(422, "INVALID_DATE_RANGE");
        }
        var slots = jdbc.queryForList("""
                select s.id, t.id room_type_id, t.name room_type_name, t.base_price_cents
                from pn_slot s join pn_room r on r.id=s.room_id join pn_room_type t on t.id=r.room_type_id
                where s.id=? and s.enabled=true and r.active=true and t.active=true
                """, slotId);
        if (slots.isEmpty()) throw new BookingService.Failure(409, "SLOT_UNAVAILABLE");
        var row = slots.get(0);
        long roomTypeId = ((Number) row.get("room_type_id")).longValue();
        String roomTypeName = row.get("room_type_name").toString();
        Long base = row.get("base_price_cents") == null ? null : ((Number) row.get("base_price_cents")).longValue();
        List<NightPrice> nights = new ArrayList<>();
        long total = 0;
        for (LocalDate night = arrival; night.isBefore(departure); night = night.plusDays(1)) {
            var rules = jdbc.queryForList("""
                    select id, price_cents, note from pn_price_rule
                    where room_type_id=? and start_date<=? and end_date>=?
                    order by priority desc, id desc limit 1
                    """, roomTypeId, night, night);
            Long ruleId = null;
            String ruleNote = null;
            long price;
            if (!rules.isEmpty()) {
                var rule = rules.get(0);
                ruleId = ((Number) rule.get("id")).longValue();
                ruleNote = rule.get("note") == null ? null : rule.get("note").toString();
                price = ((Number) rule.get("price_cents")).longValue();
            } else if (base != null && base > 0) {
                price = base;
            } else {
                throw new BookingService.Failure(422, "PRICE_NOT_CONFIGURED");
            }
            nights.add(new NightPrice(night, base, ruleId, ruleNote, price));
            total += price;
        }
        return new Snapshot(roomTypeId, roomTypeName, arrival, departure, nights, total);
    }
}
