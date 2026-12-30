package com.petnest.admin;

import java.util.Map;

/** 外部通知渠道发送器：失败结果会写入投递记录并由重试任务按退避时间再次发送。 */
public interface NotificationExternalSender {
    String channel();

    SendResult send(String recipientType, long recipientId, Map<String, Object> payload);

    record SendResult(String status, String error) {
        public static SendResult sent() { return new SendResult("SENT", null); }
        public static SendResult skipped(String error) { return new SendResult("SKIPPED", error); }
        public static SendResult failed(String error) { return new SendResult("FAILED", error); }
    }
}
