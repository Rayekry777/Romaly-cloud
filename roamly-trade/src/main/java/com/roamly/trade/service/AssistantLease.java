package com.roamly.trade.service;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;

import java.util.List;

/** 助手短期可用凭据，独立于账号认证、交易总开关与订单事实。 */
@Component
public class AssistantLease implements DisposableBean {
    private static final String PREFIX = "roamly-cloud:voice:{assistant-lease}:";
    private static final String SERVICE = PREFIX + "service";
    private static final String POLICY = PREFIX + "policy";
    private static final String UUID_PART = "[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}";
    private static final java.util.regex.Pattern EPOCH =
            java.util.regex.Pattern.compile(UUID_PART + ":" + UUID_PART);
    private final RedisConnectionFactory connection;
    private final int database;
    private StringRedisTemplate redis;
    private LettuceConnectionFactory leaseConnection;

    private static String key(long user, String session) {
        return PREFIX + user + ":" + session;
    }

    /** 沿用交易域总开关，部署时若另行声明停用语音服务则始终拒绝交易。 */
    public AssistantLease(
            @Nullable RedisConnectionFactory connection,
            @Value("${voice.lease.database:0}") int database,
            @Value("${voice.actions.enabled:false}") boolean actions,
            @Value("${voice.enabled:true}") boolean enabled) {
        this.connection = actions && enabled ? connection : null;
        this.database = database;
    }

    /** 首次预览或确认时才连接助手 DB 0 仅读门禁键，交易 Redis DB 3 保持独立。 */
    private synchronized StringRedisTemplate reader() {
        if (redis != null) return redis;
        if (database < 0 || !(connection instanceof LettuceConnectionFactory lettuce)) return null;
        var source = lettuce.getStandaloneConfiguration();
        if (source == null) return null;
        var config = new RedisStandaloneConfiguration(source.getHostName(), source.getPort());
        config.setDatabase(database);
        config.setUsername(source.getUsername());
        config.setPassword(source.getPassword());
        var candidate = new LettuceConnectionFactory(config, lettuce.getClientConfiguration());
        try {
            candidate.afterPropertiesSet();
            redis = new StringRedisTemplate(candidate);
            leaseConnection = candidate;
            return redis;
        } catch (RuntimeException unavailable) {
            candidate.destroy();
            throw unavailable;
        }
    }

    @Override
    public synchronized void destroy() {
        if (leaseConnection != null) leaseConnection.destroy();
    }

    private static final DefaultRedisScript<String> READ =
            new DefaultRedisScript<>(
                    """
            local service = redis.call('GET', KEYS[1])
            local lease = redis.call('GET', KEYS[2])
            if redis.call('PTTL', KEYS[3]) <= 0 then return nil end
            if not service or not lease or redis.call('PTTL', KEYS[1]) <= 0
                or redis.call('PTTL', KEYS[2]) <= 0 then return nil end
            local version, epoch = string.match(lease, '^(%d+)|(.+)$')
            if version ~= ARGV[1] or string.sub(epoch, 1, 37) ~= service .. ':' then return nil end
            return epoch
            """,
                    String.class);

    /** 在同一 Redis 快照中检查服务、会话、轮次和过期时间，任何异常都不能授予交易权限。 */
    String current(long user, String session, long version) {
        try {
            var template = reader();
            if (template == null) return null;
            String epoch =
                    template.execute(
                            READ, List.of(SERVICE, key(user, session), POLICY), Long.toString(version));
            return epoch != null && EPOCH.matcher(epoch).matches() ? epoch : null;
        } catch (RuntimeException unavailable) {
            return null;
        }
    }
}
