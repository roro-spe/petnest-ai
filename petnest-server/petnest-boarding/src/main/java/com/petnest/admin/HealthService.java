package com.petnest.admin;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** C 阶段：宠物健康档案与疫苗/驱虫有效期；仅整理已有信息，不自动拒单或下医疗结论。 */
@Service
public class HealthService {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final Set<String> TYPES = Set.of("VACCINE", "DEWORM");
    private static final Set<String> ALERT_STATES = Set.of("EXPIRED", "DUE_SOON", "MISSING");
    private static final int MAX_ATTACHMENT_BYTES = 5 * 1024 * 1024;
    private static final int MAX_ATTACHMENTS_PER_PET = 20;
    private static final String[] FIELDS = {"medicalHistory", "allergyHistory", "medicationNotes", "behaviorRestrictions", "emergencyContactName", "emergencyContactPhone"};
    private static final String[] LABELS = {"既往病史", "过敏史", "用药说明", "行为禁忌", "紧急联系人", "紧急联系电话"};
    private static final String[] COLS = {"medical_history", "allergy_history", "medication_notes", "behavior_restrictions", "emergency_contact_name", "emergency_contact_phone"};
    private final JdbcTemplate db;
    private final Clock clock;
    private final Environment env;
    private final CareObjects objects;
    private final ObjectMapper json;

    public HealthService(JdbcTemplate db, Clock clock, Environment env, CareObjects objects, ObjectMapper json) {
        this.db = db; this.clock = clock; this.env = env; this.objects = objects; this.json = json;
    }

    public record HealthInput(String medicalHistory, String allergyHistory, String medicationNotes,
            String behaviorRestrictions, String emergencyContactName, String emergencyContactPhone, Long version) {}
    public record RecordInput(String recordType, String name, String performedOn, String validUntil, String note) {}
    public record AttachmentFile(String fileName, String contentType, byte[] bytes) {}

    public void requireAccess(long petId, Long ownerScope) {
        var rows = db.queryForList("select p.owner_id from pn_pet p join pn_owner o on o.id=p.owner_id join pn_account a on a.id=o.account_id where p.id=? and p.active=true and o.active=true and a.enabled=true", petId);
        if (rows.isEmpty() || (ownerScope != null && ((Number) rows.get(0).get("owner_id")).longValue() != ownerScope)) {
            throw new BookingService.Failure(404, "NOT_FOUND");
        }
    }

