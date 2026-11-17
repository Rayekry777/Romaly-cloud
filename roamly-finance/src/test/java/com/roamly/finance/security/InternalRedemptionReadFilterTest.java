package com.roamly.finance.security;

import com.roamly.finance.repository.FinanceInternalRequestNonceRepository;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.roamly.infrastructure.security.ServiceRequestProof;
import java.security.*;
import java.time.Clock;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.mock.web.*;
import tools.jackson.databind.json.JsonMapper;

class InternalRedemptionReadFilterTest {
    private final KeyPair keys = keys();
    private final FinanceInternalRequestNonceRepository nonces = mock(FinanceInternalRequestNonceRepository.class);
    private KeyPair keys() {
        try { return KeyPairGenerator.getInstance("Ed25519").generateKeyPair(); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
    private String config(String scope,String caller) {
        return JsonMapper.builder().build().writeValueAsString(Map.of("read-v1",Map.of("caller",caller,
                "publicKey",Base64.getEncoder().encodeToString(keys.getPublic().getEncoded()),"scopes",List.of(scope))));
    }
    private MockHttpServletRequest request(byte[] body) {
        var request = new MockHttpServletRequest("POST",InternalRedemptionReadFilter.PATH); request.setContent(body);
        String trace = "00-12345678901234567890123456789012-1234567890123456-01";
        var signed = new ServiceRequestProof.Request("roamly-finance","roamly-trade","POST",InternalRedemptionReadFilter.PATH,
                null,"read-test",trace,null,null,null,body);
        request.addHeader(ServiceRequestProof.CALLER,"roamly-trade"); request.addHeader(ServiceRequestProof.REQUEST_ID,"read-test");
        request.addHeader("traceparent",trace); request.addHeader(ServiceRequestProof.TOKEN,ServiceRequestProof.sign(
                Base64.getEncoder().encodeToString(keys.getPrivate().getEncoded()),"read-v1",signed,Clock.systemUTC()));
        return request;
    }

    @Test void readProofBindsBodyAndNonceAndNeverAllowsWriteContext() throws Exception {
        var filter = new InternalRedemptionReadFilter(config(InternalRedemptionReadFilter.SCOPE,"roamly-trade"),nonces);
        when(nonces.claim(anyString(),anyString())).thenReturn(true,false);
        byte[] body = "{\"items\":[]}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var first = request(body);
        var response = new MockHttpServletResponse();
        filter.doFilter(first,response,(req,res) -> {
            assertArrayEquals(body,req.getInputStream().readAllBytes()); ((MockHttpServletResponse)res).setStatus(204);
        });
        assertEquals(204,response.getStatus());
        var replay = request(body); replay.removeHeader(ServiceRequestProof.TOKEN);
        replay.addHeader(ServiceRequestProof.TOKEN,first.getHeader(ServiceRequestProof.TOKEN));
        response = new MockHttpServletResponse(); filter.doFilter(replay,response,(req,res) -> fail());
        assertEquals(401,response.getStatus()); assertTrue(response.getContentAsString().contains("SERVICE_REQUEST_REPLAYED"));
        for (String forbidden : List.of("Authorization","TX_XID","Idempotency-Key","query","method","body","caller","size")) {
            var value = request(body);
            switch (forbidden) {
                case "query" -> value.setQueryString("extra=1");
                case "method" -> value.setMethod("GET");
                case "body" -> value.setContent("different".getBytes());
                case "caller" -> { value.removeHeader(ServiceRequestProof.CALLER); value.addHeader(ServiceRequestProof.CALLER,"roamly-product"); }
                case "size" -> value.setContent(new byte[16385]);
                default -> value.addHeader(forbidden,"unexpected");
            }
            response = new MockHttpServletResponse(); filter.doFilter(value,response,(req,res) -> fail());
            assertEquals(forbidden.equals("size")?413:List.of("body","caller").contains(forbidden)?401:403,response.getStatus(),forbidden);
        }
    }

    @Test void untrustedWriteIdentityAndNonceStoreFailureCannotRead() throws Exception {
        assertThrows(IllegalArgumentException.class,() -> new InternalRedemptionReadFilter(config("finance.redemption.write","roamly-trade"),nonces));
        assertThrows(IllegalArgumentException.class,() -> new InternalRedemptionReadFilter(config(InternalRedemptionReadFilter.SCOPE,"roamly-support"),nonces));
        var empty = new InternalRedemptionReadFilter("{}",nonces);
        var response = new MockHttpServletResponse(); empty.doFilter(request(new byte[0]),response,(req,res) -> fail());
        assertEquals(401,response.getStatus()); verifyNoInteractions(nonces);
        var configured = new InternalRedemptionReadFilter(config(InternalRedemptionReadFilter.SCOPE,"roamly-trade"),nonces);
        when(nonces.claim(anyString(),anyString())).thenThrow(new DataAccessResourceFailureException("unavailable"));
        response = new MockHttpServletResponse(); configured.doFilter(request(new byte[0]),response,(req,res) -> fail());
        assertEquals(503,response.getStatus());
    }
}
