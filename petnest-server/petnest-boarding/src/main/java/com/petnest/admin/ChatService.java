package com.petnest.admin;

import java.nio.charset.StandardCharsets;
import java.util.*;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

/**
 * 自建主人客服：后端确定只读工具与检索范围，店规回答由 Spring AI 基于引用生成；
 * 不依赖 Dify 等外部编排平台。数据库事实（库存/订单/照护）由后端查询并返回结构化结果。
 */
@Service
public class ChatService {
    final CareService care;
    final AiWorkflow jobs;
    final AiProviders config;
    final KnowledgeService knowledge;
    final BookingController bookings;
    final CareController records;
    final ObjectMapper json;
    final SessionTokens tokens;

    public ChatService(CareService care, AiWorkflow jobs, AiProviders config, KnowledgeService knowledge,
            BookingController bookings, CareController records, ObjectMapper json, SessionTokens tokens) {
        this.care = care;
        this.jobs = jobs;
        this.config = config;
        this.knowledge = knowledge;
        this.bookings = bookings;
        this.records = records;
        this.json = json;
        this.tokens = tokens;
    }

    public record Message(String conversationId, String message, String petId, String arrival, String departure,
            String tool, String orderId, String date) {}

    long actor(Authentication a) {
        return care.db.queryForObject("select id from pn_account where username=? and enabled=true", Long.class, a.getName());
    }

    long owner(Authentication a) {
        var rows = care.db.queryForList("select o.id from pn_owner o join pn_account a on a.id=o.account_id where a.username=? and o.active=true and a.enabled=true", Long.class, a.getName());
        if (rows.isEmpty()) throw CareService.fail(404, "NOT_FOUND");
        return rows.get(0);
    }

    Map<String, Object> session(Authentication a, String hash, String id) {
        var rows = care.db.queryForList("select * from pn_chat_session where id=? and owner_id=? and auth_hash=?", id, owner(a), hash);
        if (rows.isEmpty()) throw CareService.fail(404, "NOT_FOUND");
        return rows.get(0);
    }

    String write(Object value) {
        try { return json.writeValueAsString(value); } catch (Exception e) { throw new IllegalStateException(e); }
    }

    Map<String, String> context(String value) {
        try { return json.readValue(value, new TypeReference<Map<String, String>>() {}); } catch (Exception e) { throw new IllegalStateException(e); }
    }

    /** 只读工具白名单；ownerId 永远由当前认证身份确定，模型/客户端不能指定他人。 */
    public Object tool(Authentication a, HttpServletRequest req, String tool, Map<String, String> args) {
        owner(a);
        try {
            return switch (tool) {
                case "findAvailableSlots" -> bookings.availability(req, a, args.get("petId"), args.get("arrival"), args.get("departure")).getBody();
                case "readMyOrder" -> bookings.get(req, a, Long.parseLong(args.get("orderId"))).getBody();
                case "readMyPetCare" -> Map.of("records", records.records(a, Long.parseLong(args.get("orderId")), args.get("date")).getBody(),
                        "reports", records.reports(a, Long.parseLong(args.get("orderId")), args.get("date")).getBody());
                case "findPolicy" -> knowledge.search(args.get("query"));
                default -> throw CareService.fail(422, "UNKNOWN_TOOL");
            };
        } catch (NumberFormatException e) {
            throw CareService.fail(422, "INVALID_TOOL_ARGUMENTS");
        }
    }

    public Map<String, Object> history(Authentication a, String authHash, String id) {
        session(a, authHash, id);
        return Map.of("conversationId", id, "messages",
                care.db.queryForList("select question,answer,source,citations,created_at from pn_chat_message where session_id=? order by id", id));
    }

    public Map<String, Object> send(Authentication a, HttpServletRequest req, String bearer, String key, Message body) {
        return send(a,req,bearer,key,body,null);
    }

