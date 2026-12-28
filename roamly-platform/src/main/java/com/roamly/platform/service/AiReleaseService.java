package com.roamly.platform.service;

import com.roamly.platform.exception.BusinessException;
import com.roamly.platform.repository.AiConfigRepository;
import com.roamly.platform.repository.AiConfigRepository.Head;
import com.roamly.platform.repository.AiConfigRepository.Revision;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import jakarta.validation.constraints.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.*;

import static com.roamly.platform.service.AiPolicy.*;

/** 发布使用双指针校验、一次性确认和不可变版本。客户端不能选择目标环境或操作主体。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiReleaseService {
    private final AiEvaluationService evaluations;
    private final AiConfigRepository store;
    private final AiRuntimeRegistry registry;
    private final TransactionTemplate transaction;
    private final AiRetentionPreview retention;
    private final AiReleaseMonitor monitor;

    @Schema(description = "AI 编辑请求，配置必须完整且只能使用服务端白名单字段")
    public record Draft(
            @Schema(description = "预期生效版本") @NotBlank String baseRevision,
            @Schema(description = "当前编辑锁") @NotNull @PositiveOrZero Long lockVersion,
            @Schema(description = "完整配置对象") @NotNull Map<String, Object> config,
            @Schema(description = "变更说明") @Size(max = 200) String reason) {}

    @Schema(description = "二次核对与提交。版本编号按字符串传输")
    public record Command(
            @Schema(description = "发布或回滚") @Pattern(regexp = "PUBLISH|ROLLBACK") @NotBlank String action,
            @Schema(description = "发布源草稿") String draftId,
            @Schema(description = "回滚源版本") String sourceRevision,
            @Schema(description = "预期生效版本") @NotBlank String expectedActive,
            @Schema(description = "当前编辑锁") @NotNull @PositiveOrZero Long lockVersion,
            @Schema(description = "变更说明") @NotBlank @Size(max = 200) String reason,
            @Schema(description = "提交时使用的临时确认 ID") String confirmationId) {}

    @Schema(description = "诊断请求，LIVE 才尝试计费保护下的真实试调")
    public record Probe(@Schema(description = "仅配置诊断或真实试调")
                        @Pattern(regexp = "LOCAL|LIVE") @NotBlank String mode) {}

    private static BusinessException invalid() {
        return BusinessException.badRequest("AI_INVALID_REQUEST", "请检查操作类型、目标版本和变更原因");
    }

    private static String requestKey(String key) {
        if (key == null || !key.matches("[A-Za-z0-9_.:-]{8,128}")) throw invalid();
        return hash(key);
    }

    private static long id(String value) {
        if (value == null || !value.matches("[1-9][0-9]{0,17}")) throw invalid();
        return Long.parseLong(value);
    }

    private static void check(Head head, String expected, Long lock) {
        if (!Long.toString(head.active()).equals(expected) || !Objects.equals(head.version(), lock))
            throw BusinessException.conflict("AI_CONFIG_STALE", "配置已变更，请刷新。当前版本 " + head.active()
                    + "，编辑版本 " + head.version());
    }

    private static Map<String, Object> checked(Revision revision) {
        return checked(revision, false);
    }

    private static Map<String, Object> checked(Revision revision, boolean history) {
        var config = decode(revision.json());
        if (!hash(revision.json()).equals(revision.checksum()) || !validate(config, history).isEmpty())
            throw BusinessException.conflict("AI_INVALID_SNAPSHOT", "配置摘要或兼容性校验未通过");
        return config;
    }

    private Map<String, Object> config(long revision) {
        return revision == 0 ? BASIC : checked(store.revision(revision));
    }

    /** 读操作无副作用，不为未初始化环境自动创建版本。 */
    public Map<String, Object> current() {
        var h = store.head(false);
        var result = new LinkedHashMap<String, Object>();
        var active = config(h.active());
        result.put("envCode", ENV);
        result.put("activeRevision", Long.toString(h.active()));
        result.put("lockVersion", h.version());
        result.put("policyEpoch", h.epoch());
        result.put("draftId", h.draft() == null ? null : h.draft().toString());
        result.put("config", active);
        result.put("draft", h.draft() == null ? null : config(h.draft()));
        result.put("credentialConfigured", registry.credentials());
        result.put("checksum", hash(encode(active)));
        return result;
    }

    /** 新建不可变草稿，或仅进行逐字段结构检查。 */
    public Map<String, Object> draft(long actor, String key, Draft body, boolean save) {
        String digest = requestKey(key);
        var errors = validate(body.config());
        if (body.reason() != null && !safe(body.reason(), 200)) errors.put("reason", "请填写安全的变更说明");
        if (!errors.isEmpty()) return Map.of("valid", false, "errors", errors, "diff", List.of(),
                "checksum", "", "lockVersion", store.head(false).version());
        String json = encode(body.config());
        String fingerprint = hash(encode(Arrays.asList(actor, body.baseRevision(), body.lockVersion(), body.reason(), json)));
        Map<String, Object> result = transaction.execute(tx -> {
            var h = store.head(save);
            if (save) {
                Revision prior = store.request(digest);
                if (prior != null) {
                    if (!prior.fingerprint().equals(fingerprint)) throw AiRuntimeRegistry.conflict();
                    return draftResult(prior.id(), prior.id(), prior.checksum(), diff(config(prior.base()), checked(prior)));
                }
            }
            check(h, body.baseRevision(), body.lockVersion());
            long next = h.version() + 1;
            String checksum = hash(json);
            if (save) store.append(h, new Revision(next, "DRAFT", h.active(), null, json, checksum, actor,
                    body.reason() == null ? "保存草稿" : body.reason(), fingerprint, "", Instant.now()), digest, false);
            return draftResult(save ? Long.valueOf(next) : h.draft(), save ? next : h.version(), checksum,
                    diff(config(h.active()), body.config()));
        });
        // 跨域预览在释放指针锁后执行，不让下游延迟占用业务事务。
        var impact = impact(config(Long.parseLong(body.baseRevision())), body.config());
        if (!impact.isEmpty()) result.put("retentionImpact", impact);
        return result;
    }

    private Map<String, Object> draftResult(Long draft, long version, String checksum, List<String> diff) {
        var result = new LinkedHashMap<String, Object>();
        result.put("valid", true);
        result.put("draftId", draft == null ? null : draft.toString());
        result.put("lockVersion", version);
        result.put("errors", Map.of());
        result.put("diff", diff);
        result.put("checksum", checksum);
        return result;
    }

    private Revision target(Head h, Command command) {
        check(h, command.expectedActive(), command.lockVersion());
        if (!safe(command.reason(), 200)) throw invalid();
        boolean publish = "PUBLISH".equals(command.action());
        if (publish) {
            if (command.sourceRevision() != null || !Objects.equals(h.draft(), id(command.draftId()))) throw invalid();
        } else if (!"ROLLBACK".equals(command.action()) || command.draftId() != null
                || id(command.sourceRevision()) >= h.active()) throw invalid();
        var source = store.revision(id(publish ? command.draftId() : command.sourceRevision()));
        if (publish != "DRAFT".equals(source.kind()) || (publish && source.base() != h.active())) throw invalid();
        checked(source);
        return source;
    }

    private String binding(long actor, Command command, Revision source) {
        return hash(encode(List.of(ENV, "PLATFORM_ADMIN", actor, command.action(), source.id(), source.checksum(),
                command.expectedActive(), command.lockVersion(), command.reason(), registry.targets())));
    }

    private Map<String, Object> impact(Map<String, Object> current, Map<String, Object> candidate) {
        int previousDays = ((Number) value(current, "memory", "retentionDays")).intValue();
        int retentionDays = ((Number) value(candidate, "memory", "retentionDays")).intValue();
        if (retentionDays >= previousDays) return Map.of();
        var report = new LinkedHashMap<String, Object>();
        report.put("previousDays", previousDays);
        report.put("retentionDays", retentionDays);
        try {
            var totals = retention.count(previousDays, retentionDays);
            for (String key : List.of("affectedUsers", "affectedPreferences", "affectedSignals"))
                if (totals.get(key) == null || totals.get(key) < 0) throw new IllegalStateException("Invalid count");
            for (String key : List.of("affectedUsers", "affectedPreferences", "affectedSignals"))
                report.put(key, totals.get(key));
            report.put("available", true);
        } catch (RuntimeException ignored) {
            report.put("available", false);
        }
        return report;
    }

    private Map<String, Object> checkedImpact(long active, Revision source) {
        var report = impact(config(active), checked(source));
        if (Boolean.FALSE.equals(report.get("available")))
            throw new BusinessException(503, "AI_RETENTION_UNAVAILABLE", "暂时无法核实记忆影响范围，不能缩短保留期");
        return report;
    }

    private void preflight(Revision source) {
        var config = checked(source);
        if (!Boolean.TRUE.equals(config.get("enabled"))) return;
        boolean text = (enabled(config, "main", "enabled") || enabled(config, "light", "enabled"))
                && callsAvailable(value(config, "quota", "dailyLimit"));
        boolean audio = enabled(config, "audio", "asrEnabled") || enabled(config, "audio", "ttsEnabled");
        if ((text || audio) && !registry.credentials())
            throw BusinessException.conflict("AI_CREDENTIAL_UNAVAILABLE", "存在未就绪实例或未配置凭据");
        if (text && !registry.verified())
            throw BusinessException.conflict("AI_QUOTA_UNVERIFIED", "文本调用关闭或免费资格未核实");
    }

    /** 短时确认绑定操作、角色、操作者、当前版本、目标摘要、变更理由和部署清单。 */
    public Map<String, Object> confirm(long actor, String key, Command command) {
        String digest = requestKey(key);
        if (command.confirmationId() != null) throw invalid();
        var head = store.head(false);
        var source = target(head, command);
        preflight(source);
        evaluations.requirePassing(source);
        var report = checkedImpact(head.active(), source);
        var result = registry.confirm(digest, binding(actor, command, source));
        var response = new LinkedHashMap<String, Object>();
        response.put("confirmationId", result.get("confirmationId"));
        response.put("expiresAt", result.get("expiresAt"));
        response.put("checksum", source.checksum());
        response.put("diff", diff(config(head.active()), checked(source)));
        if (!report.isEmpty()) response.put("retentionImpact", report);
        return response;
    }

    /** 只在新版本事务提交后发通知。同一请求号重试不会再次切换策略。 */
    public Map<String, Object> release(long actor, String key, Command command, String action) {
        if (!action.equals(command.action())) throw invalid();
        String digest = requestKey(key);
        String fingerprint = hash(actor + "|" + encode(command));
        var prior = store.request(digest);
        if (prior != null) {
            if (!prior.fingerprint().equals(fingerprint)) throw AiRuntimeRegistry.conflict();
            return status(prior);
        }
        var previous = store.head(false);
        var candidate = target(previous, command);
        preflight(candidate);
        checkedImpact(previous.active(), candidate);
        Revision result = transaction.execute(tx -> {
            var h = store.head(true);
            var replay = store.request(digest);
            if (replay != null) {
                if (!replay.fingerprint().equals(fingerprint)) throw AiRuntimeRegistry.conflict();
                return replay;
            }
            var source = target(h, command);
            evaluations.requirePassing(source);
            registry.verify(command.confirmationId(), binding(actor, command, source));
            var next = new Revision(h.version() + 1, action.equals("PUBLISH") ? "RELEASE" : "ROLLBACK",
                    h.active(), source.id(), source.json(), source.checksum(), actor, command.reason(),
                    fingerprint, registry.targets(), Instant.now());
            // 仅文案和推理参数调整不会增加权限代次，回滚始终使历史许可失效。
            boolean advancePolicy = h.active() == 0 || "ROLLBACK".equals(action)
                    || diff(config(h.active()), checked(source)).stream()
                    .anyMatch(name -> !name.startsWith("prompts.") && !name.startsWith("inference."));
            store.append(h, next, digest, advancePolicy);
            return next;
        });
        log.info("[AI 配置] 指针变更已提交，环境={}，类型={}，版本={}", ENV, result.kind(), result.id());
        monitor.unknown();
        registry.notifyPublished(result);
        return status(result);
    }

    private Map<String, Object> status(Revision revision) {
        if (revision == null || revision.kind().equals("DRAFT"))
            throw BusinessException.notFound("AI_RELEASE_UNKNOWN", "未找到发布记录");
        return registry.status(revision, store.head(false).active());
    }

    /** 超时后允许操作者只读回查提交结果。 */
    public Map<String, Object> byRequest(long actor, String key) {
        var revision = store.request(requestKey(key));
        return status(revision != null && revision.actor() == actor ? revision : null);
    }

    /** 查看目标清单与实际回执。 */
    public Map<String, Object> status(String revision) { return status(store.revision(id(revision))); }

    private Map<String, Object> view(Revision r) {
        var config = checked(r, true);
        var data = new LinkedHashMap<String, Object>();
        data.put("id", Long.toString(r.id()));
        data.put("kind", r.kind());
        data.put("operatorId", Long.toString(r.actor()));
        data.put("reason", r.reason());
        data.put("createdAt", r.createdAt().toString());
        data.put("checksum", r.checksum());
        data.put("baseRevision", Long.toString(r.base()));
        data.put("sourceRevision", r.source() == null ? null : r.source().toString());
        data.put("config", config);
        data.put("diff", diff(r.base() == 0 ? BASIC : checked(store.revision(r.base()), true), config));
        return data;
    }

    /** 按环境读取版本详情。 */
    public Map<String, Object> revision(String value) { return view(store.revision(id(value))); }

    /** 分页读取版本及脱敏摘要。 */
    public Map<String, Object> history(int page, int size) {
        if (page < 1 || size < 1 || size > 100) throw invalid();
        return Map.of("items", store.list(page, size).stream().map(this::view).toList(), "total", store.head(false).version());
    }

    /** 返回模型、工具与部署就绪信息。 */
    public Map<String, Object> capabilities() {
        var usage = registry.usage();
        return Map.of("models", List.of(MODEL), "tools", TOOLS, "credentialConfigured", usage.get("credentialConfigured"),
                "quotaVerified", usage.get("quotaVerified"), "envCode", ENV);
    }

    /** 仅显式 LIVE 允许受保护的真实探测。 */
    public Map<String, Object> probe(long actor, String key, Probe body) {
        if (!"LOCAL".equals(body.mode()) && !"LIVE".equals(body.mode())) throw invalid();
        var h = store.head(false);
        return registry.probe(actor, requestKey(key), h.active(), "LIVE".equals(body.mode()),
                enabled(config(h.active()), "main", "enabled") ? "PLUS" : "FLASH");
    }

    /** 当前环境的真实调用统计与实例心跳。 */
    public Map<String, Object> usage() { return registry.usage(); }

    /** 经服务认证的内部完整快照与回执交换。 */
    public Map<String, Object> sync(Map<String, Object> heartbeat) {
        var h = store.head(false);
        var r = h.active() == 0 ? null : store.revision(h.active());
        if (r != null) checked(r);
        String json = r == null ? encode(BASIC) : r.json();
        return Map.of("revision", h.active(), "policyEpoch", h.epoch(), "configJson", json,
                "checksum", hash(json), "command", registry.heartbeat(heartbeat, h.active()),
                "usageAck", registry.ingest(heartbeat),
                "evaluationPending", evaluations.pending());
    }

    /** 即使管理员关闭页面，也独立审计发布最终结果。 */
    @Scheduled(fixedDelay = 10000, initialDelay = 10000)
    public void reconcile() {
        try {
            var head = store.head(false);
            if (head.active() == 0) {
                monitor.unknown();
                return;
            }
            var target = store.revision(head.active());
            monitor.observe(target, registry.status(target, head.active()));
        } catch (RuntimeException failure) {
            monitor.unknown();
            if (!(failure instanceof BusinessException business) || !"AI_SCHEMA_PENDING".equals(business.code()))
                throw failure;
        }
    }
}
