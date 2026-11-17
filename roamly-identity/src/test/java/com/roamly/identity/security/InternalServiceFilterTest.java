package com.roamly.identity.security;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.roamly.infrastructure.security.ServiceRequestProof;
import java.security.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.*;
import org.springframework.mock.web.*;
import tools.jackson.databind.json.JsonMapper;

class InternalServiceFilterTest {
    @Test void unavailableReplayStoreCannotAuthorizeServiceRequest() throws Exception {
        var pair=KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        String config=JsonMapper.builder().build().writeValueAsString(Map.of("test",Map.of("caller","roamly-verification",
            "publicKey",Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()),"scopes",List.of("identity.consumer.verify"))));
        var redis=mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked") ValueOperations<String,String> values=mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(),eq("1"),any(Duration.class)))
            .thenThrow(new org.springframework.data.redis.RedisConnectionFailureException("test"));
        String path="/internal/v1/consumers/session",trace="00-12345678901234567890123456789012-1234567890123456-01";
        var request=new MockHttpServletRequest("GET",path);
        request.addHeader(ServiceRequestProof.CALLER,"roamly-verification");request.addHeader(ServiceRequestProof.REQUEST_ID,"id");
        request.addHeader("traceparent",trace);
        request.addHeader(ServiceRequestProof.TOKEN,ServiceRequestProof.sign(Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded()),
            "test",new ServiceRequestProof.Request("roamly-identity","roamly-verification","GET",path,null,"id",trace,null,null,null,null),Clock.systemUTC()));
        var response=new MockHttpServletResponse();
        new InternalServiceFilter(config,redis).doFilter(request,response,(req,res)->fail("Business handler must not run"));
        assertEquals(503,response.getStatus());assertTrue(response.getContentAsString().contains("SERVICE_IDENTITY_UNAVAILABLE"));
    }
}
