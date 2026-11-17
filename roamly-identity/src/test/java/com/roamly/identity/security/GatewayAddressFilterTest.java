package com.roamly.identity.security;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.roamly.infrastructure.security.GatewayAddressProof;
import java.time.Clock;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class GatewayAddressFilterTest {
    @Test void replayStoreFailureCannotProceedWithAnUntrustedFallbackAddress() throws Exception {
        String key="ef".repeat(32);
        StringRedisTemplate redis=mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked") ValueOperations<String,String> values=mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(),eq("1"),any(Duration.class)))
            .thenThrow(new org.springframework.data.redis.RedisConnectionFailureException("test unavailable"));
        var request=new MockHttpServletRequest("POST","/v1/auth/password-sessions");
        request.addHeader(GatewayAddressProof.REQUEST_ID,"id");
        request.addHeader(GatewayAddressProof.ADDRESS,"203.0.113.4");
        request.addHeader(GatewayAddressProof.PROOF,new GatewayAddressProof(key,Clock.systemUTC())
            .sign("POST","/v1/auth/password-sessions",null,"203.0.113.4","id",null));
        var response=new MockHttpServletResponse();
        new GatewayAddressFilter(key,redis).doFilter(request,response,(req,res)->fail("Must not reach business handler"));
        assertEquals(503,response.getStatus());
        assertTrue(response.getContentAsString().contains("GATEWAY_PROOF_UNAVAILABLE"));
    }
}
