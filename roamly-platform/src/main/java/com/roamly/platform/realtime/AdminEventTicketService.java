package com.roamly.platform.realtime;

import com.roamly.platform.exception.BusinessException;

import com.roamly.api.identity.AdminAuthority;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/** 在platform独立Redis库签发并原子消费管理端SSE短期票据。 */
@Service
public class AdminEventTicketService {
    private static final String PREFIX = "roamly:platform:event-ticket:";
    private static final Duration RETENTION = Duration.ofSeconds(30);
    private final StringRedisTemplate redis;
    private final Clock clock;

    public AdminEventTicketService(StringRedisTemplate redis, Clock clock) {
        this.redis = redis;
        this.clock = clock;
    }

    /** 票据只保存管理员ID，不保存Bearer或权限快照。 */
    public AdminEventTicketView issue(AdminAuthority authority) {
        String ticket = UUID.randomUUID().toString().replace("-", "");
        try {
            redis.opsForValue().set(PREFIX + ticket, authority.id(), RETENTION);
        } catch (DataAccessException exception) {
            throw unavailable(exception);
        }
        return new AdminEventTicketView(ticket, LocalDateTime.now(clock).plus(RETENTION));
    }

    /** 原子消费票据；格式、缺失、过期和重复消费均返回无效。 */
    public String consume(String ticket) {
        if (ticket == null || !ticket.matches("[a-f0-9]{32}")) return null;
        try {
            String adminId = redis.opsForValue().getAndDelete(PREFIX + ticket);
            return adminId != null && adminId.matches("[1-9][0-9]*") ? adminId : null;
        } catch (DataAccessException exception) {
            throw unavailable(exception);
        }
    }

    private BusinessException unavailable(DataAccessException exception) {
        return new BusinessException(503, "REALTIME_SERVICE_UNAVAILABLE", "实时连接服务暂不可用", exception);
    }
}
