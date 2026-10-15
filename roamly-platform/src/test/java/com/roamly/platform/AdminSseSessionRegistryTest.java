package com.roamly.platform;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

class AdminSseSessionRegistryTest {
    @Test
    void keepsConnectionUntilExplicitDisconnect() {
        AdminSseSessionRegistry registry = new AdminSseSessionRegistry();

        SseEmitter emitter = registry.register("7", List.of("REFUND_MANAGE"));

        assertEquals(0L, emitter.getTimeout());
        assertEquals(1, registry.activeSessionCount());
        assertDoesNotThrow(registry::heartbeat);
        registry.disconnectAdmin("7");
        assertEquals(0, registry.activeSessionCount());
    }
}