    Map<String,Object> send(Authentication a,HttpServletRequest req,String bearer,String key,Message body,java.util.function.Consumer<String> emit){
        if (body.message() == null || body.message().isBlank() || body.message().length() > 2000)
            throw CareService.fail(422, "INVALID_MESSAGE");
        if (body.conversationId() != null && !body.conversationId().isBlank() && !body.conversationId().matches("[a-f0-9-]{36}"))
            throw CareService.fail(422, "INVALID_CONVERSATION");
        for (String value : List.of(Objects.toString(body.petId(), ""), Objects.toString(body.orderId(), "")))
            if (!value.isBlank() && !value.matches("[1-9][0-9]{0,18}")) throw CareService.fail(422, "INVALID_TOOL_ARGUMENTS");
        for (String value : List.of(Objects.toString(body.arrival(), ""), Objects.toString(body.departure(), ""), Objects.toString(body.date(), "")))
            if (!value.isBlank() && value.length() != 10) throw CareService.fail(422, "INVALID_DATE");
        long actor = actor(a), owner = owner(a);
        String authHash = tokens.fingerprint(bearer);
        var ticket = jobs.reserve(actor, "CHAT", key, jobs.hash(body));
        if (ticket.result() != null) {
            var row = care.db.queryForMap("select * from pn_chat_message where id=?", ticket.result());
            session(a, authHash, row.get("session_id").toString());
            return answer(row);
        }
        try {
            String id = body.conversationId() == null || body.conversationId().isBlank()
                    ? UUID.nameUUIDFromBytes((actor + ":" + key).getBytes(StandardCharsets.UTF_8)).toString()
                    : body.conversationId();
            var current = care.tx.execute(s -> {
                care.booking.lock("select id from pn_account where id=? for update", actor);
                if (body.conversationId() == null || body.conversationId().isBlank()) {
                    if (care.db.queryForObject("select count(*) from pn_chat_session where id=?", Long.class, id) == 0)
                        care.db.update("insert into pn_chat_session(id,owner_id,auth_hash,context_json) values(?,?,?,'{}')", id, owner, authHash);
                }
                return session(a, authHash, id);
            });
            var ctx = context(current.get("context_json").toString());
            for (var field : Map.of("petId", Objects.toString(body.petId(), ""), "arrival", Objects.toString(body.arrival(), ""),
                    "departure", Objects.toString(body.departure(), ""), "orderId", Objects.toString(body.orderId(), ""),
                    "date", Objects.toString(body.date(), "")).entrySet()) {
                if (!field.getValue().isBlank()) ctx.put(field.getKey(), field.getValue());
            }
            var matcher = java.util.regex.Pattern.compile("\\d{4}-\\d{2}-\\d{2}").matcher(body.message());
            var dates = new ArrayList<String>();
            while (matcher.find()) dates.add(matcher.group());
            if (dates.size() >= 2) { ctx.put("arrival", dates.get(0)); ctx.put("departure", dates.get(1)); }

            String selected = body.tool();
            if (selected != null && selected.isBlank()) selected = null;
            if (selected == null && config.liveChat()) selected=config.chooseTool(body.message(),ctx.getOrDefault("tool","无"));
            if (selected == null) {
                if (java.util.stream.Stream.of("取消", "退订", "撤销", "清洁", "消毒", "交接", "接送", "入店准备", "物品").anyMatch(body.message()::contains)) selected = "findPolicy";
                else if (body.message().contains("房") || body.message().contains("库存")) selected = "findAvailableSlots";
                else if (body.message().contains("照护") || body.message().contains("日报")) selected = "readMyPetCare";
                else if (body.message().contains("我的订单")) selected = "readMyOrder";
                else if (!dates.isEmpty() && "findAvailableSlots".equals(ctx.get("tool"))) selected = "findAvailableSlots";
                else selected = "findPolicy";
            }
            ctx.put("tool", selected);
            ctx.put("query", body.message());
            Object result;
            String text;
            List<?> citations = List.of();
            if (selected.equals("findAvailableSlots") && (!ctx.containsKey("petId") || !ctx.containsKey("arrival") || !ctx.containsKey("departure"))) {
                text = "请选择本人宠物，并补充入住和离店日期；确认日期后我会重新查询实时库存。";
                result = Map.of("needs", List.of("petId", "arrival", "departure"));
            } else if ((selected.equals("readMyOrder") || selected.equals("readMyPetCare")) && !ctx.containsKey("orderId")) {
                text = "请选择本人订单后查询。";
                result = Map.of("needs", List.of("orderId"));
            } else {
                result = tool(a, req, selected, ctx);
                if (selected.equals("findPolicy")) {
                    citations = (List<?>) result;
                    text = citations.isEmpty() ? "暂无可靠的店规依据，请联系门店核实。"
                            : ((List<Map<String, Object>>) citations).stream().map(c -> c.get("text").toString()).reduce((x, y) -> x + "\n" + y).orElse("");
                } else if (selected.equals("findAvailableSlots")) {
                    text = "已实时查询符合日期的本人宠物可售房位，请查看结果；如需预订，请前往预订页面确认。";
                } else {
                    text = "已查询本人数据，请查看结果。";
                }
            }
            boolean needs = result instanceof Map<?, ?> map && map.containsKey("needs");
            boolean noEvidence = selected.equals("findPolicy") && citations.isEmpty();
            String source;
            if (config.demo() && !config.liveChat()) {
                source = "LOCAL_RULES";
            } else if (needs) {
                source = "NEEDS_INPUT";
            } else if (noEvidence) {
                source = "NO_EVIDENCE";
            } else if (selected.equals("findPolicy")) {
                // 自建 RAG：仅把已授权检索到的店规引用和本会话上下文交给模型，由模型组织回答；
                // 引用与事实仍由后端提供，模型不得自行补充店规、费用、库存或健康结论。
                text = selfBuiltPolicyAnswer(id, body.message(), citations, ctx,emit);
                source = "SPRING_AI";
            } else {
                // 库存/订单/照护的结构化结果已经由后端查询，文本保持确定性，避免模型改写事实。
                source = "BACKEND";
            }
            String finalText = text;
            List<?> finalCitations = citations;
            Object finalResult = result;
            return care.tx.execute(s -> {
                if (care.db.update("update pn_chat_session set context_json=?,version=version+1 where id=? and version=?",
                        write(ctx), id, current.get("version")) != 1) throw CareService.fail(409, "CONVERSATION_CHANGED");
                String response = write(Map.of("text", finalText, "result", finalResult));
                care.db.update("insert into pn_chat_message(session_id,request_key,request_hash,question,answer,source,citations) values(?,?,?,?,?,?,?)",
                        id, key, jobs.hash(body), body.message(), response, source, write(finalCitations));
                long message = care.db.queryForObject("select id from pn_chat_message where session_id=? and request_key=?", Long.class, id, key);
                jobs.finish(ticket, message);
                return answer(care.db.queryForMap("select * from pn_chat_message where id=?", message));
            });
        } catch (RuntimeException e) {
            jobs.failed(ticket, e);
            throw e;
        }
    }