    public Map<String, Object> view(long petId, Long ownerScope) {
        requireAccess(petId, ownerScope);
        var pet = db.queryForMap("select id,name,species from pn_pet where id=?", petId);
        var healthRows = db.queryForList("select * from pn_pet_health where pet_id=?", petId);
        var out = new LinkedHashMap<String, Object>();
        out.put("petId", String.valueOf(petId));
        out.put("petName", pet.get("name"));
        out.put("species", pet.get("species"));
        Long version = 0L;
        for (int i = 0; i < FIELDS.length; i++) {
            Object v = healthRows.isEmpty() ? null : healthRows.get(0).get(COLS[i]);
            out.put(FIELDS[i], v);
        }
        if (!healthRows.isEmpty()) version = ((Number) healthRows.get(0).get("version")).longValue();
        out.put("version", version);
        LocalDate today = LocalDate.now(clock.withZone(ZONE));
        var records = new ArrayList<Map<String, Object>>();
        var byType = new HashMap<String, LocalDate>();
        for (var row : db.queryForList("select * from pn_pet_health_record where pet_id=? order by record_type, valid_until desc, id desc", petId)) {
            var item = new LinkedHashMap<String, Object>();
            String type = row.get("record_type").toString();
            LocalDate validUntil = LocalDate.parse(row.get("valid_until").toString());
            long daysLeft = ChronoUnit.DAYS.between(today, validUntil);
            boolean valid = daysLeft >= 0;
            item.put("id", row.get("id").toString());
            item.put("recordType", type);
            item.put("name", row.get("name"));
            item.put("performedOn", row.get("performed_on").toString());
            item.put("validUntil", validUntil.toString());
            item.put("note", row.get("note"));
            item.put("status", valid ? "VALID" : "EXPIRED");
            item.put("daysLeft", daysLeft);
            item.put("expiringSoon", daysLeft >= 0 && daysLeft <= 30);
            records.add(item);
            byType.merge(type, validUntil, (latest, candidate) -> latest.isAfter(candidate) ? latest : candidate);
        }
        out.put("records", records);
        var attachments = new ArrayList<Map<String, Object>>();
        for (var row : db.queryForList("""
                select a.id,a.record_id,a.file_name,a.content_type,a.size_bytes,a.created_at,u.display_name uploader_name
                from pn_pet_health_attachment a join pn_account u on u.id=a.uploader_id
                where a.pet_id=? order by a.created_at desc, a.id desc
                """, petId)) {
            var item = new LinkedHashMap<String, Object>();
            item.put("id", row.get("id").toString());
            item.put("recordId", row.get("record_id") == null ? null : row.get("record_id").toString());
            item.put("fileName", row.get("file_name"));
            item.put("contentType", row.get("content_type"));
            item.put("sizeBytes", ((Number) row.get("size_bytes")).longValue());
            item.put("uploaderName", row.get("uploader_name"));
            item.put("createdAt", ((Timestamp) row.get("created_at")).toInstant().toString());
            attachments.add(item);
        }
        out.put("attachments", attachments);
        var status = new LinkedHashMap<String, Object>();
        var warnings = new ArrayList<String>();
        for (String type : List.of("VACCINE", "DEWORM")) {
            String state = validity(byType.get(type), today);
            if ("MISSING".equals(state)) {
                warnings.add(("VACCINE".equals(type) ? "缺少疫苗记录" : "缺少驱虫记录"));
            } else if ("EXPIRED".equals(state)) {
                warnings.add(("VACCINE".equals(type) ? "疫苗已过期" : "驱虫已过期"));
            }
            status.put("DEWORM".equals(type) ? "deworming" : "vaccine", state);
        }
        out.put("status", status);
        var missing = new ArrayList<String>();
        if (blank(out.get("allergyHistory"))) missing.add("过敏史");
        if (blank(out.get("medicalHistory"))) missing.add("既往病史");
        if (blank(out.get("medicationNotes"))) missing.add("用药说明");
        if (blank(out.get("behaviorRestrictions"))) missing.add("行为禁忌");
        if (blank(out.get("emergencyContactName"))) missing.add("紧急联系人");
        if (blank(out.get("emergencyContactPhone"))) missing.add("紧急联系电话");
        out.put("missingFields", missing);
        out.put("warnings", warnings);
        return out;
    }

    /** 员工入住核验摘要，仅包含必要提示；疫苗与驱虫分别按最晚有效期判断。 */
    Map<Long, Map<String, Object>> checkInSummaries(Collection<Long> petIds) {
        if (petIds.isEmpty()) return Map.of();
        LocalDate today = LocalDate.now(clock.withZone(ZONE));
        var rows = new NamedParameterJdbcTemplate(db).queryForList("""
                select p.id,h.allergy_history,h.behavior_restrictions,v.valid_until vaccine_until,d.valid_until deworm_until
                from pn_pet p left join pn_pet_health h on h.pet_id=p.id
                left join (
                    select pet_id,max(valid_until) valid_until from pn_pet_health_record
                    where record_type='VACCINE' and pet_id in (:ids) group by pet_id
                ) v on v.pet_id=p.id
                left join (
                    select pet_id,max(valid_until) valid_until from pn_pet_health_record
                    where record_type='DEWORM' and pet_id in (:ids) group by pet_id
                ) d on d.pet_id=p.id
                where p.id in (:ids)
                """, Map.of("ids", petIds));
        var summaries = new HashMap<Long, Map<String, Object>>();
        for (var row : rows) {
            var states = List.of(validity(healthDate(row.get("vaccine_until")), today), validity(healthDate(row.get("deworm_until")), today));
            int expired = java.util.Collections.frequency(states, "EXPIRED");
            int missing = java.util.Collections.frequency(states, "MISSING");
            var summary = new LinkedHashMap<String, Object>();
            summary.put("status", expired > 0 ? "EXPIRED" : missing > 0 ? "MISSING" : "VALID");
            summary.put("expiredCount", expired);
            summary.put("missingCount", missing);
            summary.put("allergyNote", row.get("allergy_history"));
            summary.put("tabooNote", row.get("behavior_restrictions"));
            summaries.put(((Number) row.get("id")).longValue(), summary);
        }
        return summaries;
    }

