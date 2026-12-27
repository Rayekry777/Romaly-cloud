package com.roamly.platform.controller.internal;

import com.roamly.infrastructure.security.ServiceRequestProof;
import com.roamly.platform.exception.BusinessException;
import com.roamly.platform.repository.InternalRequestNonceRepository;
import com.roamly.platform.service.AiReleaseService;
import org.junit.jupiter.api.*;
import org.springframework.mock.web.MockHttpServletRequest;
import tools.jackson.databind.json.JsonMapper;

import java.security.*;
import java.time.Clock;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 真实测试签名仅在进程内生成，验证固定接口、载荷完整性和重放拒绝。 */
class AiSyncControllerTest {
    @Test
    void acceptsOnlyDedicatedScopeExactBodyAndFirstDelivery() throws Exception {
        var pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        String caller = "roamly-voice";
        String path = "/internal/v1/ai/sync";
        String config = JsonMapper.builder().build().writeValueAsString(Map.of("test", Map.of(
                "caller", caller, "publicKey", Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()),
                "scopes", List.of("platform.ai.sync"))));
        var service = mock(AiReleaseService.class);
        var nonces = mock(InternalRequestNonceRepository.class);
        var controller = new AiSyncController(service, nonces, config);
        assertThrows(IllegalArgumentException.class,
                () -> new AiSyncController(service, nonces, config.replace("platform.ai.sync", "identity.memory.read")));
        var request = new MockHttpServletRequest("POST", path);
        String trace = "00-12345678901234567890123456789012-1234567890123456-01";
        byte[] body = "{}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var signed = new ServiceRequestProof.Request("roamly-platform", caller, "POST", path, null,
                "request", trace, null, null, null, body);
        request.addHeader(ServiceRequestProof.TOKEN, ServiceRequestProof.sign(
                Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded()), "test", signed, Clock.systemUTC()));
        request.addHeader("traceparent", trace);
        request.addHeader(ServiceRequestProof.CALLER, caller);
        request.addHeader(ServiceRequestProof.REQUEST_ID, "request");
        when(nonces.claim(eq(caller), anyString())).thenReturn(true, false);
        request.setContent(new byte[]{1});
        assertThrows(BusinessException.class, () -> controller.sync(request));
        verifyNoInteractions(service, nonces);
        request.setContent(body);
        controller.sync(request);
        request.setContent(body);
        assertThrows(BusinessException.class, () -> controller.sync(request));
        verify(service, times(1)).sync(Map.of());
    }
}