    /** 使用当前会话最近消息作为多轮上下文，只发送给模型必要字段；不携带令牌、手机号或账号。 */
    private String selfBuiltPolicyAnswer(String sessionId, String question, List<?> citations, Map<String, String> ctx,java.util.function.Consumer<String> emit) {
        var history = new ArrayList<Map<String, String>>();
        var rows = care.db.queryForList("select question,answer from pn_chat_message where session_id=? order by id desc limit 6", sessionId);
        Collections.reverse(rows);
        for (var row : rows) {
            String answerText = "";
            try { answerText = json.readTree(row.get("answer").toString()).path("text").asText(""); } catch (Exception ignored) {}
            if (answerText.length() > 800) answerText = answerText.substring(0, 800);
            history.add(Map.of("question", row.get("question").toString(), "answer", answerText));
        }
        var safeContext = new LinkedHashMap<String, String>();
        for (String key : List.of("petId", "arrival", "departure", "orderId", "date", "tool")) {
            String value = ctx.get(key);
            if (value != null && !value.isBlank()) safeContext.put(key, value);
        }
        var input = new LinkedHashMap<String, Object>();
        input.put("question", question);
        input.put("citations", citations);
        input.put("history", history);
        input.put("context", safeContext);
        if(emit!=null){
            String streamed=config.streamPolicy(input,emit);
            if(streamed.isBlank()) throw CareService.fail(502,"INVALID_AI_OUTPUT");
            return streamed;
        }
        var out = config.generate("CHAT", input);
        String answer = out == null ? "" : out.path("answer").asText("");
        if (answer.isBlank() || answer.length() > 4000) throw CareService.fail(502, "INVALID_AI_OUTPUT");
        return answer.strip();
    }

    Map<String, Object> answer(Map<String, Object> row) {
        try {
            return Map.of("conversationId", row.get("session_id"), "source", row.get("source"),
                    "answer", json.readTree(row.get("answer").toString()), "citations", json.readTree(row.get("citations").toString()));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