    private static LocalDate healthDate(Object value) {
        return value == null ? null : LocalDate.parse(value.toString());
    }

    private static String validity(LocalDate validUntil, LocalDate today) {
        return validUntil == null ? "MISSING" : validUntil.isBefore(today) ? "EXPIRED" : "VALID";
    }

    private boolean blank(Object value) { return value == null || value.toString().isBlank(); }

    @Transactional
    public Map<String, Object> save(long petId, long actorId, HealthInput input) {
        requireAccess(petId, null);
        if (input == null || input.version() == null || input.version() < 0) throw new BookingService.Failure(422, "INVALID_REQUEST");
        String[] values = {trim(input.medicalHistory(), 1000), trim(input.allergyHistory(), 500), trim(input.medicationNotes(), 500),
                trim(input.behaviorRestrictions(), 500), trim(input.emergencyContactName(), 64), trim(input.emergencyContactPhone(), 32)};
        if (input.medicalHistory() != null && input.medicalHistory().length() > 1000
                || input.allergyHistory() != null && input.allergyHistory().length() > 500
                || input.medicationNotes() != null && input.medicationNotes().length() > 500
                || input.behaviorRestrictions() != null && input.behaviorRestrictions().length() > 500
                || input.emergencyContactName() != null && input.emergencyContactName().length() > 64
                || input.emergencyContactPhone() != null && input.emergencyContactPhone().length() > 32) {
            throw new BookingService.Failure(422, "INVALID_REQUEST");
        }
        if (db.queryForList("select id from pn_account where id=? and enabled=true for update", actorId).isEmpty()) {
            throw new BookingService.Failure(401, "UNAUTHORIZED");
        }
        var existing = db.queryForList("select * from pn_pet_health where pet_id=? for update", petId);
        Timestamp ts = now();
        var before = new LinkedHashMap<String, String>();
        var after = new LinkedHashMap<String, String>();
        var changed = new ArrayList<String>();
        for (int i = 0; i < FIELDS.length; i++) {
            Object oldValue = existing.isEmpty() ? null : existing.get(0).get(COLS[i]);
            String oldText = oldValue == null ? null : oldValue.toString();
            if (!Objects.equals(oldText, values[i])) {
                changed.add(LABELS[i]);
                before.put(LABELS[i], oldText == null ? "" : oldText);
                after.put(LABELS[i], values[i] == null ? "" : values[i]);
            }
        }
        if (existing.isEmpty()) {
            if (input.version() != 0) throw new BookingService.Failure(409, "VERSION_CONFLICT");
            db.update("insert into pn_pet_health(pet_id,medical_history,allergy_history,medication_notes,behavior_restrictions,emergency_contact_name,emergency_contact_phone,updated_by,updated_at,version) values(?,?,?,?,?,?,?,?,?,1)",
                    petId, values[0], values[1], values[2], values[3], values[4], values[5], actorId, ts);
        } else {
            long current = ((Number) existing.get(0).get("version")).longValue();
            if (current != input.version()) throw new BookingService.Failure(409, "VERSION_CONFLICT");
            db.update("update pn_pet_health set medical_history=?,allergy_history=?,medication_notes=?,behavior_restrictions=?,emergency_contact_name=?,emergency_contact_phone=?,updated_by=?,updated_at=?,version=version+1 where pet_id=?",
                    values[0], values[1], values[2], values[3], values[4], values[5], actorId, ts, petId);
        }
        if (!changed.isEmpty()) {
            boolean created = existing.isEmpty();
            log(petId, actorId, ts, "HEALTH", String.valueOf(petId), created ? "CREATE" : "UPDATE",
                    (created ? "首次填写健康信息：" : "修改健康信息：") + String.join("、", changed), before, after);
        }
        return view(petId, null);
    }

    private String trim(String value, int max) {
        if (value == null) return null;
        String stripped = value.strip();
        if (stripped.length() > max) throw new BookingService.Failure(422, "INVALID_REQUEST");
        return stripped.isEmpty() ? null : stripped;
    }

    private String typeLabel(String recordType) { return "VACCINE".equals(recordType) ? "疫苗" : "驱虫"; }

