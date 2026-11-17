package com.roamly.platform.controller;

import com.roamly.platform.exception.BusinessException;
import com.roamly.platform.realtime.AdminEventTicketService;
import com.roamly.platform.realtime.AdminEventTicketView;
import com.roamly.platform.realtime.AdminSseSessionRegistry;
import com.roamly.platform.security.AdminAuthorityService;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.roamly.api.identity.AdminAuthority;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

class RealtimeEventControllerTest {
    private final AdminEventTicketService tickets = mock(AdminEventTicketService.class);
    private final AdminAuthorityService authority = mock(AdminAuthorityService.class);
    private final AdminSseSessionRegistry sessions = mock(AdminSseSessionRegistry.class);
    private final RealtimeEventController controller = new RealtimeEventController(tickets, authority, sessions);

    @Test
    void issuesTicketForAuthorityEstablishedByBearerInterceptor() {
        var current = new AdminAuthority("7", "PLATFORM_ADMIN", List.of("DASHBOARD_READ"));
        var request = new MockHttpServletRequest();
        request.setAttribute(AdminAuthorityService.ATTRIBUTE, current);
        var view = new AdminEventTicketView("a".repeat(32), java.time.LocalDateTime.now());
        when(tickets.issue(current)).thenReturn(view);

        assertSame(view, controller.ticket(request).data());
        verify(tickets).issue(current);
    }

    @Test
    void consumesTicketBeforeFreshAuthorityCheckAndSendsConnectedFrame() throws Exception {
        String ticket = "b".repeat(32);
        var request = new MockHttpServletRequest();
        var current = new AdminAuthority("7", "FINANCE", List.of("DASHBOARD_READ"));
        SseEmitter emitter = mock(SseEmitter.class);
        when(tickets.consume(ticket)).thenReturn("7");
        when(authority.currentById("7", request)).thenReturn(current);
        when(sessions.register("7", current.permissions())).thenReturn(emitter);

        assertSame(emitter, controller.events(ticket, request));
        var ordered = inOrder(tickets, authority, sessions, emitter);
        ordered.verify(tickets).consume(ticket);
        ordered.verify(authority).currentById("7", request);
        ordered.verify(sessions).register("7", current.permissions());
        ordered.verify(emitter).send(any(SseEmitter.SseEventBuilder.class));
    }

    @Test
    void rejectsExpiredOrReusedTicketWithoutIdentityLookup() {
        String ticket = "c".repeat(32);
        when(tickets.consume(ticket)).thenReturn(null);

        BusinessException error = assertThrows(BusinessException.class,
                () -> controller.events(ticket, new MockHttpServletRequest()));

        assertEquals(403, error.status());
        assertEquals("EVENT_TICKET_INVALID", error.code());
        verifyNoInteractions(authority, sessions);
    }
}
