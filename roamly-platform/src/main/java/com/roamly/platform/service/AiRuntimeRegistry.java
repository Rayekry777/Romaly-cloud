package com.roamly.platform.service;

import com.roamly.platform.exception.BusinessException;
import com.roamly.platform.repository.AiConfigRepository;
import com.roamly.platform.repository.AiConfigRepository.Revision;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.*;
import java.util.*;

import static com.roamly.platform.service.AiPolicy.*;

/** 环境隔离的回执、诊断和短期确认。任何能力都不能从过期心跳推断。 */
@Slf4j
@Service
public class AiRuntimeRegistry {
    private static final String PREFIX = "ai:" + ENV + ":";
    private static final Duration TTL = Duration.ofSeconds(20);
    private final StringRedisTemplate redis;
    private final AiConfigRepository store;
    private final List<String> instances;
    private final AiUsageRepository stats;

    public AiRuntimeRegistry(StringRedisTemplate redis, AiConfigRepository store,
            @Value("${ROAMLY_AI_EXPECTED_INSTANCES:default}") String targets,
            AiUsageRepository stats) {
        this.stats = stats;
        this.redis = redis;
        this.store = store;
        instances = Arrays.stream(targets.split(",", -1)).map(String::strip).distinct().sorted().toList();
        if (targets.length() > 2048 || instances.size() > 64
                || instances.stream().anyMatch(id -> !id.matches("[A-Za-z0-9_.-]{1,64}")))
            throw new IllegalArgumentException("Invalid AI deployment inventory");
    }

    String targets() { return String.join(",", instances); }

    private Map<String, Object> lookup(String key) {
        String value = redis.opsForValue().get(PREFIX + key);
        return value == null ? Map.of() : decode(value);
    }

    private void save(String key, Map<String, ?> value, Duration ttl) {
        redis.opsForValue().set(PREFIX + key, encode(value), ttl);
    }

