package com.roamly.trade.repository;

import com.roamly.trade.exception.BusinessException;
import java.time.Duration;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/** 保存一次性核销预览授权；持久化摘要仍是最终防重边界。 */
@Slf4j
@Component
public class RedemptionPreviewStore {
    static final String PREFIX = "roamly:redemption:preview:";
    public static final Duration TTL = Duration.ofMinutes(5);
    private final StringRedisTemplate redis;

    public RedemptionPreviewStore(StringRedisTemplate redis) { this.redis = redis; }

    public String create(long voucherId, String shopId, String accountId, String method) {
        String token = UUID.randomUUID().toString().replace("-", "");
        try {
            redis.opsForValue().set(PREFIX + token,
                    voucherId + "|" + shopId + "|" + accountId + "|" + method, TTL);
            return token;
        } catch (DataAccessException exception) {
            throw new BusinessException(503, "REDEMPTION_PREVIEW_UNAVAILABLE", "核销预览服务暂不可用");
        }
    }

    public Context require(String token) {
        try {
            String value = redis.opsForValue().get(PREFIX + token);
            if (value == null) throw expired();
            String[] parts = value.split("\\|", -1);
            if (parts.length != 4) throw invalid();
            long voucherId = Long.parseLong(parts[0]);
            if (voucherId <= 0 || parts[1].isBlank() || parts[2].isBlank()
                    || !("MANUAL_CODE".equals(parts[3]) || "QR_CODE".equals(parts[3]))) {
                throw invalid();
            }
            return new Context(voucherId, parts[1], parts[2], parts[3]);
        } catch (BusinessException exception) {
            throw exception;
        } catch (DataAccessException exception) {
            throw new BusinessException(503, "REDEMPTION_PREVIEW_UNAVAILABLE", "核销预览服务暂不可用");
        } catch (RuntimeException exception) {
            throw invalid();
        }
    }

    /** 成功提交后尽力清理；删除失败不改变已经提交的业务结果。 */
    public void consume(String token) {
        try { redis.delete(PREFIX + token); }
        catch (DataAccessException exception) { log.warn("[核销确认] 预览令牌清理失败"); }
    }

    private BusinessException expired() {
        return BusinessException.conflict("REDEMPTION_PREVIEW_EXPIRED", "核销预览已失效，请重新预览");
    }
    private BusinessException invalid() {
        return BusinessException.badRequest("REDEMPTION_PREVIEW_INVALID", "核销预览令牌无效");
    }
    public record Context(long voucherId, String shopId, String accountId, String method) {}
}
