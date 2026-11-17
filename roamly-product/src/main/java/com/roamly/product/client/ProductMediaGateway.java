package com.roamly.product.client;

import com.roamly.product.exception.BusinessException;
import com.roamly.api.platform.VoucherMediaBindingCommand;
import com.roamly.api.platform.VoucherMediaBindingSnapshot;
import com.roamly.api.platform.VoucherMediaOperationCommand;
import com.roamly.api.platform.VoucherMediaQuery;
import com.roamly.api.platform.VoucherMediaSnapshot;
import com.roamly.api.platform.VoucherMediaCopyCommand;
import com.roamly.clients.platform.ProductMediaClient;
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

    /** 在product本地事务前锁定并校验完整媒体目标集合。 */
    public VoucherMediaBindingSnapshot prepare(String operationId, String merchantAccountId, Long productId,
            String coverMediaId, java.util.List<String> detailMediaIds) {
        RequestContext context = context();
        try {
            return client.prepare(operationId, new VoucherMediaBindingCommand(productId.toString(),
                    merchantAccountId, coverMediaId, detailMediaIds, operationId),
                    context.requestId(), context.traceparent());
        } catch (FeignException exception) {
            throw mediaCommandFailure(exception);
        } catch (RuntimeException exception) {
            throw new BusinessException(503, "PRODUCT_MEDIA_SERVICE_UNAVAILABLE", "商品媒体服务暂不可用");
        }
    }

    /** 复制源商品私有对象，并准备为目标商品的独立媒体集合。 */
    public VoucherMediaBindingSnapshot copy(String operationId, String merchantAccountId,
            Long sourceProductId, Long targetProductId, String coverMediaId,
            java.util.List<String> detailMediaIds) {
        RequestContext context = context();
        try {
            return client.copy(operationId, new VoucherMediaCopyCommand(sourceProductId.toString(),
                    targetProductId.toString(), merchantAccountId, coverMediaId, detailMediaIds, operationId),
                    context.requestId(), context.traceparent());
        } catch (FeignException exception) {
            throw mediaCommandFailure(exception);
        } catch (RuntimeException exception) {
            throw new BusinessException(503, "PRODUCT_MEDIA_SERVICE_UNAVAILABLE", "商品媒体服务暂不可用");
        }
    }

    /** 提交已准备的媒体变更，清理被替换的旧媒体。 */
    public VoucherMediaBindingSnapshot commit(String operationId, Long productId) {
        return operate(operationId, productId, true);
    }

    /** 回滚未提交的媒体准备，将新增媒体恢复为临时态。 */
    public VoucherMediaBindingSnapshot rollback(String operationId, Long productId) {
        return operate(operationId, productId, false);
    }

    /** 查询媒体变更恢复状态，用于远程响应不确定后的收敛。 */
    public VoucherMediaBindingSnapshot bindingSnapshot(String operationId, Long productId) {
        RequestContext context = context();
        try {
            return client.bindingSnapshot(new VoucherMediaOperationCommand(productId.toString(), operationId),
                    context.requestId(), context.traceparent());
        } catch (FeignException exception) {
            throw mediaCommandFailure(exception);
        } catch (RuntimeException exception) {
            throw new BusinessException(503, "PRODUCT_MEDIA_SERVICE_UNAVAILABLE", "商品媒体服务暂不可用");
        }
    }

    private VoucherMediaBindingSnapshot operate(String operationId, Long productId, boolean commit) {
        RequestContext context = context();
        try {
            VoucherMediaOperationCommand command = new VoucherMediaOperationCommand(productId.toString(), operationId);
            return commit
                    ? client.commit(operationId, command, context.requestId(), context.traceparent())
                    : client.rollback(operationId, command, context.requestId(), context.traceparent());
        } catch (FeignException exception) {
            throw mediaCommandFailure(exception);
        } catch (RuntimeException exception) {
            throw new BusinessException(503, "PRODUCT_MEDIA_SERVICE_UNAVAILABLE", "商品媒体服务暂不可用");
        }
    }

    private BusinessException mediaCommandFailure(FeignException exception) {
        String code = downstreamCode(exception);
        if (exception.status() == 404) {
            return BusinessException.notFound("VOUCHER_MEDIA_NOT_FOUND", "团购商品图片不存在");
        }
        if (exception.status() == 409) {
            return new BusinessException(409,
                    code.isBlank() ? "VOUCHER_MEDIA_STATE_CONFLICT" : code, "团购商品图片状态已变化");
        }
        if (exception.status() == 400) {
            return BusinessException.badRequest(
                    code.isBlank() ? "VOUCHER_MEDIA_INVALID" : code, "团购商品图片不符合绑定要求");
        }
        return new BusinessException(503, "PRODUCT_MEDIA_SERVICE_UNAVAILABLE", "商品媒体服务暂不可用");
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