    private boolean claim(String key, String value, Duration ttl) {
        return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(PREFIX + key, value, ttl));
    }

    /** 仅向已登记的实例分发。实际加载结果与凭据状态由实例执行后上报。 */
    Map<String, Object> heartbeat(Map<String, Object> request, long active) {
        String id = String.valueOf(request.get("instanceId"));
        if (!instances.contains(id)) throw BusinessException.forbidden("AI_UNKNOWN_INSTANCE", "实例未登记");
        var usage = new HashMap<String, Object>();
        usage.put("credentialConfigured", Boolean.TRUE.equals(request.get("credentialConfigured")));
        usage.put("quotaVerified", Boolean.TRUE.equals(request.get("quotaVerified")));
        usage.put("reason", code(request.get("reason")));
        for (String field : List.of("pending", "lost"))
            if (request.get(field) instanceof Number value) usage.put(field, value.longValue());
        if (request.get("validUntil") instanceof String until) usage.put("validUntil", until);
        save("heartbeat:" + id, usage, TTL);

        if (request.get("revision") instanceof Number version && version.longValue() > 0
                && String.valueOf(request.get("checksum")).matches("[a-f0-9]{64}")) {
            String revision = version.toString();
            Map<String, Object> report = Map.of("instanceId", id, "revision", revision,
                    "checksum", request.get("checksum"), "updatedAt", Instant.now().toString(),
                    "status", Boolean.TRUE.equals(request.get("applied")) ? "APPLIED" : "FAILED",
                    "code", code(request.get("code")));
            save("receipt:" + id + ":" + revision, report, TTL);
            save("latest:" + id, report, TTL);
        }
        if (request.get("result") instanceof Map<?, ?> result) {
            String nonce = String.valueOf(result.get("id"));
            if (nonce.matches("[a-f0-9-]{36}") && id.equals(redis.opsForValue().get(PREFIX + "assigned:" + nonce))) {
                String requestId = String.valueOf(result.get("requestId"));
                save("result:" + nonce, Map.of("ok", Boolean.TRUE.equals(result.get("ok")),
                        "requestId", requestId.matches("[a-f0-9-]{36}") ? requestId : "", "model", MODEL,
                        "code", code(result.get("code")), "elapsedMs", number(result.get("elapsedMs")),
                        "totalTokens", number(result.get("totalTokens"))), Duration.ofMinutes(5));
            }
        }
        var command = lookup("probe");
        if (Long.toString(active).equals(command.get("revision"))
                && claim("assigned:" + command.get("id"), id, Duration.ofSeconds(30))) return command;
        return Map.of();
    }

    private static long number(Object value) { return value instanceof Number n ? n.longValue() : 0L; }

    private static String code(Object value) {
        return value instanceof String s && s.matches("[A-Z0-9_]{1,48}") ? s : "UNKNOWN";
    }

    boolean credentials() {
        return instances.stream().allMatch(id -> Boolean.TRUE.equals(lookup("heartbeat:" + id).get("credentialConfigured")));
    }

    boolean verified() {
        return instances.stream().allMatch(id -> Boolean.TRUE.equals(lookup("heartbeat:" + id).get("quotaVerified")));
    }

    Map<String, Object> usage() {
        var result = new LinkedHashMap<String, Object>();
        var items = new ArrayList<Map<String, Object>>();
        boolean ready = true;
        for (String id : instances) {
            var item = new HashMap<>(lookup("heartbeat:" + id));
            ready &= Boolean.TRUE.equals(item.get("quotaVerified"));
            item.put("instanceId", id);
            item.put("envCode", ENV);
            item.put("model", MODEL);
            items.add(item);
        }
        result.put("instances", items);
        result.put("credentialConfigured", credentials());
        result.put("quotaVerified", ready);
        result.put("source", "LOCAL");
        result.put("complete", items.stream().allMatch(i -> i.containsKey("pending")
                && number(i.get("pending")) == 0 && number(i.get("lost")) == 0));
        try {
            stats.summary(result);
        } catch (RuntimeException unavailable) {
            result.put("complete", false);
            result.put("source", "UNAVAILABLE");
        }
        return result;
    }

    int ingest(Map<String,Object> heartbeat) {
        try {
            return stats.save(heartbeat.get("events"));
        } catch (RuntimeException unavailable) {
            return 0; // 统计故障不能阻断策略同步，下一次心跳重发。
        }
    }

    Map<String, Object> confirm(String key, String binding) {
        String nonce = UUID.randomUUID().toString();
        Map<String, Object> data = Map.of("confirmationId", nonce, "binding", binding,
                "expiresAt", Instant.now().plusSeconds(120).toString());
        if (!claim("confirm-request:" + key, encode(data), Duration.ofSeconds(120))) {
            data = lookup("confirm-request:" + key);
            if (!binding.equals(data.get("binding"))) throw conflict();
        }
        long ttl = Duration.between(Instant.now(), Instant.parse((String)data.get("expiresAt"))).toMillis();
        if (ttl > 0) claim("confirm:" + data.get("confirmationId"), binding, Duration.ofMillis(ttl));
        return data;
    }

    void verify(String nonce, String binding) {
        if (nonce == null || !nonce.matches("[a-f0-9-]{36}")
                || !binding.equals(redis.opsForValue().get(PREFIX + "confirm:" + nonce)))
            throw BusinessException.conflict("AI_CONFIRMATION_EXPIRED", "确认已过期或内容发生变化，请重新确认");
    }

    static BusinessException conflict() {
        return BusinessException.conflict("AI_KEY_REUSED", "相同请求号不能用于不同内容");
    }

    void notifyPublished(Revision revision) {
        try {
            redis.convertAndSend(PREFIX + "published", revision.id() + ":" + revision.checksum());
        } catch (RuntimeException ignored) {
            // 指针已提交，短周期核对能从通知丢失恢复。
        }
    }

    Map<String, Object> status(Revision revision, long active) {
        var expected = revision.targets().split(",");
        var rows = new ArrayList<Map<String, Object>>();
        int applied = 0;
        boolean failed = false;
        for (String id : expected) {
            var report = lookup("receipt:" + id + ":" + revision.id());
            if (report.isEmpty() && active == revision.id()) report = lookup("latest:" + id);
            var row = new HashMap<>(report);
            row.put("instanceId", id);
            if (!Long.toString(revision.id()).equals(report.get("revision"))) {
                row.put("status", "PENDING");
            } else if (!revision.checksum().equals(report.get("checksum"))) {
                row.put("status", "FAILED");
                row.put("code", "CHECKSUM_MISMATCH");
            }
            if ("APPLIED".equals(row.get("status"))) applied++;
            if ("FAILED".equals(row.get("status"))) failed = true;
            rows.add(row);
        }
        boolean late = revision.createdAt().plusSeconds(30).isBefore(Instant.now());
        String status = active != revision.id() ? "SUPERSEDED" : applied == expected.length ? "ACTIVE"
                : applied > 0 ? "PARTIAL" : failed || late ? "FAILED" : "PENDING";
        if (!status.equals("PENDING") && (!status.equals("PARTIAL") || late)) {
            String key = "audit:" + revision.id() + ":" + status;
            if (claim(key, "1", Duration.ofDays(90))) {
                try {
                    store.audit(null, revision.id(), status, status.equals("ACTIVE"), applied + "/" + expected.length);
                    if (status.equals("FAILED") || status.equals("PARTIAL"))
                        log.warn("[AI 配置] 实例回执未齐，环境={}，版本={}，已应用={}，预期={}",
                                ENV, revision.id(), applied, expected.length);
                } catch (RuntimeException e) {
                    redis.delete(PREFIX + key);
                    throw e;
                }
            }
        }
        return Map.of("id", Long.toString(revision.id()), "status", status, "expected", expected.length,
                "applied", applied, "instances", rows);
    }

    Map<String, Object> probe(long actor, String digest, long revision, boolean live, String role) {
        String key = "probe-request:" + digest;
        String binding = actor + ":" + live;
        if (!claim(key, binding, Duration.ofMinutes(10))) {
            if (!binding.equals(redis.opsForValue().get(PREFIX + key))) throw conflict();
            var cached = lookup(key + ":response");
            if (cached.isEmpty()) throw BusinessException.conflict("AI_PROBE_BUSY", "探测仍在处理中");
            return cached;
        }
        var usage = usage();
        boolean configured = Boolean.TRUE.equals(usage.get("credentialConfigured"));
        String id = UUID.randomUUID().toString();
        Map<String, Object> answer = Map.of("ok", false, "code", "INSTANCE_TIMEOUT");
        if (live && (!configured || !Boolean.TRUE.equals(usage.get("quotaVerified")))) {
            answer = Map.of("ok", false, "code", "FREE_QUOTA_UNAVAILABLE");
        } else if (live && !claim("live-rate", id, Duration.ofMinutes(1))) {
            answer = Map.of("ok", false, "code", "RATE_LIMITED");
        } else {
            var command = Map.of("id", id, "revision", Long.toString(revision), "live", live, "role", role);
            if (!claim("probe", encode(command), Duration.ofSeconds(5))) {
                answer = Map.of("ok", false, "code", "BUSY");
            } else {
                long deadline = System.nanoTime() + Duration.ofSeconds(live ? 15 : 7).toNanos();
                while (System.nanoTime() < deadline) {
                    var result = lookup("result:" + id);
                    if (!result.isEmpty()) { answer = result; break; }
                    try { Thread.sleep(125); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
                }
            }
        }
        boolean ok = Boolean.TRUE.equals(answer.get("ok"));
        var response = new HashMap<>(answer);
        response.put("status", ok ? "SUCCESS" : "FAILED");
        response.put("credentialConfigured", configured);
        response.put("elapsedMs", number(answer.get("elapsedMs")));
        response.put("message", ok ? live ? "真实试调通过" : "实例与部署配置检查通过，未调用模型" : "诊断未通过，请检查实例和额度");
        store.audit(actor, revision, live ? "LIVE_PROBE" : "LOCAL_PROBE", ok, code(answer.get("code")));
        save(key + ":response", response, Duration.ofMinutes(10));
        return decode(encode(response));
    }
}
