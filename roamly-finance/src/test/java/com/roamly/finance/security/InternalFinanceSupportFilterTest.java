package com.roamly.finance.security;

import com.roamly.finance.repository.FinanceInternalRequestNonceRepository;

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
        when(nonces.claim(anyString(), anyString())).thenReturn(true, true, false);
        var trust = JsonMapper.builder().build().createObjectNode();
        trust.putObject("support-finance-context-v1")
                .put("caller", "roamly-support")
                .put("publicKey", Base64.getEncoder().encodeToString(keys.getPublic().getEncoded()))
                .putArray("scopes").add(InternalFinanceSupportFilter.SCOPE);
        var filter = new InternalFinanceSupportFilter(trust.toString(), nonces);

        assertAllowed(filter, request(keys, InternalFinanceSupportFilter.PATH, "userId"));
        assertAllowed(filter, request(
                keys, InternalFinanceSupportFilter.MERCHANT_PATH, "shopId"));

        var replay = new MockHttpServletResponse();
        filter.doFilter(request(keys, InternalFinanceSupportFilter.PATH, "userId"),
                replay, new MockFilterChain());
        assertEquals(401, replay.getStatus());
    }

    private void assertAllowed(InternalFinanceSupportFilter filter,
            MockHttpServletRequest request) throws Exception {
        var chain = new MockFilterChain();
        filter.doFilter(request, new MockHttpServletResponse(), chain);
        assertNotNull(chain.getRequest());
    }

    private MockHttpServletRequest request(KeyPair keys, String path, String ownerField) {
        byte[] body = ("{\"" + ownerField + "\":\"7\",\"refundId\":\"101\"}")
                .getBytes(StandardCharsets.UTF_8);
        var request = new MockHttpServletRequest("POST", path);
        request.setContent(body);
        request.addHeader(ServiceRequestProof.CALLER, "roamly-support");
        request.addHeader(ServiceRequestProof.REQUEST_ID, "request-support-finance-context");
        request.addHeader("traceparent", TRACE);
        var signed = new ServiceRequestProof.Request("roamly-finance", "roamly-support",
                "POST", path, null,
                "request-support-finance-context", TRACE, null, null, null, body);
        request.addHeader(ServiceRequestProof.TOKEN, ServiceRequestProof.sign(
                Base64.getEncoder().encodeToString(keys.getPrivate().getEncoded()),
                "support-finance-context-v1", signed, Clock.systemUTC()));
        return request;
    }
}
