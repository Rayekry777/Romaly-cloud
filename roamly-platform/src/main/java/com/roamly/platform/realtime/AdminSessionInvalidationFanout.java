package com.roamly.platform.realtime;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Set;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Fans a committed administrator-session invalidation out to every live platform instance. */
@Component
@ConditionalOnProperty(name = "ray.realtime.redis-fanout-enabled", havingValue = "true")
public final class AdminSessionInvalidationFanout implements MessageListener {
    public static final String CHANNEL = "roamly:platform:admin-session-invalidation";
    private static final Set<String> REASONS = Set.of(
        "LOGOUT", "PASSWORD_CHANGED", "ROLE_CHANGED", "ACCOUNT_DISABLED", "PASSWORD_RESET");
    private static final Logger log = LoggerFactory.getLogger(AdminSessionInvalidationFanout.class);
    private final StringRedisTemplate redis;
    private final AdminSseSessionRegistry sessions;
    private final byte[] secret;
    private final JsonMapper json = JsonMapper.builder().build();

    public AdminSessionInvalidationFanout(StringRedisTemplate redis, AdminSseSessionRegistry sessions,
            @Value("${ray.realtime.redis-fanout-secret}") String secret) {
        if (secret == null || secret.length() < 32) {
            throw new IllegalArgumentException("Administrator session fanout secret is too short");
        }
        this.redis = redis;
        this.sessions = sessions;
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
    }

    /** Requires at least one live subscriber so RocketMQ can retry an unavailable fan-out path. */
    public void publish(String eventId, String adminId, String reason) {
        validateFields(eventId, adminId, reason);
        FanoutMessage message = new FanoutMessage(eventId, adminId, reason, sign(eventId, adminId, reason));
        try {
            Long receivers = redis.convertAndSend(CHANNEL, json.writeValueAsString(message));
            if (receivers == null || receivers < 1) {
                throw new IllegalStateException("No platform session fanout subscriber");
            }
        } catch (IllegalStateException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IllegalStateException("Platform session fanout publish failed", exception);
        }
    }

    /** Redis Pub/Sub is internal and transient; invalid payloads are rejected without exposing their body. */
    @Override
    public void onMessage(Message message, byte[] pattern) {
        try {
            FanoutMessage invalidation = json.readValue(
                new String(message.getBody(), StandardCharsets.UTF_8), FanoutMessage.class);
            validate(invalidation);
            sessions.disconnectAdmin(invalidation.adminId());
        } catch (Exception exception) {
            log.warn("[管理员会话] Redis失效通知被拒绝，failureType={}",
                exception.getClass().getSimpleName());
        }
    }

    private void validate(FanoutMessage message) {
        if (message == null) {
            throw new IllegalArgumentException("Invalid administrator session fanout message");
        }
        validateFields(message.eventId(), message.adminId(), message.reason());
        byte[] expected = sign(message.eventId(), message.adminId(), message.reason())
            .getBytes(StandardCharsets.US_ASCII);
        byte[] actual = message.signature() == null ? new byte[0]
            : message.signature().getBytes(StandardCharsets.US_ASCII);
        if (!MessageDigest.isEqual(expected, actual)) {
            throw new IllegalArgumentException("Invalid administrator session fanout signature");
        }
    }

    private void validateFields(String eventId, String adminId, String reason) {
        if (eventId == null || eventId.isBlank() || eventId.length() > 128 || adminId == null
                || !adminId.matches("[1-9][0-9]{0,18}") || !REASONS.contains(reason)) {
            throw new IllegalArgumentException("Invalid administrator session fanout message");
        }
    }

    private String sign(String eventId, String adminId, String reason) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            byte[] body = (eventId + "\n" + adminId + "\n" + reason).getBytes(StandardCharsets.UTF_8);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(body));
        } catch (Exception exception) {
            throw new IllegalStateException("Administrator session fanout signing failed", exception);
        }
    }

    private record FanoutMessage(String eventId, String adminId, String reason, String signature) { }
}
