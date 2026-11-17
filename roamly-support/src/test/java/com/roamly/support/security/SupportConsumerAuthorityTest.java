package com.roamly.support.security;

import com.roamly.support.exception.SupportBusinessException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.roamly.api.identity.ConsumerSummary;
import com.roamly.clients.identity.ConsumerIdentityClient;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

/** 验证support只把唯一消费者Bearer交给identity权威校验。 */
class SupportConsumerAuthorityTest {
    @Test
    void forwardsValidBearerWithFreshInternalContext() {
        ConsumerIdentityClient identity = mock(ConsumerIdentityClient.class);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer consumer-token");
        request.addHeader("X-Roamly-Request-Id", "support-test");
        ConsumerSummary expected = new ConsumerSummary("7", "用户", null);
        when(identity.session(
                eq("Bearer consumer-token"), eq("support-test"), startsWith("00-")))
                .thenReturn(expected);

        assertEquals(expected, new SupportConsumerAuthority(identity, request).require());
        verify(identity).session(
                eq("Bearer consumer-token"), eq("support-test"), startsWith("00-"));
    }

    @Test
    void rejectsMissingBearerBeforeCallingIdentity() {
        ConsumerIdentityClient identity = mock(ConsumerIdentityClient.class);
        SupportBusinessException error = assertThrows(SupportBusinessException.class,
                () -> new SupportConsumerAuthority(
                        identity, new MockHttpServletRequest()).require());

        assertEquals(401, error.status());
        assertEquals("UNAUTHORIZED", error.code());
        verifyNoInteractions(identity);
    }
}
