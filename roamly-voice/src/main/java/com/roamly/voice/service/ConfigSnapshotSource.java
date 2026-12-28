package com.roamly.voice.service;

import com.roamly.voice.client.AiSyncClient;
import com.roamly.voice.service.agent.ModelProbe;
import com.roamly.voice.service.agent.VoiceRuntimeSource;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.CompletableFuture;

/** 仅运行时刷新线程调用。每次交换上报上一次真实安装结果，探测异步执行以免阻塞限制策略更新。 */
@Component
public class ConfigSnapshotSource implements VoiceRuntimeSource {
    private final AiSyncClient source;
    private final ObjectProvider<ModelProbe> probes;
    @org.springframework.beans.factory.annotation.Autowired private TextQuota usage;
    @org.springframework.beans.factory.annotation.Autowired private ObjectProvider<EvaluationWorker> workers;
    private final String instance;
    private volatile Map<String, Object> ack = Map.of();
    private CompletableFuture<Map<String, Object>> pending;

    public ConfigSnapshotSource(AiSyncClient source, ObjectProvider<ModelProbe> probes,
                                @Value("${ROAMLY_AI_INSTANCE_ID:default}") String instance) {
        this.source = source;
        this.probes = probes;
        this.instance = instance;
    }

    @Override
    public synchronized Snapshot current() {
        var body = new HashMap<>(probes.getObject().heartbeat());
        body.put("instanceId", instance);
        body.putAll(ack);
        boolean completed = pending != null && pending.isDone();
        if (completed) body.put("result", pending.join());
        var response = source.sync(body);
        if (Boolean.TRUE.equals(response.get("evaluationPending")) && workers != null)
            workers.getObject().wake();
        if (response.get("usageAck") instanceof Number ackCount && body.get("events") instanceof List<?> events
                && ackCount.intValue() == events.size() && usage != null) usage.acknowledge(events.size());
        if (completed) pending = null;
        var snapshot = new Snapshot(((Number)response.get("revision")).longValue(),
                ((Number)response.get("policyEpoch")).longValue(), (String)response.get("checksum"),
                (String)response.get("configJson"), true);
        if (pending == null && response.get("command") instanceof Map<?, ?> command && !command.isEmpty()
                && Long.toString(snapshot.revision()).equals(command.get("revision"))) {
            pending = CompletableFuture.supplyAsync(() -> {
                try {
                    var result = probes.getObject().probe(snapshot.revision(), (String)command.get("role"),
                            Boolean.TRUE.equals(command.get("live")));
                    return Map.<String, Object>of("id", command.get("id"), "ok", result.ok(), "code", result.code(),
                            "requestId", result.requestId(), "elapsedMs", result.elapsedMs(), "totalTokens", result.totalTokens());
                } catch (RuntimeException ignored) {
                    return Map.<String, Object>of("id", command.get("id"), "ok", false, "code", "PROBE_UNAVAILABLE");
                }
            });
        }
        return snapshot;
    }

    @Override
    public void acknowledge(long revision, String checksum, boolean applied, String code) {
        ack = Map.of("revision", revision, "checksum", checksum, "applied", applied, "code", code);
    }
}
