package com.roamly.platform;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** 管理端SSE会话注册表；连接仅用于刷新提示，不修改业务事实。 */
@Slf4j
@Component
public class AdminSseSessionRegistry {
    private final Map<String, Subscription> subscriptions = new ConcurrentHashMap<>();

    /** 注册无服务端超时的事件流，并在各种终止回调中移除本地会话。 */
    public SseEmitter register(String adminId, java.util.Collection<String> permissions) {
        String sessionId = UUID.randomUUID().toString();
        SseEmitter emitter = new SseEmitter(0L);
        Subscription subscription = new Subscription(adminId, emitter, Set.copyOf(permissions));
        subscriptions.put(sessionId, subscription);
        Runnable remove = () -> subscriptions.remove(sessionId);
        emitter.onCompletion(remove);
        emitter.onTimeout(() -> {
            remove.run();
            emitter.complete();
        });
        emitter.onError(ignored -> remove.run());
        return emitter;
    }

    /** 关闭指定管理员在本实例的全部事件流。 */
    public void disconnectAdmin(String adminId) {
        subscriptions.forEach((sessionId, subscription) -> {
            if (adminId.equals(subscription.adminId()) && subscriptions.remove(sessionId, subscription)) {
                subscription.emitter().complete();
            }
        });
    }

    /** 每25秒发送注释心跳，并移除已断开的客户端。 */
    @Scheduled(fixedDelayString = "${ray.realtime.sse-heartbeat-interval-ms:25000}")
    public void heartbeat() {
        subscriptions.entrySet().removeIf(entry -> {
            try {
                entry.getValue().emitter().send(SseEmitter.event().comment("keepalive"));
                return false;
            } catch (IOException | IllegalStateException exception) {
                log.debug("[管理端实时事件] 心跳发现SSE连接已断开，会话={}", entry.getKey());
                return true;
            }
        });
    }

    int activeSessionCount() {
        return subscriptions.size();
    }

    private record Subscription(String adminId, SseEmitter emitter, Set<String> permissions) {}
}
