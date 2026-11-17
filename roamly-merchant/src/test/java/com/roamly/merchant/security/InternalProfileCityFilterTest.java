package com.roamly.merchant.security;

import com.roamly.merchant.repository.ProfileCityNonceRepository;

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

class InternalProfileCityFilterTest {
    static final String PATH="/internal/v1/cities/Ab_9-x/profile-availability", TRACE="00-12345678901234567890123456789012-1234567890123456-01";
    final KeyPair keys=keys();
    final ProfileCityNonceRepository nonces=mock(ProfileCityNonceRepository.class);
    private static KeyPair keys() { try { return KeyPairGenerator.getInstance("Ed25519").generateKeyPair(); } catch (Exception e) { throw new IllegalStateException(e); } }
    private String trust(String caller,String scope) { return JsonMapper.builder().build().writeValueAsString(Map.of("read-v1",Map.of(
        "caller",caller,"publicKey",Base64.getEncoder().encodeToString(keys.getPublic().getEncoded()),"scopes",List.of(scope)))); }
    private InternalProfileCityFilter filter() { return new InternalProfileCityFilter(trust("roamly-identity","merchant.city.profile-read"),nonces); }
    private MockHttpServletRequest request() {
        var signed=new ServiceRequestProof.Request("roamly-merchant","roamly-identity","GET",PATH,null,"read-1",TRACE,null,null,null,null);
        var request=new MockHttpServletRequest("GET",PATH);
        request.addHeader(ServiceRequestProof.CALLER,"roamly-identity"); request.addHeader(ServiceRequestProof.REQUEST_ID,"read-1");
        request.addHeader("traceparent",TRACE); request.addHeader(ServiceRequestProof.TOKEN,ServiceRequestProof.sign(
            Base64.getEncoder().encodeToString(keys.getPrivate().getEncoded()),"read-v1",signed,Clock.systemUTC()));
        return request;
    }
    private int call(InternalProfileCityFilter filter,MockHttpServletRequest request) throws Exception {
        var response=new MockHttpServletResponse(); filter.doFilter(request,response,(r,s)->((MockHttpServletResponse)s).setStatus(204)); return response.getStatus();
    }
    @Test void verifiesIndependentScopeSignatureAndReplay() throws Exception {
        when(nonces.claim(eq("roamly-identity"),anyString())).thenReturn(true,false);
        var request=request(); var filter=filter(); assertEquals(204,call(filter,request));
        assertEquals(PATH,request.getAttribute(InternalProfileCityFilter.VERIFIED_PATH));
        // Same request proof on a fresh request must be refused by the shared nonce store.
        var duplicate=request(); duplicate.removeHeader(ServiceRequestProof.TOKEN); duplicate.addHeader(ServiceRequestProof.TOKEN,request.getHeader(ServiceRequestProof.TOKEN));
        assertEquals(401,call(filter,duplicate)); verify(nonces,times(2)).claim(eq("roamly-identity"),anyString());
    }
    @Test void rejectsExternalContextsBodyQueryMethodAndDuplicateIdentityBeforeNonce() throws Exception {
        for (String variant:List.of("Authorization","TX_XID","Idempotency-Key","body","query","method","duplicate","path")) {
            var request=request();
            switch(variant) {
                case "body" -> request.setContent(new byte[]{1});
                case "query" -> request.setQueryString("x=1");
                case "method" -> request.setMethod("POST");
                case "duplicate" -> request.addHeader(ServiceRequestProof.REQUEST_ID,"another");
                case "path" -> request.setRequestURI("/internal/v1/unknown");
                default -> request.addHeader(variant,"unexpected");
            }
            int result=call(filter(),request); assertTrue(result==401 || result==403 || result==204 && variant.equals("path"),variant+":"+result);
        }
        verifyNoInteractions(nonces);
    }
    @Test void emptyTrustWrongSignatureAndCallerNeverReachData() throws Exception {
        assertEquals(401,call(new InternalProfileCityFilter("{}",nonces),request()));
        var wrong=request(); wrong.removeHeader(ServiceRequestProof.CALLER); wrong.addHeader(ServiceRequestProof.CALLER,"roamly-content"); assertEquals(401,call(filter(),wrong));
        var invalid=request(); invalid.removeHeader(ServiceRequestProof.TOKEN); invalid.addHeader(ServiceRequestProof.TOKEN,"invalid"); assertEquals(401,call(filter(),invalid));
        verifyNoInteractions(nonces);
    }
    @Test void routeAliasesNeedIdentityAndCannotClaimCanonicalScope() throws Exception {
        for (String code:List.of("abc.1","310100;alias=x","%33%31%30%31%30%30")) {
            String path="/internal/v1/cities/"+code+"/profile-availability";
            assertEquals(401,call(filter(),new MockHttpServletRequest("GET",path)));
            var signed=request();signed.setRequestURI(path);assertEquals(403,call(filter(),signed));
            assertNull(signed.getAttribute(InternalProfileCityFilter.VERIFIED_PATH));
        }
        verifyNoInteractions(nonces);
    }
    @Test void nonceFailureIs503AndScopeCannotExpand() throws Exception {
        doThrow(new DataAccessResourceFailureException("unavailable")).when(nonces).claim(anyString(),anyString());
        assertEquals(503,call(filter(),request()));
        assertThrows(IllegalArgumentException.class,()->new InternalProfileCityFilter(trust("roamly-product","merchant.city.profile-read"),nonces));
        assertThrows(IllegalArgumentException.class,()->new InternalProfileCityFilter(trust("roamly-identity","merchant.session.verify"),nonces));
    }
}
