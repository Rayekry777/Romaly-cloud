package com.roamly.content.client;

import com.roamly.content.exception.BusinessException;
import com.roamly.api.platform.PostMediaBindingCommand;
import com.roamly.api.platform.PostMediaBindingSnapshot;
import com.roamly.api.platform.PostMediaOperationCommand;
import com.roamly.clients.platform.PostMediaClient;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 动态媒体准备、提交、回滚和恢复查询的唯一content出口。 */
@Slf4j
@Service
public class PostMediaGateway {
    private static final Set<String> BAD_REQUEST = Set.of("INVALID_ID", "INVALID_ARGUMENT");
    private static final Set<String> FORBIDDEN = Set.of("MEDIA_NOT_OWNED");
    private static final Set<String> NOT_FOUND = Set.of("MEDIA_NOT_FOUND");
    private static final Set<String> CONFLICT = Set.of("MEDIA_PURPOSE_MISMATCH", "MEDIA_ALREADY_BOUND",
            "MEDIA_EXPIRED", "MEDIA_BINDING_IN_PROGRESS", "MEDIA_BINDING_NOT_FOUND",
            "MEDIA_BINDING_ROLLED_BACK", "MEDIA_BINDING_COMMITTED", "MEDIA_BINDING_CHANGED",
            "IDEMPOTENCY_KEY_REUSED");
    private static final Map<String, String> MESSAGES = Map.ofEntries(
            Map.entry("INVALID_ID", "媒体或动态ID格式无效"),
            Map.entry("INVALID_ARGUMENT", "动态媒体最多9个且不能重复"),
            Map.entry("MEDIA_NOT_OWNED", "无权使用该媒体资产"),
            Map.entry("MEDIA_NOT_FOUND", "媒体资产不存在"),
            Map.entry("MEDIA_PURPOSE_MISMATCH", "图片用途与动态不一致，请重新上传"),
            Map.entry("MEDIA_ALREADY_BOUND", "媒体资产已绑定其他业务"),
            Map.entry("MEDIA_EXPIRED", "临时媒体已过期或删除"),
            Map.entry("MEDIA_BINDING_IN_PROGRESS", "该动态已有未完成的媒体操作"),
            Map.entry("MEDIA_BINDING_NOT_FOUND", "动态媒体操作不存在或已被替换"),
            Map.entry("MEDIA_BINDING_ROLLED_BACK", "动态媒体操作已回滚"),
            Map.entry("MEDIA_BINDING_COMMITTED", "动态媒体操作已提交"),
            Map.entry("MEDIA_BINDING_CHANGED", "动态媒体状态已发生变化"),
            Map.entry("IDEMPOTENCY_KEY_REUSED", "媒体命令幂等键已用于不同请求"));

    private final PostMediaClient client;
    private final HttpServletRequest request;
    private final JsonMapper json = JsonMapper.builder().build();

    public PostMediaGateway(PostMediaClient client, HttpServletRequest request) {
        this.client = client;
        this.request = request;
    }

    /** 请求platform锁定动态的完整目标媒体集合。 */
    public PostMediaBindingSnapshot prepare(String key, PostMediaBindingCommand command) {
        Context context = context();
        try { return require(client.prepare(key, command, context.requestId(), context.traceparent())); }
        catch (FeignException exception) { throw translate(exception); }
    }

    /** content本地提交后确认platform媒体集合。 */
    public PostMediaBindingSnapshot commit(String key, PostMediaOperationCommand command) {
        Context context = context();
        try { return require(client.commit(key, command, context.requestId(), context.traceparent())); }
        catch (FeignException exception) { throw translate(exception); }
    }

    /** content本地失败后释放本次新增的platform媒体。 */
    public PostMediaBindingSnapshot rollback(String key, PostMediaOperationCommand command) {
        Context context = context();
        try { return require(client.rollback(key, command, context.requestId(), context.traceparent())); }
        catch (FeignException exception) { throw translate(exception); }
    }

    /** 查询platform保存的动态媒体恢复状态。 */
    public PostMediaBindingSnapshot snapshot(PostMediaOperationCommand command) {
        Context context = context();
        try { return require(client.snapshot(command, context.requestId(), context.traceparent())); }
        catch (FeignException exception) { throw translate(exception); }
    }

    /** 返回入口请求ID，供本地Outbox保留跨服务链路标识。 */
    public String traceId() { return context().requestId(); }

    private PostMediaBindingSnapshot require(PostMediaBindingSnapshot value) {
        if (value == null || value.postId() == null || value.operationId() == null || value.state() == null) {
            throw unavailable();
        }
        return value;
    }

    private BusinessException translate(FeignException exception) {
        String code = "";
        try { code = json.readTree(exception.contentUTF8()).path("code").asString(); }
        catch (RuntimeException ignored) { }
        String message = MESSAGES.getOrDefault(code, "动态媒体服务暂不可用");
        if (exception.status() == 400 && BAD_REQUEST.contains(code)) return BusinessException.badRequest(code, message);
        if (exception.status() == 403 && FORBIDDEN.contains(code)) return new BusinessException(403, code, message);
        if (exception.status() == 404 && NOT_FOUND.contains(code)) return BusinessException.notFound(code, message);
        if (exception.status() == 409 && CONFLICT.contains(code)) return new BusinessException(409, code, message);
        log.warn("[动态媒体] platform调用失败，status={}", exception.status());
        return unavailable();
    }

    private BusinessException unavailable() {
        return new BusinessException(503, "PLATFORM_MEDIA_SERVICE_UNAVAILABLE", "动态媒体服务暂不可用");
    }

    private Context context() {
        String requestId = request.getHeader("X-Roamly-Request-Id");
        if (requestId == null || !requestId.matches("[A-Za-z0-9._:-]{1,128}")) requestId = UUID.randomUUID().toString();
        String trace = request.getHeader("traceparent");
        if (trace == null || !trace.matches("00-(?!0{32}-)[a-f0-9]{32}-(?!0{16}-)[a-f0-9]{16}-0[01]")) {
            trace = "00-" + UUID.randomUUID().toString().replace("-", "") + "-1234567890123456-01";
        }
        return new Context(requestId, trace);
    }

    private record Context(String requestId, String traceparent) {}
}