    @Transactional
    public Map<String, Object> addRecord(long petId, long actorId, RecordInput input) {
        requireAccess(petId, null);
        if (input == null || input.recordType() == null || !TYPES.contains(input.recordType())
                || input.name() == null || input.name().isBlank() || input.name().length() > 64
                || input.performedOn() == null || input.validUntil() == null
                || (input.note() != null && input.note().length() > 300)) {
            throw new BookingService.Failure(422, "INVALID_REQUEST");
        }
        LocalDate performed, valid;
        try { performed = LocalDate.parse(input.performedOn()); valid = LocalDate.parse(input.validUntil()); }
        catch (RuntimeException e) { throw new BookingService.Failure(422, "INVALID_REQUEST"); }
        if (valid.isBefore(performed)) throw new BookingService.Failure(422, "INVALID_REQUEST");
        var keys = new GeneratedKeyHolder();
        LocalDate p = performed, v = valid;
        String name = input.name().strip();
        String note = input.note() == null || input.note().isBlank() ? null : input.note().strip();
        db.update(c -> {
            var s = c.prepareStatement("insert into pn_pet_health_record(pet_id,record_type,name,performed_on,valid_until,note,created_by) values(?,?,?,?,?,?,?)", new String[]{"id"});
            s.setLong(1, petId);
            s.setString(2, input.recordType());
            s.setString(3, name);
            s.setObject(4, p);
            s.setObject(5, v);
            s.setString(6, note);
            s.setLong(7, actorId);
            return s;
        }, keys);
        long recordId = keys.getKey().longValue();
        var after = new LinkedHashMap<String, String>();
        after.put("类型", typeLabel(input.recordType()));
        after.put("名称", name);
        after.put("执行日期", performed.toString());
        after.put("有效期至", valid.toString());
        after.put("备注", note == null ? "" : note);
        log(petId, actorId, now(), "RECORD", String.valueOf(recordId), "ADD_RECORD",
                "新增" + typeLabel(input.recordType()) + "记录：" + name + "（有效期至 " + valid + "）", null, after);
        var out = new LinkedHashMap<String, Object>();
        out.put("id", String.valueOf(recordId));
        out.put("petId", String.valueOf(petId));
        return out;
    }

    @Transactional
    public void deleteRecord(long petId, long actorId, long recordId) {
        requireAccess(petId, null);
        var rows = db.queryForList("select * from pn_pet_health_record where id=? and pet_id=?", recordId, petId);
        if (rows.isEmpty()) throw new BookingService.Failure(404, "NOT_FOUND");
        var row = rows.get(0);
        long attached = db.queryForObject("select count(*) from pn_pet_health_attachment where record_id=?", Long.class, recordId);
        db.update("delete from pn_pet_health_record where id=? and pet_id=?", recordId, petId);
        var before = new LinkedHashMap<String, String>();
        String type = row.get("record_type").toString();
        before.put("类型", typeLabel(type));
        before.put("名称", row.get("name").toString());
        before.put("执行日期", row.get("performed_on").toString());
        before.put("有效期至", row.get("valid_until").toString());
        before.put("备注", row.get("note") == null ? "" : row.get("note").toString());
        log(petId, actorId, now(), "RECORD", String.valueOf(recordId), "DELETE_RECORD",
                "删除" + typeLabel(type) + "记录：" + row.get("name") + "（有效期至 " + row.get("valid_until") + "）"
                        + (attached > 0 ? "，同时删除 " + attached + " 个附件" : ""), before, null);
    }

