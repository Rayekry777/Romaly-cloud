package com.roamly.merchant.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.matches;

import com.roamly.api.platform.ApplicationMediaCommand;
import com.roamly.api.platform.ApplicationMediaSnapshot;
import com.roamly.api.platform.BusinessMediaSummary;
import com.roamly.api.platform.MerchantAvatarBindingCommand;
import com.roamly.api.platform.MerchantAvatarBindingSnapshot;
import com.roamly.clients.platform.PlatformMediaClient;
import com.roamly.clients.platform.ReviewMediaClient;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

class ApplicationMediaGatewayTest {
    @Test
    void bindsInboundRequestAndTraceContextWithoutForwardingBearer() {
        PlatformMediaClient client = mock(PlatformMediaClient.class);
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getHeader("X-Roamly-Request-Id")).thenReturn("request-1");
        when(request.getHeader("traceparent"))
                .thenReturn("00-0123456789abcdef0123456789abcdef-0123456789abcdef-01");
        var command = new ApplicationMediaCommand("8", "20", "9", List.of("10"));
        var expected = new ApplicationMediaSnapshot(List.of());
        when(client.bind("binding-key", command, "request-1",
                "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01")).thenReturn(expected);

        ApplicationMediaSnapshot result = new ApplicationMediaGateway(client, request).bind("binding-key", command);

        assertEquals(expected, result);
        verify(client).bind("binding-key", command, "request-1",
                "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01");
    }

    @Test
    void forwardsAvatarPrepareAndReleaseWithControlledContext() {
        PlatformMediaClient client = mock(PlatformMediaClient.class);
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getHeader("X-Roamly-Request-Id")).thenReturn("request-2");
        String traceparent = "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01";
        when(request.getHeader("traceparent")).thenReturn(traceparent);
        var command = new MerchantAvatarBindingCommand("8", "10", "9");
        var summary = new BusinessMediaSummary("10", "MERCHANT_AVATAR", "商户头像", "avatar.png",
                "image/png", 128, 64, 64, "/content", LocalDateTime.now().plusMinutes(30));
        var expected = new MerchantAvatarBindingSnapshot(summary, "9");
        when(client.prepareMerchantAvatar("prepare-key", command, "request-2", traceparent))
                .thenReturn(expected);
        when(client.releasePreviousMerchantAvatar("release-key", command, "request-2", traceparent))
                .thenReturn(expected);
        ApplicationMediaGateway gateway = new ApplicationMediaGateway(client, request);

        assertEquals(expected, gateway.prepareAvatar("prepare-key", command));
        assertEquals(expected, gateway.releaseAvatar("release-key", command));
        verify(client).prepareMerchantAvatar("prepare-key", command, "request-2", traceparent);
        verify(client).releasePreviousMerchantAvatar("release-key", command, "request-2", traceparent);
    }

    @Test
    void createsControlledContextForBackgroundReviewRecovery() {
        ReviewMediaClient client = mock(ReviewMediaClient.class);
        HttpServletRequest request = mock(HttpServletRequest.class);
        var command = new com.roamly.api.platform.ReviewMediaOperationCommand("20", "operation-1");
        var expected = new com.roamly.api.platform.ReviewMediaBindingSnapshot(
                "20", "operation-1", "COMMITTED", List.of());
        when(client.snapshot(org.mockito.ArgumentMatchers.eq(command),
                matches("merchant-review-recovery-[0-9a-f-]{36}"),
                matches("00-[a-f0-9]{32}-[a-f0-9]{16}-01"))).thenReturn(expected);

        var gateway = new ReviewMediaGateway(client, request);

        assertEquals(expected, gateway.snapshotForRecovery(command));
        verify(client).snapshot(org.mockito.ArgumentMatchers.eq(command),
                matches("merchant-review-recovery-[0-9a-f-]{36}"),
                matches("00-[a-f0-9]{32}-[a-f0-9]{16}-01"));
    }

    @Test
    void createsControlledContextForBackgroundApplicationRecovery() {
        PlatformMediaClient client = mock(PlatformMediaClient.class);
        HttpServletRequest request = mock(HttpServletRequest.class);
        var command = new ApplicationMediaCommand("8", "20", "9", List.of("10"));
        var expected = new ApplicationMediaSnapshot(List.of());
        when(client.bind(org.mockito.ArgumentMatchers.eq("binding-key"),
                org.mockito.ArgumentMatchers.eq(command),
                matches("merchant-application-recovery-[0-9a-f-]{36}"),
                matches("00-[a-f0-9]{32}-[a-f0-9]{16}-01"))).thenReturn(expected);

        var gateway = new ApplicationMediaGateway(client, request);

        assertEquals(expected, gateway.bindForRecovery("binding-key", command));
    }
}
