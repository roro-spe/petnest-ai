package com.petnest.admin;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** SSE 实时通知连接管理：按收件人类型与编号维护长连接，向在线客户端推送新通知。 */
@Component
public class SseNotificationHub {
    private static final long TIMEOUT_MS = 30 * 60 * 1000L;
    private final Map<String, List<SseEmitter>> emitters = new ConcurrentHashMap<>();

    private String key(String recipientType, long recipientId) {
        return recipientType + ":" + recipientId;
    }

    public SseEmitter subscribe(String recipientType, long recipientId) {
        String key = key(recipientType, recipientId);
        SseEmitter emitter = new SseEmitter(TIMEOUT_MS);
        emitters.computeIfAbsent(key, k -> new CopyOnWriteArrayList<>()).add(emitter);
        Runnable cleanup = () -> remove(key, emitter);
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(e -> cleanup.run());
        try {
            synchronized (emitter) {
                emitter.send(SseEmitter.event().name("connected").data(Map.of(
                        "recipientType", recipientType, "recipientId", String.valueOf(recipientId))));
            }
        } catch (IOException | RuntimeException e) {
            cleanup.run();
        }
        return emitter;
    }

    public boolean publish(String recipientType, long recipientId, Object payload) {
        String key = key(recipientType, recipientId);
        List<SseEmitter> list = emitters.get(key);
        if (list == null || list.isEmpty()) return false;
        boolean sent = false;
        for (SseEmitter emitter : list) {
            try {
                synchronized (emitter) {
                    emitter.send(SseEmitter.event().name("notification").id(String.valueOf(System.nanoTime())).data(payload));
                }
                sent = true;
            } catch (IOException | RuntimeException e) {
                remove(key, emitter);
                try { emitter.completeWithError(e); } catch (RuntimeException ignored) { }
            }
        }
        return sent;
    }

    public int connectionCount(String recipientType, long recipientId) {
        List<SseEmitter> list = emitters.get(key(recipientType, recipientId));
        return list == null ? 0 : list.size();
    }

    private void remove(String key, SseEmitter emitter) {
        List<SseEmitter> list = emitters.get(key);
        if (list != null) {
            list.remove(emitter);
            if (list.isEmpty()) emitters.remove(key, list);
        }
    }

    @PreDestroy
    public void closeAll() {
        for (String key : List.copyOf(emitters.keySet())) {
            List<SseEmitter> list = emitters.remove(key);
            if (list == null) continue;
            for (SseEmitter emitter : list) {
                try { emitter.complete(); } catch (RuntimeException ignored) { }
            }
        }
    }
}
