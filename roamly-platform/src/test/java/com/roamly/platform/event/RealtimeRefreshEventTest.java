package com.roamly.platform.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class RealtimeRefreshEventTest {
    @Test
    void keepsMonolithPayloadPermissionAndUsesCurrentAuthorityCodeInternally() {
        RealtimeRefreshEvent event = RealtimeRefreshEvent.of("event-1", "REFUND_UPDATED", "9", "3",
            LocalDateTime.of(2026, 10, 15, 12, 0));

        assertEquals("admin:refund:manage", event.requiredPermission());
        assertEquals("REFUND_MANAGE", event.permissionCode());
        String json = JsonMapper.builder().build().writeValueAsString(event);
        assertFalse(json.contains("permissionCode"));
    }

    @Test
    void rejectsUnknownEventType() {
        assertThrows(IllegalArgumentException.class, () -> RealtimeRefreshEvent.of(
            "event-2", "UNKNOWN", "9", null, LocalDateTime.now()));
    }
}
