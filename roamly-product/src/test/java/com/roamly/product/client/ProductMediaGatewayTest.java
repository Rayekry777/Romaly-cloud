package com.roamly.product.client;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.roamly.product.exception.BusinessException;
import com.roamly.clients.platform.ProductMediaClient;
import com.roamly.api.platform.BusinessMediaSummary;
import com.roamly.api.platform.VoucherMediaQuery;
import com.roamly.api.platform.VoucherMediaSnapshot;
import feign.FeignException;
import feign.Request;
import feign.Response;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.json.JsonMapper;

class ProductMediaGatewayTest {
    private static final String TRACE = "00-12345678901234567890123456789012-1234567890123456-01";

    @Test
    void preservesContentAndReviewedDownstreamErrors() {
        ProductMediaClient client = mock(ProductMediaClient.class);
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getHeader("X-Roamly-Request-Id")).thenReturn("request-media");
        when(request.getHeader("traceparent")).thenReturn(TRACE);
        var gateway = new ProductMediaGateway(client, request, JsonMapper.builder().build());
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.IMAGE_PNG);
        headers.setContentDispositionFormData("inline", "cover.png");
        when(client.content("3", "7", "request-media", TRACE))
                .thenReturn(new ResponseEntity<>(new byte[] {1, 2}, headers, 200));

        assertArrayEquals(new byte[] {1, 2}, gateway.content(3L, 7L).content());

        when(client.content("3", "8", "request-media", TRACE)).thenThrow(feign(404,
                "{\"code\":\"VOUCHER_MEDIA_NOT_FOUND\"}"));
        assertEquals("VOUCHER_MEDIA_NOT_FOUND",
                assertThrows(BusinessException.class, () -> gateway.content(3L, 8L)).code());
        when(client.content("3", "9", "request-media", TRACE)).thenThrow(feign(503,
                "{\"code\":\"OBJECT_STORAGE_UNAVAILABLE\"}"));
        assertEquals("OBJECT_STORAGE_UNAVAILABLE",
                assertThrows(BusinessException.class, () -> gateway.content(3L, 9L)).code());
    }

    @Test
    void readsBodyBoundSummariesAndFailsClosedOnPlatformErrors() {
        ProductMediaClient client = mock(ProductMediaClient.class);
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getHeader("X-Roamly-Request-Id")).thenReturn("request-summary");
        when(request.getHeader("traceparent")).thenReturn("trace-summary");
        var gateway = new ProductMediaGateway(client, request, JsonMapper.builder().build());
        var query = new VoucherMediaQuery("7", java.util.List.of("8"));
        var expected = new VoucherMediaSnapshot(new BusinessMediaSummary("7", "VOUCHER_COVER", "券封面",
                "cover.png", "image/png", 2, 320, 320, "/content/7", null), java.util.List.of());
        when(client.summaries("3", query, "request-summary", "trace-summary")).thenReturn(expected);

        assertEquals(expected, gateway.summaries(3L, "7", java.util.List.of("8")));

        when(client.summaries("4", query, "request-summary", "trace-summary"))
                .thenThrow(feign(404, "{\"code\":\"VOUCHER_MEDIA_NOT_FOUND\"}"));
        assertEquals("VOUCHER_MEDIA_NOT_FOUND", assertThrows(BusinessException.class,
                () -> gateway.summaries(4L, "7", java.util.List.of("8"))).code());
    }

    private FeignException feign(int status, String body) {
        Request request = Request.create(Request.HttpMethod.GET, "/internal", Map.of(), null,
                StandardCharsets.UTF_8, null);
        Response response = Response.builder().status(status).reason("downstream")
                .request(request).body(body, StandardCharsets.UTF_8).build();
        return FeignException.errorStatus("productMedia", response);
    }
}