    /** 全局健康提醒看板：按宠物与疫苗/驱虫项目汇总已过期、即将到期、未填写。 */
    public Map<String, Object> overview(int windowDays, String status, String type, int page, int size) {
        if (windowDays < 1 || windowDays > 365 || page < 1 || page > 1000 || size < 1 || size > 50) {
            throw new BookingService.Failure(422, "INVALID_REQUEST");
        }
        String state = status == null || status.isBlank() ? null : status;
        String recordType = type == null || type.isBlank() ? null : type;
        if ((state != null && !ALERT_STATES.contains(state)) || (recordType != null && !TYPES.contains(recordType))) {
            throw new BookingService.Failure(422, "INVALID_REQUEST");
        }
        LocalDate today = LocalDate.now(clock.withZone(ZONE));
        var pets = db.queryForList("""
                select p.id pet_id,p.name pet_name,p.species,o.id owner_id,o.phone owner_phone,a.display_name owner_name,a.username owner_account
                from pn_pet p join pn_owner o on o.id=p.owner_id join pn_account a on a.id=o.account_id
                where p.active=true and o.active=true and a.enabled=true and a.account_type='OWNER' order by p.id
                """);
        var latest = new HashMap<String, Map<String, Object>>();
        for (var row : db.queryForList("""
                select r.id,r.pet_id,r.record_type,r.name,r.valid_until
                from pn_pet_health_record r join pn_pet p on p.id=r.pet_id join pn_owner o on o.id=p.owner_id join pn_account a on a.id=o.account_id
                where p.active=true and o.active=true and a.enabled=true and a.account_type='OWNER'
                order by r.valid_until desc, r.id desc
                """)) {
            latest.putIfAbsent(row.get("pet_id") + ":" + row.get("record_type"), row);
        }
        var rows = new ArrayList<Map<String, Object>>();
        for (var pet : pets) {
            long petId = ((Number) pet.get("pet_id")).longValue();
            for (String recordTypeValue : List.of("VACCINE", "DEWORM")) {
                if (recordType != null && !recordType.equals(recordTypeValue)) continue;
                var row = latest.get(petId + ":" + recordTypeValue);
                String stateValue;
                Long daysLeft = null;
                if (row == null) {
                    stateValue = "MISSING";
                } else {
                    LocalDate validUntil = LocalDate.parse(row.get("valid_until").toString());
                    daysLeft = ChronoUnit.DAYS.between(today, validUntil);
                    if (daysLeft < 0) stateValue = "EXPIRED";
                    else if (daysLeft <= windowDays) stateValue = "DUE_SOON";
                    else continue;
                }
                var item = new LinkedHashMap<String, Object>();
                item.put("petId", String.valueOf(petId));
                item.put("petName", pet.get("pet_name"));
                item.put("species", pet.get("species"));
                item.put("ownerId", pet.get("owner_id").toString());
                item.put("ownerName", pet.get("owner_name"));
                item.put("ownerAccount", pet.get("owner_account"));
                item.put("ownerPhone", pet.get("owner_phone") == null ? null : pet.get("owner_phone").toString());
                item.put("recordType", recordTypeValue);
                item.put("typeLabel", typeLabel(recordTypeValue));
                item.put("status", stateValue);
                item.put("latestRecordId", row == null ? null : row.get("id").toString());
                item.put("latestRecordName", row == null ? null : row.get("name").toString());
                item.put("latestValidUntil", row == null ? null : row.get("valid_until").toString());
                item.put("daysLeft", daysLeft);
                rows.add(item);
            }
        }
        rows.sort((a, b) -> {
            int rank = Integer.compare(stateRank(a.get("status").toString()), stateRank(b.get("status").toString()));
            if (rank != 0) return rank;
            long leftA = a.get("daysLeft") == null ? Long.MAX_VALUE : ((Number) a.get("daysLeft")).longValue();
            long leftB = b.get("daysLeft") == null ? Long.MAX_VALUE : ((Number) b.get("daysLeft")).longValue();
            int byDays = Long.compare(leftA, leftB);
            if (byDays != 0) return byDays;
            int byPet = a.get("petName").toString().compareTo(b.get("petName").toString());
            return byPet != 0 ? byPet : a.get("recordType").toString().compareTo(b.get("recordType").toString());
        });
        long expired = rows.stream().filter(r -> "EXPIRED".equals(r.get("status"))).count();
        long dueSoon = rows.stream().filter(r -> "DUE_SOON".equals(r.get("status"))).count();
        long missing = rows.stream().filter(r -> "MISSING".equals(r.get("status"))).count();
        var filtered = state == null ? rows : rows.stream().filter(r -> state.equals(r.get("status"))).toList();
        int from = Math.min((page - 1) * size, filtered.size());
        int to = Math.min(from + size, filtered.size());
        var out = new LinkedHashMap<String, Object>();
        out.put("windowDays", windowDays);
        out.put("today", today.toString());
        out.put("page", page);
        out.put("size", size);
        out.put("total", filtered.size());
        out.put("summary", Map.of("total", rows.size(), "expired", expired, "dueSoon", dueSoon, "missing", missing));
        out.put("items", new ArrayList<>(filtered.subList(from, to)));
        return out;
    }

