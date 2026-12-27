package com.roamly.voice.service.agent;

import com.google.gson.Gson;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

/** 仅供隔离测试，模拟已发布的策略，绝不接触真实凭据。 */
public final class PolicyFixture {
    private PolicyFixture() {}

    public static VoiceRuntimeSource.Snapshot snapshot(long revision) {
        var config = new AgentPolicy.Config(true, true, "dashscope", "cn-beijing", "DASHSCOPE_API_KEY",
                new AgentPolicy.Role(true, AgentPolicy.MODEL), new AgentPolicy.Role(true, AgentPolicy.MODEL),
                AgentPolicy.BASIC.config().inference(), new AgentPolicy.Prompts("本地向导", "按预算", "追问人数"),
                new AgentPolicy.Tools(AgentPort.DESCRIPTIONS.keySet(), 8),
                new AgentPolicy.Memory(true, true, 90),
                new AgentPolicy.Audio(true, true, "paraformer-realtime-v2", "cosyvoice-v2", "longwan_v2", 8000),
                new AgentPolicy.Quota(20, 1000));
        return snapshot(revision, new Gson().toJson(config));
    }

    public static VoiceRuntimeSource.Snapshot snapshot(long revision, String text) {
        try {
            var hash = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return new VoiceRuntimeSource.Snapshot(revision, revision, HexFormat.of().formatHex(hash), text, true);
        } catch (Exception failure) { throw new AssertionError(failure); }
    }

    public static final AgentPolicy ACTIVE = AgentPolicy.decode(snapshot(1));
}
