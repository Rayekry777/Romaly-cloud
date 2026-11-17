package com.roamly.platform.security;

import com.roamly.platform.repository.InternalRequestNonceRepository;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.roamly.infrastructure.security.ServiceRequestProof;
import java.security.*;
import java.time.Clock;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.*;
import tools.jackson.databind.json.JsonMapper;

class InternalUserAvatarFilterTest {
    final KeyPair keys=keys();final InternalRequestNonceRepository nonces=mock(InternalRequestNonceRepository.class);
    final String trace="00-12345678901234567890123456789012-1234567890123456-01";
    static KeyPair keys() { try { return KeyPairGenerator.getInstance("Ed25519").generateKeyPair(); } catch(Exception error) { throw new IllegalStateException(error); } }
    String trust(String caller,String scope) {
        return JsonMapper.builder().build().writeValueAsString(Map.of("avatar-v1",Map.of("caller",caller,
            "publicKey",Base64.getEncoder().encodeToString(keys.getPublic().getEncoded()),"scopes",List.of(scope))));
    }
    InternalUserAvatarFilter filter() { return new InternalUserAvatarFilter(trust("roamly-identity","platform.media.user-avatar"),nonces); }
    MockHttpServletRequest request() {
        var request=new MockHttpServletRequest("POST",InternalUserAvatarFilter.PREPARE);byte[] body="{}".getBytes(java.nio.charset.StandardCharsets.UTF_8);request.setContent(body);
        String id="avatar-test",key="11111111-1111-1111-1111-111111111111.prepare";
        var signed=new ServiceRequestProof.Request("roamly-platform","roamly-identity","POST",request.getRequestURI(),null,id,trace,null,null,key,body);
        request.addHeader(ServiceRequestProof.CALLER,"roamly-identity");request.addHeader(ServiceRequestProof.REQUEST_ID,id);request.addHeader("traceparent",trace);request.addHeader("Idempotency-Key",key);
        request.addHeader(ServiceRequestProof.TOKEN,ServiceRequestProof.sign(Base64.getEncoder().encodeToString(keys.getPrivate().getEncoded()),"avatar-v1",signed,Clock.systemUTC()));return request;
    }
    int call(InternalUserAvatarFilter filter,MockHttpServletRequest request) throws Exception {
        var response=new MockHttpServletResponse();filter.doFilter(request,response,(r,s)->{
            assertEquals(request.getRequestURI(),r.getAttribute(InternalUserAvatarFilter.VERIFIED));
            assertEquals("{}",new String(r.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));((MockHttpServletResponse)s).setStatus(204);
        });return response.getStatus();
    }
    @Test void validSignatureConsumesNonceOnceAndPreservesVerifiedBody() throws Exception {
        when(nonces.claim(eq("roamly-identity"),anyString())).thenReturn(true,false);
        var first=request();assertEquals(204,call(filter(),first));
        var duplicate=request();duplicate.removeHeader(ServiceRequestProof.TOKEN);duplicate.addHeader(ServiceRequestProof.TOKEN,first.getHeader(ServiceRequestProof.TOKEN));
        assertEquals(401,call(filter(),duplicate));
    }
    @Test void wrongPurposeTrustExternalCredentialsAndNonceFailureFailClosed() throws Exception {
        assertThrows(IllegalArgumentException.class,()->new InternalUserAvatarFilter(trust("roamly-merchant","platform.media.user-avatar"),nonces));
        assertThrows(IllegalArgumentException.class,()->new InternalUserAvatarFilter(trust("roamly-identity","platform.media.review"),nonces));
        var authorization=request();authorization.addHeader("Authorization","Bearer forbidden");assertEquals(403,call(filter(),authorization));verifyNoInteractions(nonces);
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("offline")).when(nonces).claim(anyString(),anyString());
        assertEquals(503,call(filter(),request()));
    }
    @Test void otherInternalCapabilitiesPassThroughWithoutClaimingAvatarIdentity() throws Exception {
        var response=new MockHttpServletResponse();var request=new MockHttpServletRequest("POST","/internal/v1/post-media/binding-preparations");
        filter().doFilter(request,response,(r,s)->((MockHttpServletResponse)s).setStatus(204));
        assertEquals(204,response.getStatus());verifyNoInteractions(nonces);assertNull(request.getAttribute(InternalUserAvatarFilter.VERIFIED));
    }
}
