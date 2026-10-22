package com.roamly.product;

import com.ray.exception.BusinessException;
import com.roamly.api.platform.VoucherMediaQuery;
import com.roamly.api.platform.VoucherMediaSnapshot;
import com.roamly.clients.ProductMediaClient;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Arrays;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** 读取platform权威校验后的券媒体字节和响应元数据。 */
@Component
public class ProductMediaGateway {
    private final ProductMediaClient client;
    private final HttpServletRequest request;
    private final JsonMapper json;

    public ProductMediaGateway(ProductMediaClient client, HttpServletRequest request, JsonMapper json) {
        this.client = client;
        this.request = request;
        this.json = json;
    }

    public ProductMediaContent content(Long productId, Long mediaId) {
        RequestContext context = context();
        try {
            ResponseEntity<byte[]> response = client.content(
                    productId.toString(), mediaId.toString(), context.requestId(), context.traceparent());
            byte[] content = response.getBody();
            String mimeType = response.getHeaders().getContentType() == null
                    ? null : response.getHeaders().getContentType().toString();
            String filename = response.getHeaders().getContentDisposition().getFilename();
            if (content == null || mimeType == null || filename == null) {
                throw new IllegalStateException("Platform product media response metadata incomplete");
            }
            return new ProductMediaContent(content, mimeType, filename);
        } catch (FeignException exception) {
            String code = downstreamCode(exception);
            if (exception.status() == 404 && "VOUCHER_MEDIA_NOT_FOUND".equals(code)) {
                throw BusinessException.notFound("VOUCHER_MEDIA_NOT_FOUND", "团购商品图片不存在");
            }
            if (exception.status() == 503 && "OBJECT_STORAGE_UNAVAILABLE".equals(code)) {
                throw new BusinessException(503, code, "对象存储暂不可用");
            }
            throw new BusinessException(503, "PRODUCT_MEDIA_SERVICE_UNAVAILABLE", "商品媒体服务暂不可用");
        } catch (BusinessException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new BusinessException(503, "PRODUCT_MEDIA_SERVICE_UNAVAILABLE", "商品媒体服务暂不可用");
        }
    }

    /** 返回platform按商品归属和媒体用途核验后的有序摘要。 */
    public VoucherMediaSnapshot summaries(Long productId, String coverMediaId, java.util.List<String> detailMediaIds) {
        if (coverMediaId == null && detailMediaIds.isEmpty()) {
            return new VoucherMediaSnapshot(null, java.util.List.of());
        }
        RequestContext context = context();
        try {
            return client.summaries(productId.toString(), new VoucherMediaQuery(coverMediaId, detailMediaIds),
                    context.requestId(), context.traceparent());
        } catch (FeignException exception) {
            String code = downstreamCode(exception);
            if (exception.status() == 404 && ("VOUCHER_MEDIA_NOT_FOUND".equals(code)
                    || "BUSINESS_MEDIA_NOT_FOUND".equals(code))) {
                throw BusinessException.notFound("VOUCHER_MEDIA_NOT_FOUND", "团购商品图片不存在");
            }
            throw new BusinessException(503, "PRODUCT_MEDIA_SERVICE_UNAVAILABLE", "商品媒体服务暂不可用");
        } catch (BusinessException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new BusinessException(503, "PRODUCT_MEDIA_SERVICE_UNAVAILABLE", "商品媒体服务暂不可用");
        }
    }

    private RequestContext context() {
        String requestId = request.getHeader("X-Roamly-Request-Id");
        String traceparent = request.getHeader("traceparent");
        if (requestId == null || requestId.isBlank() || traceparent == null || traceparent.isBlank()) {
            throw new BusinessException(500, "INVALID_REQUEST_CONTEXT", "请求链路上下文缺失");
        }
        return new RequestContext(requestId, traceparent);
    }

    private String downstreamCode(FeignException exception) {
        try {
            return json.readTree(exception.contentUTF8()).path("code").asString();
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    public record ProductMediaContent(byte[] content, String mimeType, String filename) {
        public ProductMediaContent {
            content = Arrays.copyOf(content, content.length);
        }
        @Override public byte[] content() { return Arrays.copyOf(content, content.length); }
    }
    private record RequestContext(String requestId, String traceparent) {}
}
