package com.roamly.platform.realtime;

import com.roamly.platform.exception.BusinessException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.roamly.api.identity.AdminAuthority;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class AdminEventTicketServiceTest {
    private StringRedisTemplate redis;
    private ValueOperations<String, String> values;
    private AdminEventTicketService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        service = new AdminEventTicketService(redis,
                Clock.fixed(Instant.parse("2030-01-02T03:04:05Z"), ZoneId.of("Asia/Shanghai")));
    }

    @Test
    void issuesThirtySecondTicketContainingOnlyAdminIdentifier() {
        var ticket = service.issue(new AdminAuthority("9007199254740993", "PLATFORM_ADMIN",
                List.of("DASHBOARD_READ", "AUDIT_READ")));

        assertTrue(ticket.ticket().matches("[a-f0-9]{32}"));
        assertEquals("2030-01-02T11:04:35", ticket.expiresAt().toString());
        verify(values).set("roamly:platform:event-ticket:" + ticket.ticket(),
                "9007199254740993", Duration.ofSeconds(30));
    }

    @Test
    void consumesTicketAtomicallyAndRejectsMalformedOrMissingValues() {
        String ticket = "a".repeat(32);
        doReturn("9007199254740993").doReturn(null).when(values)
                .getAndDelete("roamly:platform:event-ticket:" + ticket);

        assertEquals("9007199254740993", service.consume(ticket));
        assertNull(service.consume(ticket));
        assertNull(service.consume("not-a-ticket"));
        verify(values, times(2)).getAndDelete("roamly:platform:event-ticket:" + ticket);
    }

    @Test
    void redisFailuresNeverIssueOrAcceptTickets() {
        doThrow(new DataAccessResourceFailureException("offline"))
                .when(values).set(anyString(), anyString(), any(Duration.class));
        var issue = assertThrows(BusinessException.class, () -> service.issue(
                new AdminAuthority("1", "PLATFORM_ADMIN", List.of("DASHBOARD_READ"))));
        assertEquals(503, issue.status());
        assertEquals("REALTIME_SERVICE_UNAVAILABLE", issue.code());

        reset(values);
        when(values.getAndDelete(anyString()))
                .thenThrow(new DataAccessResourceFailureException("offline"));
        var consume = assertThrows(BusinessException.class, () -> service.consume("b".repeat(32)));
        assertEquals(503, consume.status());
        assertEquals("REALTIME_SERVICE_UNAVAILABLE", consume.code());
    }
}
