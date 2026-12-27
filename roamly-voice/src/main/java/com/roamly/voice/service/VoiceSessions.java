package com.roamly.voice.service;

import com.google.gson.Gson;
import com.roamly.voice.exception.BusinessException;
import com.roamly.voice.service.dialogue.Dialogue;
import com.roamly.voice.service.dialogue.Dialogue.*;

import jakarta.validation.constraints.*;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.*;

/** 以服务端登录身份隔离会话。相同轮次回放同一份响应。 */
@Service
@lombok.RequiredArgsConstructor
public class VoiceSessions {
    private final StringRedisTemplate redis;
    private final BusinessTools tools;
    private final IntentModel model;
    private static final Duration TTL = Duration.ofMinutes(30);
    private static final Gson JSON = new Gson();

    @Value("${voice.enabled:false}")
    private boolean enabled;

    @Value("${voice.audio.enabled:false}")
    private boolean audio;

    @Value("${voice.api-key:}")
    private String key;

    @Value("${voice.namespace:roamly}")
    private String namespace;

    public record Open(
            @Pattern(regexp = "[a-f0-9-]{36}") String sessionId,
            @Size(max = 32) String cityCode,
            @DecimalMin("-180") @DecimalMax("180") Double longitude,
            @DecimalMin("-90") @DecimalMax("90") Double latitude,
            @Pattern(regexp = "SHOP|PRODUCT|ORDER|VOUCHER") String sourceType,
            @Pattern(regexp = "[1-9][0-9]{0,18}") String sourceId) {}

    public record Opened(String sessionId, String ticket, boolean audio, long contextVersion) {}

    public record Input(
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{1,64}") String turnId,
            @NotBlank @Size(max = 300) String text,
            @NotNull @PositiveOrZero Long contextVersion) {}

    private String prefix() {
        return namespace + ":voice:";
    }

    private String base(String sid) {
        return prefix() + "{" + sid + "}:";
    }

    private BusinessException stale() {
        return BusinessException.conflict("VOICE_STALE", "对话已更新或失效，请重新连接");
    }

    private void limit(String subject, int max) {
        String k = prefix() + "limit:" + subject + ":" + System.currentTimeMillis() / 60000;
        var n = redis.opsForValue().increment(k);
        if (n == null || n > max) throw new BusinessException(429, "VOICE_LIMIT", "请求过于频繁，请稍后再试");
        if (n == 1) redis.expire(k, Duration.ofSeconds(90));
    }

    private String user() {
        if (!enabled) throw new BusinessException(503, "VOICE_DISABLED", "语音助手暂未开放");
        return tools.user();
    }

    private State owned(String sid, String uid) {
        if (!sid.matches("[a-f0-9-]{36}")) throw stale();
        State s = JSON.fromJson(redis.opsForValue().get(base(sid) + "state"), State.class);
        if (s == null || !uid.equals(s.owner)) throw stale();
        return s;
    }

    /** 首次创建会话；断线后只重新签发单次音频握手票据。 */
    public Opened open(Open input) {
        String uid = user();
        if (input.sourceId() != null) {
            try {
                Long.parseLong(input.sourceId());
            } catch (NumberFormatException e) {
                throw BusinessException.badRequest("INVALID_ID", "来源编号无效");
            }
        }
        limit("open:" + uid, 15);
        State s;
        if (input.sessionId() != null) s = owned(input.sessionId(), uid);
        else {
            s = new State();
            s.sessionId = UUID.randomUUID().toString();
            s.owner = uid;
            s.cityCode = input.cityCode();
            if (input.longitude() != null && input.latitude() != null) {
                s.longitude = input.longitude();
                s.latitude = input.latitude();
            }
            switch (Objects.toString(input.sourceType(), "")) {
                case "SHOP" -> s.shopId = input.sourceId();
                case "PRODUCT" -> s.productId = input.sourceId();
                case "ORDER" -> s.orderId = input.sourceId();
                case "VOUCHER" -> s.voucherId = input.sourceId();
            }
            redis.opsForValue().set(base(s.sessionId) + "state", JSON.toJson(s), TTL);
        }
        boolean active = audio && key != null && !key.isBlank();
        String ticket = active ? UUID.randomUUID().toString() : null;
        if (active)
            redis.opsForValue()
                    .set(prefix() + "ticket:" + ticket, s.sessionId, Duration.ofSeconds(30));
        return new Opened(s.sessionId, ticket, active, s.version);
    }

