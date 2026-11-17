package com.roamly.merchant.client;

import com.roamly.merchant.exception.BusinessException;
import com.roamly.api.platform.ApplicationMediaCommand;
import com.roamly.api.platform.ApplicationMediaSnapshot;
import com.roamly.api.platform.MerchantAvatarBindingCommand;
import com.roamly.api.platform.MerchantAvatarBindingSnapshot;
import com.roamly.clients.platform.PlatformMediaClient;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Set;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.json.JsonMapper;

/** 将入驻媒体调用限制在已审查命令和私有读取路径，并只透传固定业务错误。 */
@Slf4j
@Service
public class ApplicationMediaGateway {
    private static final String TRACE_PATTERN = "00-(?!0{32}-)[a-f0-9]{32}-(?!0{16}-)[a-f0-9]{16}-0[01]";
    private static final Set<String> BAD_REQUEST = Set.of(
            "MERCHANT_APPLICATION_INCOMPLETE", "BUSINESS_MEDIA_INVALID_TYPE", "INVALID_ID");
    private static final Set<String> CONFLICT = Set.of(
            "BUSINESS_MEDIA_EXPIRED", "BUSINESS_MEDIA_ALREADY_BOUND", "BUSINESS_MEDIA_IDEMPOTENCY_CONFLICT");

    private final PlatformMediaClient client;
    private final HttpServletRequest request;
    private final JsonMapper json = JsonMapper.builder().build();

    public ApplicationMediaGateway(PlatformMediaClient client, HttpServletRequest request) {
        this.client = client;
        this.request = request;
    }

    /** 校验并续租入驻申请引用的临时媒体。 */
    public ApplicationMediaSnapshot renew(String idempotencyKey, ApplicationMediaCommand command) {
        Context context = context();
        try {
            return client.validateAndRenew(idempotencyKey, command, context.requestId(), context.traceparent());
        } catch (FeignException exception) {
            throw translate(exception);
        }
    }

    /** 将入驻申请媒体绑定到已提交申请。 */
    public ApplicationMediaSnapshot bind(String idempotencyKey, ApplicationMediaCommand command) {
        Context context = context();
        try {
            return client.bind(idempotencyKey, command, context.requestId(), context.traceparent());
        } catch (FeignException exception) {
            throw translate(exception);
        }
    }

    /** 后台恢复使用独立追踪上下文重放原入驻媒体绑定命令。 */
    public ApplicationMediaSnapshot bindForRecovery(String idempotencyKey, ApplicationMediaCommand command) {
        Context context = backgroundContext();
        try {
            return client.bind(idempotencyKey, command, context.requestId(), context.traceparent());
        } catch (FeignException exception) {
            throw translate(exception);
        }
    }

    /** 查询入驻申请当前绑定媒体的最小快照。 */
    public ApplicationMediaSnapshot snapshot(ApplicationMediaCommand command) {
        Context context = context();
        try {
            return client.snapshot(command, context.requestId(), context.traceparent());
        } catch (FeignException exception) {
            throw translate(exception);
        }
    }

    /** 准备绑定新头像但保留旧头像。 */
    public MerchantAvatarBindingSnapshot prepareAvatar(
            String idempotencyKey, MerchantAvatarBindingCommand command) {
        Context context = context();
        try {
            return client.prepareMerchantAvatar(idempotencyKey, command, context.requestId(), context.traceparent());
        } catch (FeignException exception) {
            throw translate(exception);
        }
    }

    /** merchant本地引用提交后释放旧头像。 */
    public MerchantAvatarBindingSnapshot releaseAvatar(
            String idempotencyKey, MerchantAvatarBindingCommand command) {
        Context context = context();
        try {
            return client.releasePreviousMerchantAvatar(
                    idempotencyKey, command, context.requestId(), context.traceparent());
        } catch (FeignException exception) {
            throw translate(exception);
        }
    }

    /** 返回当前入口的受控追踪ID，用于本地头像Outbox。 */
    public String traceId() {
        return context().requestId();
    }

