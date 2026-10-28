package com.roamly.finance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.roamly.infrastructure.security.ServiceRequestProof;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

class InternalFinanceSupportFilterTest {
    private static final String TRACE =
            "00-12345678901234567890123456789012-1234567890123456-01";

    @Test
    void allowsDedicatedSupportScopeAndRejectsReplay() throws Exception {
        KeyPair keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        FinanceInternalRequestNonceRepository nonces = mock(FinanceInternalRequestNonceRepository.class);
        when(nonces.claim(anyString(), anyString())).thenReturn(true, false);
        var trust = JsonMapper.builder().build().createObjectNode();
        trust.putObject("support-finance-context-v1")
                .put("caller", "roamly-support")
                .put("publicKey", Base64.getEncoder().encodeToString(keys.getPublic().getEncoded()))
                .putArray("scopes").add(InternalFinanceSupportFilter.SCOPE);
        var filter = new InternalFinanceSupportFilter(trust.toString(), nonces);

        var allowed = request(keys);
        var chain = new MockFilterChain();
        filter.doFilter(allowed, new MockHttpServletResponse(), chain);
        assertNotNull(chain.getRequest());

        var replay = new MockHttpServletResponse();
        filter.doFilter(request(keys), replay, new MockFilterChain());
        assertEquals(401, replay.getStatus());
    }

    private MockHttpServletRequest request(KeyPair keys) {
        byte[] body = "{\"userId\":\"7\",\"refundId\":\"101\"}"
                .getBytes(StandardCharsets.UTF_8);
        var request = new MockHttpServletRequest("POST", InternalFinanceSupportFilter.PATH);
        request.setContent(body);
        request.addHeader(ServiceRequestProof.CALLER, "roamly-support");
        request.addHeader(ServiceRequestProof.REQUEST_ID, "request-support-finance-context");
        request.addHeader("traceparent", TRACE);
        var signed = new ServiceRequestProof.Request("roamly-finance", "roamly-support",
                "POST", InternalFinanceSupportFilter.PATH, null,
                "request-support-finance-context", TRACE, null, null, null, body);
        request.addHeader(ServiceRequestProof.TOKEN, ServiceRequestProof.sign(
                Base64.getEncoder().encodeToString(keys.getPrivate().getEncoded()),
                "support-finance-context-v1", signed, Clock.systemUTC()));
        return request;
    }
}
