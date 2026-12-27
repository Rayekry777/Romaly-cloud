package com.roamly.voice.service;

import com.roamly.voice.service.AssistantLease;
import com.roamly.voice.service.agent.AgentPolicy;
import com.roamly.voice.service.agent.VoiceRuntimeSource;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

/** 单线程拉取配置，业务线程只读不可变快照。过期配置不能继续签发许可。 */
@Component
public class VoiceRuntime {
    private final ObjectProvider<VoiceRuntimeSource> sources;
    private final ObjectProvider<IntentModel> models;
    private final AssistantLease lease;
    final MeterRegistry metrics;
    private final ScheduledExecutorService refresh = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("voice-policy-refresh").daemon().factory());
    private final AtomicReference<AgentPolicy> active = new AtomicReference<>(AgentPolicy.BASIC);
    private final ThreadLocal<AgentPolicy> pinned = new ThreadLocal<>();
    private volatile long freshUntil;
    private final java.util.concurrent.atomic.AtomicInteger status = new java.util.concurrent.atomic.AtomicInteger(-1);

    /** 仅真实模型成功更新为 1，基础查询和配置发布均不能伪造一次成功。 */
    void modelResult(boolean ok) { status.set(ok ? 1 : 0); }
    private long newest;
    private long epoch;
    private String digest = "";

    public VoiceRuntime(ObjectProvider<VoiceRuntimeSource> sources, ObjectProvider<IntentModel> models,
                        AssistantLease lease, ObjectProvider<MeterRegistry> registries) {
        this.sources = sources;
        this.models = models;
        this.lease = lease;
        metrics = registries.getIfAvailable(SimpleMeterRegistry::new);
        metrics.gauge("roamly.voice.policy.revision", this, bean -> bean.current().revision());
        metrics.gauge("roamly.voice.model.status", this, bean -> bean.status.get() == 1
                && !bean.current().config().enabled() ? 0 : bean.status.get());
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        refresh.scheduleWithFixedDelay(this::poll, 0, 2, TimeUnit.SECONDS);
    }

    @PreDestroy
    public void stop() { refresh.shutdownNow(); }

    /** 没有可信新鲜度时只保留基础查询，不能用旧的可交易策略兜底。 */
    public AgentPolicy current() {
        return System.nanoTime() < freshUntil ? active.get() : AgentPolicy.BASIC;
    }

    /** 固定本轮使用的配置，异步任务在各自的线程重新绑定。 */
    public Scope bind(AgentPolicy policy) {
        var previous = pinned.get();
        pinned.set(policy);
        return () -> { if (previous == null) pinned.remove(); else pinned.set(previous); };
    }

    public interface Scope extends AutoCloseable { @Override void close(); }

    public AgentPolicy policy() {
        var expected = pinned.get();
        var latest = current();
        if (expected == null || latest == expected) return latest;
        return expected.revision() < latest.revision() && latest.stamp().equals(expected.stamp())
                ? expected : AgentPolicy.BASIC;
    }

    /** 同一模型两个角色一并降级，撤销未提交的交易权限。 */
    public void suspend() { lease.offline(); }

    synchronized void poll() {
        VoiceRuntimeSource source = null;
        VoiceRuntimeSource.Snapshot snap = null;
        try {
            source = sources.getIfAvailable();
            if (source == null) return;
            snap = source.current();
            if (snap == null || !snap.healthy() || snap.revision() == 0)
                throw new IllegalStateException("unavailable");
            // 乱序通知不续期，也不能将已生效的版本回退。
            if (snap.revision() < newest) return;
            if (snap.policyEpoch() < epoch || snap.revision() == newest
                    && (!digest.equals(snap.checksum()) || snap.policyEpoch() != epoch))
                throw new IllegalArgumentException("stale");
            AgentPolicy next = active.get();
            if (next.revision() != snap.revision()) next = AgentPolicy.decode(snap);
            if (next != active.get()) {
                if (!next.stamp().equals(active.get().stamp())) {
                    if (active.get() != AgentPolicy.BASIC && next.epoch() == epoch)
                        throw new IllegalArgumentException("changed permissions require a new epoch");
                    lease.offline();
                    status.set(-1);
                }
                active.set(next);
                newest = next.revision();
                epoch = next.epoch();
                digest = next.checksum();
                metrics.counter("roamly.voice.policy.reload", "result", "applied").increment();
            }
            freshUntil = System.nanoTime() + TimeUnit.SECONDS.toNanos(7);
            boolean permit = next.permits("previewPurchase") || next.permits("previewCancel");
            lease.renew(next.stamp(), permit && models.getObject().mayRenew());
        } catch (RuntimeException invalid) {
            if (active.getAndSet(AgentPolicy.BASIC) != AgentPolicy.BASIC) {
                metrics.counter("roamly.voice.policy.reload", "result", "unavailable").increment();
                lease.offline();
            }
            if (status.get() == 1) status.set(0);
            freshUntil = 0;
        }
        if (source != null && snap != null) {
            try {
                boolean applied = snap.revision() > 0 && current().revision() == snap.revision();
                source.acknowledge(snap.revision(), snap.checksum(), applied, applied ? "APPLIED" : "BASIC");
            } catch (RuntimeException ignored) {
                metrics.counter("roamly.voice.policy.ack.errors").increment();
            }
        }
    }
}
