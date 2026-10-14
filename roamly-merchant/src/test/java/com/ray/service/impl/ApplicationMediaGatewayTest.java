package com.ray.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.api.platform.ApplicationMediaCommand;
import com.roamly.api.platform.ApplicationMediaSnapshot;
import com.roamly.clients.PlatformMediaClient;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.junit.jupiter.api.Test;

class ApplicationMediaGatewayTest {
    @Test
    void bindsInboundRequestAndTraceContextWithoutForwardingBearer() {
        PlatformMediaClient client = mock(PlatformMediaClient.class);
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getHeader("X-Roamly-Request-Id")).thenReturn("request-1");
        when(request.getHeader("traceparent"))
                .thenReturn("00-0123456789abcdef0123456789abcdef-0123456789abcdef-01");
        var command = new ApplicationMediaCommand("8", "20", "9", List.of("10"));
        var expected = new ApplicationMediaSnapshot(List.of());
        when(client.bind("binding-key", command, "request-1",
                "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01")).thenReturn(expected);

        ApplicationMediaSnapshot result = new ApplicationMediaGateway(client, request).bind("binding-key", command);

        assertEquals(expected, result);
        verify(client).bind("binding-key", command, "request-1",
                "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01");
    }
}
