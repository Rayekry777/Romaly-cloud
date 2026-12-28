package com.roamly.voice.service;

import com.roamly.voice.service.agent.AgentPolicy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.*;
import java.util.*;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.LongAdder;

/** 仅核验部署声明。实际额度由百炼的免费用完即停控制，统计不得参与放行决策。 */
@Component
public class TextQuota {
    private final String verifiedModel;
    private final Instant until;
    private final Queue<Map<String,Object>> pending = new ArrayBlockingQueue<>(4096);
    private final LongAdder lost = new LongAdder();

    public TextQuota(@Value("${ROAMLY_DEEPSEEK_FREE_ONLY:}") String verifiedModel,
                     @Value("${ROAMLY_DEEPSEEK_VERIFIED_UNTIL:}") String until) {
        this.verifiedModel = verifiedModel;
        Instant parsed;
        try { parsed = Instant.parse(until); }
        catch (DateTimeException invalid) { parsed = Instant.EPOCH; }
        this.until = parsed;
    }

    boolean verified() {
        return AgentPolicy.MODEL.equals(verifiedModel) && until.isAfter(Instant.now().plusSeconds(60));
    }

    boolean mayRenew(AgentPolicy.Quota config) {
        return verified() && config.textEnabled();
    }

    void record(String id, String role, long revision, long start, long duration, long tokens, String status) {
        if (!pending.offer(Map.of("id", id, "role", role, "revision", revision, "started", start,
                "duration", duration, "tokens", tokens, "status", status))) lost.increment();
    }

    // 同一时刻只有一个同步线程。超时重发同批事件，平台按调用 ID 去重。
    void acknowledge(int count) {
        for (int i = 0; i < count; i++) pending.poll();
    }

    Map<String,Object> usage() {
        var result = new HashMap<String,Object>();
        result.put("validUntil", until.toString());
        result.put("pending", pending.size());
        result.put("lost", lost.sum());
        result.put("events", pending.stream().limit(16).toList());
        return result;
    }
}