    /** 一次性消费，不在 URL 或 Redis 中存登录凭证。 */
    public String consume(String ticket) {
        if (!enabled || !audio || ticket == null || !ticket.matches("[a-f0-9-]{36}")) return null;
        String sid = redis.opsForValue().getAndDelete(prefix() + "ticket:" + ticket);
        if (sid == null) return null;
        try {
            owned(sid, user());
            return sid;
        } catch (RuntimeException denied) {
            return null;
        }
    }

    /** 音频通道不接受任意合成文本，只播报已保存的回复。 */
    public String speech(String sid, String turn) {
        Reply reply =
                JSON.fromJson(redis.opsForValue().get(base(sid) + "reply:" + turn), Reply.class);
        if (reply == null) throw stale();
        String message = reply.caption();
        if (!reply.cards().isEmpty()) {
            Card first = reply.cards().getFirst();
            if (Set.of("SHOP", "PRODUCT", "ORDER_PREVIEW", "CANCEL_PREVIEW").contains(first.kind()))
                message =
                        first.title()
                                + "。"
                                + (first.payAmount() == null
                                        ? ""
                                        : ("SHOP".equals(first.kind()) ? "人均" : "")
                                                + Dialogue.money(first.payAmount())
                                                + "。")
                                + message;
        }
        return message.substring(0, Math.min(message.length(), 240));
    }

    /** 音频和文字入口共享用户级频控。 */
    public void audioLimit(String sid) {
        State s = JSON.fromJson(redis.opsForValue().get(base(sid) + "state"), State.class);
        if (s == null) throw stale();
        limit("audio:" + s.owner, 40);
    }

    private static final DefaultRedisScript<Long> RELEASE =
            new DefaultRedisScript<>(
                    "if redis.call('get',KEYS[1])==ARGV[1] then return redis.call('del',KEYS[1])"
                        + " end return 0",
                    Long.class);
    private static final DefaultRedisScript<Long> SAVE =
            new DefaultRedisScript<>(
                    """
if redis.call('get',KEYS[1])~=ARGV[1] or redis.call('exists',KEYS[2])==0 then return 0 end
redis.call('set',KEYS[2],ARGV[2],'EX',1800)
redis.call('set',KEYS[3],ARGV[3],'EX',600)
return 1
""",
                    Long.class);

    /** 文字和语音转写的最终文本统一在带消费者凭证的 HTTP 请求内执行。 */
    public Reply turn(String sid, Input input) {
        String uid = user();
        limit("turn:" + uid, 30);
        if (!sid.matches("[a-f0-9-]{36}")) throw stale();
        String token = UUID.randomUUID().toString(),
                base = base(sid),
                lock = base + "busy",
                out = base + "reply:" + input.turnId();
        if (!Boolean.TRUE.equals(
                redis.opsForValue().setIfAbsent(lock, token, Duration.ofSeconds(45))))
            throw stale();
        try {
            State s = owned(sid, uid);
            String cached = redis.opsForValue().get(out);
            if (cached != null) {
                Reply previous = JSON.fromJson(cached, Reply.class);
                if (previous.contextVersion() != s.version) throw stale();
                return previous;
            }
            if (input.contextVersion() != s.version) throw stale();
            var result =
                    Dialogue.respond(
                            s,
                            input.turnId(),
                            input.text(),
                            model.classify(input.text(), s),
                            tools);
            if (!Long.valueOf(1)
                    .equals(
                            redis.execute(
                                    SAVE,
                                    List.of(lock, base + "state", out),
                                    token,
                                    JSON.toJson(s),
                                    JSON.toJson(result)))) throw stale();
            return result;
        } finally {
            redis.execute(RELEASE, List.of(lock), token);
        }
    }

    /** 主动退出仅作废预览，不取消已创建的订单。 */
    public void close(String sid) {
        if (!sid.matches("[a-f0-9-]{36}")) throw stale();
        String uid = user(), lock = base(sid) + "busy", token = UUID.randomUUID().toString();
        if (!Boolean.TRUE.equals(
                redis.opsForValue().setIfAbsent(lock, token, Duration.ofSeconds(45))))
            throw stale();
        try {
            var s = owned(sid, uid);
            if (s.pending != null)
                tools.trade(
                        new TradeRequest(
                                sid, "close", s.version + 1, "DISMISS", null, null, 0, null));
            redis.delete(base(sid) + "state");
        } finally {
            redis.execute(RELEASE, List.of(lock), token);
        }
    }
}
