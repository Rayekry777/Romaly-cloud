package com.roamly.voice.service.agent;

/** 读取本环境已校验的完整发布快照。只有 healthy 为真时才可启用受限能力。 */
public interface VoiceRuntimeSource {
    /** 返回单调版本快照，不在业务线程执行远程请求。 */
    Snapshot current();

    /** 上报实际安装结果，code 仅允许非敏感错误枚举。 */
    void acknowledge(long revision, String checksum, boolean applied, String code);

    /** checksum 是 configJson 原始 UTF-8 的 SHA-256，policyEpoch 在回滚时也单调递增。 */
    record Snapshot(long revision, long policyEpoch, String checksum, String configJson, boolean healthy) {}
}
