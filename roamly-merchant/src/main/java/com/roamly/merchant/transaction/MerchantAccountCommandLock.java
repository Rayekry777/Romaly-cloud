package com.roamly.merchant.transaction;

import com.roamly.merchant.exception.BusinessException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/** 使用带所有者令牌和租期的Redis锁串行化单个商户账号的跨服务命令。 */
@Component
public class MerchantAccountCommandLock {
    private static final String PREFIX = "roamly:merchant:account-command-lock:";
    private static final Duration LEASE = Duration.ofSeconds(20);
    private static final Duration WAIT = Duration.ofSeconds(8);
    private static final DefaultRedisScript<Long> RELEASE = new DefaultRedisScript<>(
            "if redis.call('get',KEYS[1])==ARGV[1] then return redis.call('del',KEYS[1]) else return 0 end",
            Long.class);

    private final StringRedisTemplate redis;

    public MerchantAccountCommandLock(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** 在有限等待内取得账号锁并执行命令，释放时只删除自己的租约。 */
    public <T> T execute(Long accountId, Supplier<T> action) {
        String key = PREFIX + accountId;
        String token = UUID.randomUUID().toString();
        long deadline = System.nanoTime() + WAIT.toNanos();
        boolean acquired = false;
        try {
            while (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key, token, LEASE))) {
                if (System.nanoTime() >= deadline) {
                    throw BusinessException.conflict("MERCHANT_ACCOUNT_CONFLICT", "账号信息已发生变化");
                }
                try {
                    Thread.sleep(50);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new BusinessException(503, "MERCHANT_AUTH_SERVICE_UNAVAILABLE", "商户认证服务暂不可用");
                }
            }
            acquired = true;
            return action.get();
        } catch (DataAccessException exception) {
            throw new BusinessException(503, "MERCHANT_AUTH_SERVICE_UNAVAILABLE", "商户认证服务暂不可用", exception);
        } finally {
            if (acquired) {
                try {
                    redis.execute(RELEASE, List.of(key), token);
                } catch (DataAccessException ignored) {
                    // 有限租期会自动释放；不能用无条件删除破坏后续持有者的锁。
                }
            }
        }
    }
}
