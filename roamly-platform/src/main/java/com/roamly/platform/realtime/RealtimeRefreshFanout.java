package com.roamly.platform.realtime;

import com.roamly.platform.event.RealtimeRefreshEvent;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.concurrent.ConcurrentHashMap;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Fans committed refresh hints out to every live platform instance and deduplicates locally. */
@Component
@ConditionalOnProperty(name = "ray.realtime.redis-fanout-enabled", havingValue = "true")
public final class RealtimeRefreshFanout implements MessageListener {
    public static final String CHANNEL = "roamly:platform:realtime-refresh";
    private static final long DEDUP_TTL_MILLIS = 10 * 60 * 1000L;
    private static final int MAX_DEDUP_ENTRIES = 10_000;
    private static final Logger log = LoggerFactory.getLogger(RealtimeRefreshFanout.class);
    private final StringRedisTemplate redis;
    private final AdminSseSessionRegistry sessions;
    private final MerchantWebSocketSessionRegistry merchantSessions;
    private final byte[] secret;
    private final ConcurrentHashMap<String, Long> delivered = new ConcurrentHashMap<>();
    private final JsonMapper json = JsonMapper.builder().build();

    public RealtimeRefreshFanout(StringRedisTemplate redis, AdminSseSessionRegistry sessions,
            MerchantWebSocketSessionRegistry merchantSessions,
            @Value("${ray.realtime.redis-fanout-secret}") String secret) {
        if (secret == null || secret.length() < 32) {
            throw new IllegalArgumentException("Realtime refresh fanout secret is too short");
        }
        this.redis = redis;
        this.sessions = sessions;
        this.merchantSessions = merchantSessions;
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
    }

    /** Re-publishing a committed duplicate is safe because every instance deduplicates the eventId in memory. */
    public void publish(RealtimeRefreshEvent refresh) {
        validate(refresh);
        String occurredAt = refresh.occurredAt().toString();
        FanoutMessage message = new FanoutMessage(refresh.eventId(), refresh.type(), refresh.resourceId(),
            refresh.shopId(), occurredAt, sign(refresh.eventId(), refresh.type(), refresh.resourceId(),
                refresh.shopId(), occurredAt));
        try {
            Long receivers = redis.convertAndSend(CHANNEL, json.writeValueAsString(message));
            if (receivers == null || receivers < 1) {
                throw new IllegalStateException("No platform realtime fanout subscriber");
            }
        } catch (IllegalStateException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IllegalStateException("Platform realtime fanout publish failed", exception);
        }
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        try {
            FanoutMessage payload = json.readValue(
                new String(message.getBody(), StandardCharsets.UTF_8), FanoutMessage.class);
            RealtimeRefreshEvent refresh = validate(payload);
            if (firstLocalDelivery(refresh.eventId())) {
                sessions.broadcast(refresh);
                merchantSessions.broadcast(refresh);
            }
        } catch (Exception exception) {
            log.warn("[平台实时事件] Redis刷新通知被拒绝，failureType={}",
                exception.getClass().getSimpleName());
        }
    }

    private RealtimeRefreshEvent validate(FanoutMessage message) {
        if (message == null || message.eventId() == null || message.eventId().isBlank()
                || message.eventId().length() > 128 || message.occurredAt() == null) {
            throw new IllegalArgumentException("Invalid realtime fanout message");
        }
        RealtimeRefreshEvent refresh = RealtimeRefreshEvent.of(message.eventId(), message.type(),
            message.resourceId(), message.shopId(), LocalDateTime.parse(message.occurredAt()));
        validate(refresh);
        String expected = sign(message.eventId(), message.type(), message.resourceId(),
            message.shopId(), message.occurredAt());
        byte[] actual = message.signature() == null ? new byte[0]
            : message.signature().getBytes(StandardCharsets.US_ASCII);
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII), actual)) {
            throw new IllegalArgumentException("Invalid realtime fanout signature");
        }
        return refresh;
    }

    private void validate(RealtimeRefreshEvent refresh) {
        if (refresh == null || refresh.eventId().isBlank() || refresh.eventId().length() > 128
                || refresh.resourceId().isBlank() || refresh.resourceId().length() > 64
                || refresh.shopId() != null && !refresh.shopId().matches("[1-9][0-9]{0,18}")) {
            throw new IllegalArgumentException("Invalid realtime refresh fanout event");
        }
    }

    private boolean firstLocalDelivery(String eventId) {
        long now = System.currentTimeMillis();
        boolean[] first = {false};
        delivered.compute(eventId, (ignored, expiresAt) -> {
            if (expiresAt == null || expiresAt <= now) {
                first[0] = true;
                return now + DEDUP_TTL_MILLIS;
            }
            return expiresAt;
        });
        if (delivered.size() > MAX_DEDUP_ENTRIES) {
            delivered.entrySet().removeIf(entry -> entry.getValue() <= now);
        }
        return first[0];
    }

    private String sign(String eventId, String type, String resourceId, String shopId, String occurredAt) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            String body = String.join("\n", eventId, type, resourceId,
                shopId == null ? "" : shopId, occurredAt);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(
                mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException("Realtime refresh fanout signing failed", exception);
        }
    }

    private record FanoutMessage(String eventId, String type, String resourceId, String shopId,
                                  String occurredAt, String signature) { }
}