    private int stateRank(String state) {
        return switch (state) {
            case "EXPIRED" -> 0;
            case "DUE_SOON" -> 1;
            default -> 2;
        };
    }

    @Transactional
    public Map<String, Object> addAttachment(long petId, long actorId, Long recordId, String originalName, byte[] bytes) {
        requireAccess(petId, null);
        if (db.queryForList("select id from pn_account where id=? and enabled=true", actorId).isEmpty()) {
            throw new BookingService.Failure(401, "UNAUTHORIZED");
        }
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_ATTACHMENT_BYTES) {
            throw new BookingService.Failure(422, "INVALID_IMAGE");
        }
        String mime = detectImage(bytes);
        String displayName = cleanFileName(originalName);
        String recordLabel = null;
        if (recordId != null) {
            var rows = db.queryForList("select record_type,name from pn_pet_health_record where id=? and pet_id=?", recordId, petId);
            if (rows.isEmpty()) throw new BookingService.Failure(422, "INVALID_RECORD");
            recordLabel = typeLabel(rows.get(0).get("record_type").toString()) + "记录：" + rows.get(0).get("name");
        }
        long existing = db.queryForObject("select count(*) from pn_pet_health_attachment where pet_id=?", Long.class, petId);
        if (existing >= MAX_ATTACHMENTS_PER_PET) throw new BookingService.Failure(422, "ATTACHMENT_LIMIT");
        boolean cloud = objects != null && objects.enabled();
        // 生产环境必须启用对象存储；非生产（演示/测试）允许落本地库。
        if (!cloud && env.acceptsProfiles(Profiles.of("prod"))) {
            throw new BookingService.Failure(503, "PROVIDER_NOT_CONFIGURED");
        }
        String id = UUID.randomUUID().toString();
        Timestamp ts = now();
        String key = cloud ? objects.putHealth(id, bytes, mime) : null;
        db.update("insert into pn_pet_health_attachment(id,pet_id,record_id,uploader_id,file_name,content_type,size_bytes,payload,object_key,created_at) values(?,?,?,?,?,?,?,?,?,?)",
                id, petId, recordId, actorId, displayName, mime, bytes.length, cloud ? new byte[0] : bytes, key, ts);
        var after = new LinkedHashMap<String, String>();
        after.put("文件名", displayName);
        after.put("类型", mime);
        after.put("大小", bytes.length + " 字节");
        after.put("关联记录", recordId == null ? "检查单（不关联具体记录）" : recordLabel);
        log(petId, actorId, ts, "ATTACHMENT", id, "ADD_ATTACHMENT",
                "上传附件：" + displayName + (recordId == null ? "" : "（关联" + recordLabel + "）"), null, after);
        var out = new LinkedHashMap<String, Object>();
        out.put("id", id);
        out.put("petId", String.valueOf(petId));
        out.put("recordId", recordId == null ? null : String.valueOf(recordId));
        out.put("fileName", displayName);
        out.put("contentType", mime);
        out.put("sizeBytes", (long) bytes.length);
        out.put("createdAt", ts.toInstant().toString());
        return out;
    }

    public AttachmentFile readAttachment(long petId, String attachmentId, Long ownerScope) {
        requireAccess(petId, ownerScope);
        var rows = db.queryForList("select file_name,content_type,payload,object_key from pn_pet_health_attachment where id=? and pet_id=?", attachmentId, petId);
        if (rows.isEmpty()) throw new BookingService.Failure(404, "NOT_FOUND");
        var row = rows.get(0);
        byte[] bytes = row.get("object_key") == null ? (byte[]) row.get("payload") : objects.read(row.get("object_key").toString());
        return new AttachmentFile(row.get("file_name").toString(), row.get("content_type").toString(), bytes);
    }

    @Transactional
    public void deleteAttachment(long petId, long actorId, String attachmentId) {
        requireAccess(petId, null);
        var rows = db.queryForList("select file_name from pn_pet_health_attachment where id=? and pet_id=?", attachmentId, petId);
        if (rows.isEmpty()) throw new BookingService.Failure(404, "NOT_FOUND");
        String fileName = rows.get(0).get("file_name").toString();
        db.update("delete from pn_pet_health_attachment where id=? and pet_id=?", attachmentId, petId);
        var before = new LinkedHashMap<String, String>();
        before.put("文件名", fileName);
        log(petId, actorId, now(), "ATTACHMENT", attachmentId, "DELETE_ATTACHMENT", "删除附件：" + fileName, before, null);
    }

    public Map<String, Object> history(long petId, int page, int size) {
        requireAccess(petId, null);
        if (page < 1 || page > 1000 || size < 1 || size > 50) throw new BookingService.Failure(422, "INVALID_REQUEST");
        long total = db.queryForObject("select count(*) from pn_pet_health_change where pet_id=?", Long.class, petId);
        var items = new ArrayList<Map<String, Object>>();
        for (var row : db.queryForList("""
                select c.*, a.display_name changed_by_name from pn_pet_health_change c join pn_account a on a.id=c.changed_by
                where c.pet_id=? order by c.id desc limit ? offset ?
                """, petId, size, (page - 1) * size)) {
            var item = new LinkedHashMap<String, Object>();
            item.put("id", row.get("id").toString());
            item.put("action", row.get("action"));
            item.put("entityType", row.get("entity_type"));
            item.put("entityId", row.get("entity_id"));
            item.put("summary", row.get("summary"));
            item.put("before", parseMap(row.get("before_json")));
            item.put("after", parseMap(row.get("after_json")));
            item.put("changedBy", row.get("changed_by").toString());
            item.put("changedByName", row.get("changed_by_name"));
            item.put("changedAt", ((Timestamp) row.get("changed_at")).toInstant().toString());
            items.add(item);
        }
        var out = new LinkedHashMap<String, Object>();
        out.put("page", page);
        out.put("size", size);
        out.put("total", total);
        out.put("items", items);
        return out;
    }

    private Map<String, String> parseMap(Object value) {
        if (value == null) return null;
        try { return json.readValue(value.toString(), new TypeReference<LinkedHashMap<String, String>>() {}); }
        catch (IOException e) { return null; }
    }

    private String detectImage(byte[] bytes) {
        String mime;
        if (bytes.length > 8 && bytes[0] == (byte) 0x89 && bytes[1] == 0x50 && bytes[2] == 0x4e && bytes[3] == 0x47) mime = "image/png";
        else if (bytes.length > 3 && bytes[0] == (byte) 0xff && bytes[1] == (byte) 0xd8 && bytes[2] == (byte) 0xff) mime = "image/jpeg";
        else throw new BookingService.Failure(422, "INVALID_IMAGE");
        try (var input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            if (input == null) throw new BookingService.Failure(422, "INVALID_IMAGE");
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw new BookingService.Failure(422, "INVALID_IMAGE");
            var reader = readers.next();
            try {
                reader.setInput(input);
                if ((long) reader.getWidth(0) * reader.getHeight(0) > 20_000_000L || reader.read(0) == null) {
                    throw new BookingService.Failure(422, "INVALID_IMAGE");
                }
            } finally {
                reader.dispose();
            }
        } catch (IOException e) {
            throw new BookingService.Failure(422, "INVALID_IMAGE");
        }
        return mime;
    }

    private String cleanFileName(String name) {
        String value = name == null ? "" : name.replace('\\', '/');
        int slash = value.lastIndexOf('/');
        if (slash >= 0) value = value.substring(slash + 1);
        value = value.strip();
        if (value.isEmpty()) value = "attachment";
        if (value.length() > 180) throw new BookingService.Failure(422, "INVALID_REQUEST");
        return value;
    }

    private Timestamp now() { return Timestamp.from(clock.instant().truncatedTo(ChronoUnit.SECONDS)); }

    private void log(long petId, long actorId, Timestamp ts, String entityType, String entityId, String action,
                     String summary, Map<String, String> before, Map<String, String> after) {
        String beforeJson = null;
        String afterJson = null;
        try {
            if (before != null) beforeJson = json.writeValueAsString(before);
            if (after != null) afterJson = json.writeValueAsString(after);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        db.update("insert into pn_pet_health_change(pet_id,entity_type,entity_id,action,summary,before_json,after_json,changed_by,changed_at) values(?,?,?,?,?,?,?,?,?)",
                petId, entityType, entityId, action, summary, beforeJson, afterJson, actorId, ts);
    }
}