    /** 读取platform已确认属于申请的私有媒体字节和权威响应元数据。 */
    public MediaContent readContent(String applicationId, String mediaId) {
        Context context = context();
        try {
            ResponseEntity<byte[]> response = client.applicationContent(
                    applicationId, mediaId, context.requestId(), context.traceparent());
            byte[] content = response.getBody();
            String mimeType = response.getHeaders().getContentType() == null
                    ? null : response.getHeaders().getContentType().toString();
            String filename = response.getHeaders().getContentDisposition().getFilename();
            if (content == null || mimeType == null || filename == null) {
                throw new IllegalStateException("Platform media response metadata incomplete");
            }
            return new MediaContent(content, mimeType, filename);
        } catch (FeignException exception) {
            throw translate(exception);
        } catch (RuntimeException exception) {
            log.warn("[商户入驻] platform媒体内容响应无效，异常类型={}",
                    exception.getClass().getSimpleName());
            throw new BusinessException(503, "PLATFORM_MEDIA_SERVICE_UNAVAILABLE", "经营媒体服务暂不可用");
        }
    }

    private Context context() {
        String requestId = request.getHeader("X-Roamly-Request-Id");
        if (requestId == null || !requestId.matches("[A-Za-z0-9._:-]{1,128}")) {
            requestId = UUID.randomUUID().toString();
        }
        String traceparent = request.getHeader("traceparent");
        if (traceparent == null || !traceparent.matches(TRACE_PATTERN)) {
            traceparent = "00-" + UUID.randomUUID().toString().replace("-", "") + "-1234567890123456-01";
        }
        return new Context(requestId, traceparent);
    }

    private Context backgroundContext() {
        String requestId = "merchant-application-recovery-" + UUID.randomUUID();
        String traceparent = "00-" + UUID.randomUUID().toString().replace("-", "")
                + "-1234567890123456-01";
        return new Context(requestId, traceparent);
    }

    private BusinessException translate(FeignException exception) {
        String code = "";
        try {
            code = json.readTree(exception.contentUTF8()).path("code").asString();
        } catch (RuntimeException ignored) {
            // Arbitrary downstream bodies are never propagated.
        }
        if (exception.status() == 400 && BAD_REQUEST.contains(code)) {
            return BusinessException.badRequest(code, reviewedMessage(code));
        }
        if (exception.status() == 403 && code.equals("BUSINESS_MEDIA_NOT_OWNED")) {
            return BusinessException.forbidden(code, "经营媒体不属于当前商户");
        }
        if (exception.status() == 404 && code.equals("BUSINESS_MEDIA_NOT_FOUND")) {
            return BusinessException.notFound(code, "经营媒体不存在");
        }
        if (exception.status() == 409 && CONFLICT.contains(code)) {
            return BusinessException.conflict(code, reviewedMessage(code));
        }
        if (exception.status() == 409 && code.equals("MERCHANT_ACCOUNT_CONFLICT")) {
            return BusinessException.conflict(code, "账号头像已发生变化");
        }
        if (exception.status() == 503 && code.equals("OBJECT_STORAGE_UNAVAILABLE")) {
            return new BusinessException(503, code, "对象存储暂不可用");
        }
        log.warn("[商户入驻] platform媒体调用失败，status={}", exception.status());
        return new BusinessException(503, "PLATFORM_MEDIA_SERVICE_UNAVAILABLE", "经营媒体服务暂不可用");
    }

    private String reviewedMessage(String code) {
        return switch (code) {
            case "MERCHANT_APPLICATION_INCOMPLETE" -> "经营媒体不能重复引用";
            case "BUSINESS_MEDIA_INVALID_TYPE" -> "经营媒体用途与表单位置不匹配";
            case "INVALID_ID" -> "经营媒体ID格式无效";
            case "BUSINESS_MEDIA_EXPIRED" -> "临时经营媒体已过期";
            case "BUSINESS_MEDIA_ALREADY_BOUND" -> "经营媒体已绑定其他业务";
            case "BUSINESS_MEDIA_IDEMPOTENCY_CONFLICT" -> "媒体命令幂等键冲突";
            default -> "经营媒体请求失败";
        };
    }

    private record Context(String requestId, String traceparent) {}

    /** 私有媒体字节和外部响应所需的权威元数据。 */
    public record MediaContent(byte[] content, String mimeType, String filename) {
        public MediaContent { content = content.clone(); }
        @Override public byte[] content() { return content.clone(); }
    }
}
