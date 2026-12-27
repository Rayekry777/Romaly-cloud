package com.roamly.voice.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/** 助手短期可用凭据，独立于账号认证、交易总开关与订单事实。 */
@Component
public class AssistantLease {
    private static final String PREFIX = "roamly-cloud:voice:{assistant-lease}:";
    private static final String SERVICE = PREFIX + "service";
    private static final String POLICY = PREFIX + "policy";
    private final StringRedisTemplate redis;
    private final boolean enabled;

    /** 仅由已启用的助手发布，交易开关仍由 trade 统一裁决。 */
    public AssistantLease(
            @Nullable StringRedisTemplate redis, @Value("${voice.enabled:false}") boolean enabled) {
        this.redis = redis;
        this.enabled = enabled;
    }

    private static String key(long user, String session) {
        return PREFIX + user + ":" + session;
    }

    private static final DefaultRedisScript<Long> REFRESH = new DefaultRedisScript<>(
            """
            local latest = redis.call('GET', KEYS[3])
            local revision = string.match(ARGV[1], '^(%d+):')
            if not revision or (latest and (#latest > #revision or
                    (#latest == #revision and latest > revision))) then return 0 end
            local previous = redis.call('GET', KEYS[2])
            if previous ~= ARGV[1] or ARGV[2] ~= 'active' then redis.call('DEL', KEYS[1]) end
            redis.call('SET', KEYS[3], revision)
            if ARGV[2] == 'active' then
                redis.call('SET', KEYS[2], ARGV[1], 'EX', 7)
            else
                redis.call('DEL', KEYS[2])
            end
            return 1
            """, Long.class);

    /** 仅当前策略可续期。换版、停用、心跳过期后恢复均作废旧服务代次。 */
    public void renew(String stamp, boolean active) {
        if (redis == null) return;
        try {
            Long applied = redis.execute(REFRESH, List.of(SERVICE, POLICY, PREFIX + "latest"),
                    stamp, enabled && active ? "active" : "off");
            if (!Long.valueOf(1L).equals(applied)) resetRequired = true;
        } catch (RuntimeException failure) {
            resetRequired = true;
            offline();
        }
    }

    private static final DefaultRedisScript<Long> PUBLISH =
            new DefaultRedisScript<>(
                    """
            if redis.call('GET', KEYS[3]) ~= ARGV[5] or redis.call('PTTL', KEYS[3]) <= 0 then return 0 end
            local service = redis.call('GET', KEYS[1])
            if not service or redis.call('PTTL', KEYS[1]) <= 0 or ARGV[4] == 'reset' then
                service = ARGV[2]
            end
            local last = redis.call('GET', KEYS[2])
            local version, epoch = string.match(last or '', '^(%d+)|(.+)$')
            if version and (#version > #ARGV[1] or (#version == #ARGV[1] and version > ARGV[1])) then
                return 0
            end
            if version ~= ARGV[1] or string.sub(epoch, 1, 37) ~= service .. ':' then
                epoch = service .. ':' .. ARGV[3]
            end
            redis.call('SET', KEYS[1], service, 'EX', 120)
            redis.call('SET', KEYS[2], ARGV[1] .. '|' .. epoch, 'EX', 120)
            return 1
            """,
                    Long.class);

    private volatile boolean resetRequired;

    /** 仅由持有当前轮次的助手在模型成功后发布，失败时不能提议交易。 */
    public boolean publish(long user, String session, long version, String stamp) {
        if (!enabled
                || redis == null
                || user <= 0
                || session == null
                || session.isBlank()
                || version < 0) return false;
        try {
            boolean reset = resetRequired;
            Long result =
                    redis.execute(
                            PUBLISH,
                            List.of(SERVICE, key(user, session), POLICY),
                            Long.toString(version),
                            UUID.randomUUID().toString(),
                            UUID.randomUUID().toString(),
                            reset ? "reset" : "keep", stamp);
            if (!Long.valueOf(1).equals(result)) return false;
            if (reset) resetRequired = false;
            return true;
        } catch (RuntimeException unavailable) {
            resetRequired = true;
            return false;
        }
    }

    /** 结束或撤回会话时，仅撤销该消费者的会话凭据。 */
    public void revoke(long user, String session) {
        invalidate(key(user, session));
    }

    /** 模型降级或助手进程重启时撤销整个服务版本，恢复后重新发布。 */
    @EventListener({ApplicationReadyEvent.class, ContextClosedEvent.class})
    public void offline() {
        if (redis == null) return;
        try {
            if (redis.delete(List.of(SERVICE, POLICY)) == null) resetRequired = true;
        } catch (RuntimeException failure) {
            resetRequired = true;
        }
    }

    private void invalidate(String name) {
        if (redis == null) return;
        try {
            if (redis.delete(name) == null) resetRequired = true;
        } catch (RuntimeException unavailable) {
            // 未确认的撤销在下一次发布时强制轮换服务版本。
            resetRequired = true;
        }
    }
}
