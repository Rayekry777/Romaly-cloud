package com.roamly.merchant.client;

import com.roamly.merchant.exception.BusinessException;
import com.roamly.api.platform.ReviewMediaBindingCommand;
import com.roamly.api.platform.ReviewMediaBindingSnapshot;
import com.roamly.api.platform.ReviewMediaOperationCommand;
import com.roamly.clients.platform.ReviewMediaClient;
import com.roamly.merchant.security.AdminAuthorityService;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 点评媒体准备、提交、回滚和恢复查询的唯一merchant出口。 */
@Slf4j
@Service
public class ReviewMediaGateway {
    private static final Set<String> BAD_REQUEST = Set.of("INVALID_ID", "INVALID_ARGUMENT");
    private static final Set<String> FORBIDDEN = Set.of("MEDIA_NOT_OWNED");
    private static final Set<String> NOT_FOUND = Set.of("MEDIA_NOT_FOUND");
    private static final Set<String> CONFLICT = Set.of("MEDIA_PURPOSE_MISMATCH", "MEDIA_ALREADY_BOUND",
            "MEDIA_EXPIRED", "MEDIA_BINDING_IN_PROGRESS", "MEDIA_BINDING_NOT_FOUND",
            "MEDIA_BINDING_ROLLED_BACK", "MEDIA_BINDING_COMMITTED", "MEDIA_BINDING_CHANGED",
            "IDEMPOTENCY_KEY_REUSED");
    private static final Map<String, String> MESSAGES = Map.ofEntries(
            Map.entry("INVALID_ID", "媒体或点评ID格式无效"),
            Map.entry("INVALID_ARGUMENT", "点评媒体最多9个且不能重复"),
            Map.entry("MEDIA_NOT_OWNED", "无权使用该媒体资产"),
            Map.entry("MEDIA_NOT_FOUND", "媒体资产不存在"),
            Map.entry("MEDIA_PURPOSE_MISMATCH", "图片用途与点评不一致，请重新上传"),
            Map.entry("MEDIA_ALREADY_BOUND", "媒体资产已绑定其他业务"),
            Map.entry("MEDIA_EXPIRED", "临时媒体已过期或删除"),
            Map.entry("MEDIA_BINDING_IN_PROGRESS", "该点评已有未完成的媒体操作"),
            Map.entry("MEDIA_BINDING_NOT_FOUND", "点评媒体操作不存在或已被替换"),
            Map.entry("MEDIA_BINDING_ROLLED_BACK", "点评媒体操作已回滚"),
            Map.entry("MEDIA_BINDING_COMMITTED", "点评媒体操作已提交"),
            Map.entry("MEDIA_BINDING_CHANGED", "点评媒体状态已发生变化"),
            Map.entry("IDEMPOTENCY_KEY_REUSED", "媒体命令幂等键已用于不同请求"));

    private final ReviewMediaClient client;
    private final HttpServletRequest request;
    private final JsonMapper json = JsonMapper.builder().build();

    public ReviewMediaGateway(ReviewMediaClient client, HttpServletRequest request) {
        this.client = client;
        this.request = request;
    }

    /** 在merchant本地事务前锁定点评的完整目标媒体集合。 */
    public ReviewMediaBindingSnapshot prepare(String key, ReviewMediaBindingCommand command) {
        var context = AdminAuthorityService.context(request);
        try { return require(client.prepare(key, command, context.requestId(), context.traceparent())); }
        catch (FeignException exception) { throw translate(exception); }
    }

    /** merchant本地事务提交后确认媒体集合并触发旧对象清理。 */
    public ReviewMediaBindingSnapshot commit(String key, ReviewMediaOperationCommand command) {
        var context = AdminAuthorityService.context(request);
        try { return require(client.commit(key, command, context.requestId(), context.traceparent())); }
        catch (FeignException exception) { throw translate(exception); }
    }

    /** merchant本地事务失败后释放本次准备新增的媒体。 */
    public ReviewMediaBindingSnapshot rollback(String key, ReviewMediaOperationCommand command) {
        var context = AdminAuthorityService.context(request);
        try { return require(client.rollback(key, command, context.requestId(), context.traceparent())); }
        catch (FeignException exception) { throw translate(exception); }
    }

    /** 查询点评媒体操作的权威状态，供超时和崩溃恢复使用。 */
    public ReviewMediaBindingSnapshot snapshot(ReviewMediaOperationCommand command) {
        var context = AdminAuthorityService.context(request);
        try { return require(client.snapshot(command, context.requestId(), context.traceparent())); }
        catch (FeignException exception) { throw translate(exception); }
    }

    /** 后台恢复任务使用内部生成的追踪上下文查询权威状态。 */
    public ReviewMediaBindingSnapshot snapshotForRecovery(ReviewMediaOperationCommand command) {
        var context = backgroundContext();
        try { return require(client.snapshot(command, context.requestId(), context.traceparent())); }
        catch (FeignException exception) { throw translate(exception); }
    }

    /** 后台恢复任务以原事件派生幂等键确认已提交媒体集合。 */
    public ReviewMediaBindingSnapshot commitForRecovery(String key, ReviewMediaOperationCommand command) {
        var context = backgroundContext();
        try { return require(client.commit(key, command, context.requestId(), context.traceparent())); }
        catch (FeignException exception) { throw translate(exception); }
    }

    /** 返回当前入口请求ID，作为跨服务命令链路标识。 */
    public String traceId() { return AdminAuthorityService.context(request).requestId(); }

    private BackgroundContext backgroundContext() {
        String requestId = "merchant-review-recovery-" + UUID.randomUUID();
        String traceparent = "00-" + UUID.randomUUID().toString().replace("-", "")
                + "-1234567890123456-01";
        return new BackgroundContext(requestId, traceparent);
    }

    private ReviewMediaBindingSnapshot require(ReviewMediaBindingSnapshot value) {
        if (value == null || value.reviewId() == null || value.operationId() == null || value.state() == null) {
            throw new BusinessException(503, "PLATFORM_MEDIA_SERVICE_UNAVAILABLE", "点评媒体服务暂不可用");
        }
        return value;
    }

    private BusinessException translate(FeignException exception) {
        String code = "";
        try { code = json.readTree(exception.contentUTF8()).path("code").asString(); }
        catch (RuntimeException ignored) { }
        String message = MESSAGES.getOrDefault(code, "点评媒体服务暂不可用");
        if (exception.status() == 400 && BAD_REQUEST.contains(code)) return BusinessException.badRequest(code, message);
        if (exception.status() == 403 && FORBIDDEN.contains(code)) return BusinessException.forbidden(code, message);
        if (exception.status() == 404 && NOT_FOUND.contains(code)) return BusinessException.notFound(code, message);
        if (exception.status() == 409 && CONFLICT.contains(code)) return BusinessException.conflict(code, message);
        if (exception.status() == 503 && code.equals("OBJECT_STORAGE_UNAVAILABLE")) {
            return new BusinessException(503, code, "对象存储暂不可用");
        }
        log.warn("[商户点评媒体] platform调用失败，status={}", exception.status());
        return new BusinessException(503, "PLATFORM_MEDIA_SERVICE_UNAVAILABLE", "点评媒体服务暂不可用");
    }

    private record BackgroundContext(String requestId, String traceparent) {}
}
