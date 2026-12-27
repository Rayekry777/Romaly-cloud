package com.roamly.identity.controller.internal;

import com.roamly.identity.exception.BusinessException;
import com.roamly.identity.service.AdminAuthService;
import com.roamly.identity.vo.AdminAuthTokenVO;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ControlBridgeControllerTest {
    @Test
    void requiresDedicatedSecretAndAOnceOnlyTicketForThisEnvironment() throws Exception {
        String token = UUID.randomUUID().toString();
        String ticket = UUID.randomUUID().toString();
        var consumed = new AtomicBoolean();
        var auth = mock(AdminAuthService.class);
        when(auth.exchangeVerifiedTicket(17L)).thenReturn(new AdminAuthTokenVO("test-token", 1800, true));
        var callback = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        callback.createContext("/internal/bindings/cloud/consume", request -> {
            boolean valid = "POST".equals(request.getRequestMethod())
                    && token.equals(request.getRequestHeaders().getFirst("X-Control-Bridge"))
                    && ticket.equals(new String(request.getRequestBody().readAllBytes(), StandardCharsets.UTF_8))
                    && consumed.compareAndSet(false, true);
            request.sendResponseHeaders(valid ? 200 : 403, 2);
            try (var output=request.getResponseBody()) {
                output.write("17".getBytes(StandardCharsets.UTF_8));
            }
        });
        callback.start();
        try {
            var bridge = new ControlBridgeController(auth,"http://127.0.0.1:"+callback.getAddress().getPort(),token);
            assertThrows(BusinessException.class,()->bridge.exchange("wrong",ticket));
            assertThrows(BusinessException.class,()->bridge.exchange(token,"17"));
            verifyNoInteractions(auth);
            assertTrue(bridge.exchange(token,ticket).forcePasswordChange());
            assertThrows(BusinessException.class,()->bridge.exchange(token,ticket));
            verify(auth,times(1)).exchangeVerifiedTicket(17L);
        } finally {
            callback.stop(0);
        }
    }
}
