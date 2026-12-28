package com.roamly.voice.service.agent;

import java.util.Map;

/** 只返回固定问题的诊断结果及本地统计，不暴露业务内容或凭据。 */
public interface ModelProbe {
    record ProbeResult(boolean ok, String code, String model, String requestId, long elapsedMs, long totalTokens) {}

    /** live=false 只做部署与策略核验。 */
    ProbeResult probe(long revision, String role, boolean live);

    /** 仅上报本环境的免费资格声明和待写入的调用事件，不推算供应商余额。 */
    Map<String, Object> usage();

    /** 仅返回实例本地状态，续报时不向模型或配额服务发探测请求。 */
    default Map<String, Object> heartbeat() { return usage(); }
}
