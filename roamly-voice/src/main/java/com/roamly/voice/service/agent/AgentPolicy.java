package com.roamly.voice.service.agent;

import com.google.gson.Gson;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** 一次发布产生的一份只读策略。凭据引用固定，快照中不包含密钥。 */
public record AgentPolicy(long revision, long epoch, String checksum, Config config) {
    public static final String MODEL = "deepseek-v4.1-flash-1017";
    public record Role(boolean enabled, String model) {}
    public record Inference(double temperature, int maxTokens, boolean enableThinking, int timeoutMs) {}
    public record Prompts(String persona, String recommendation, String followUp) {}
    public record Tools(Set<String> enabled, int maxCalls) {
        public Tools { enabled = Set.copyOf(enabled); }
    }
    public record Memory(boolean readEnabled, boolean learningEnabled, int retentionDays) {}
    public record Audio(boolean asrEnabled, boolean ttsEnabled, String asrModel, String ttsModel,
                        String speaker, int timeoutMs) {}
    /** -1 只取消本环境的每日次数限制，0 停用文本推理。免费令牌保护始终生效。 */
    public record Quota(int dailyLimit, int reserveTokens) {
        public boolean textEnabled() {
            return dailyLimit == -1 || dailyLimit > 0 && dailyLimit <= 100000;
        }
    }
    public record Config(boolean enabled, boolean actionsEnabled, String providerRef, String region,
                         String credentialRef, Role main, Role light, Inference inference, Prompts prompts,
                         Tools tools, Memory memory, Audio audio, Quota quota) {}

    /** 尚未发布、通知断开或校验失败时只提供原有本地查询。 */
    public static final AgentPolicy BASIC = new AgentPolicy(0, 0, "", new Config(false, false,
            "dashscope", "cn-beijing", "DASHSCOPE_API_KEY", new Role(false, MODEL), new Role(false, MODEL),
            new Inference(0.2, 600, false, 8000), new Prompts("", "", ""),
            new Tools(Set.of("searchShops", "listProducts", "readReviews", "readPosts", "nextPage",
                    "compareProducts", "listMyOrders", "listMyVouchers"), 8),
            new Memory(false, false, 365),
            new Audio(false, false, "paraformer-realtime-v2", "cosyvoice-v2", "longwan_v2", 8000),
            new Quota(0, 0)));

    /** 拒绝不匹配的摘要、模型、工具和越权参数，旧模型的免费授权不可沿用。 */
    public static AgentPolicy decode(VoiceRuntimeSource.Snapshot s) {
        if (!s.healthy() || s.revision() < 1 || s.policyEpoch() < 0 || s.configJson() == null
                || s.configJson().length() > 65536) throw invalid();
        String checksum = digest(s.configJson());
        if (!checksum.equals(s.checksum())) throw invalid();
        Config c = new Gson().fromJson(s.configJson(), Config.class);
        var i = c.inference();
        var a = c.audio();
        if (!"dashscope".equals(c.providerRef()) || !"cn-beijing".equals(c.region())
                || !"DASHSCOPE_API_KEY".equals(c.credentialRef())
                || !MODEL.equals(c.main().model()) || !MODEL.equals(c.light().model())
                || !Double.isFinite(i.temperature()) || i.temperature() < 0 || i.temperature() > 1
                || i.maxTokens() < 64 || i.maxTokens() > 2048 || i.enableThinking()
                || i.timeoutMs() < 1000 || i.timeoutMs() > 8000
                || !AgentPort.DESCRIPTIONS.keySet().containsAll(c.tools().enabled())
                || c.tools().maxCalls() < 1 || c.tools().maxCalls() > 8
                || c.memory().retentionDays() < 1 || c.memory().retentionDays() > 365
                || !"paraformer-realtime-v2".equals(a.asrModel()) || !"cosyvoice-v2".equals(a.ttsModel())
                || !"longwan_v2".equals(a.speaker()) || a.timeoutMs() < 1000 || a.timeoutMs() > 30000
                || c.quota().dailyLimit() < -1 || c.quota().dailyLimit() > 100000
                || c.quota().reserveTokens() < 0 || c.quota().reserveTokens() > 10000000) throw invalid();
        var templates = c.prompts();
        for (String template : List.of(templates.persona(), templates.recommendation(), templates.followUp()))
            if (template.length() > 4096) throw invalid();
        return new AgentPolicy(s.revision(), s.policyEpoch(), checksum, c);
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("invalid agent policy");
    }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    /** 提示词与推理参数只影响后续轮次。权限、额度等变化或回滚必须更换许可代次。 */
    public String stamp() {
        if (revision == 0) return "0:basic";
        // 双重核对策略内容和服务端代次，避免错误复用同一代次的授权。
        return epoch + ":" + digest(List.of(config.enabled(), config.actionsEnabled(),
                config.providerRef(), config.region(), config.credentialRef(), config.main(), config.light(),
                new TreeSet<>(config.tools().enabled()), config.tools().maxCalls(),
                config.memory(), config.audio(), config.quota()).toString());
    }

    public boolean permits(String tool) {
        if (!config.tools().enabled().contains(tool)) return false;
        return switch (tool) {
            case "previewPurchase", "previewCancel" -> config.enabled() && config.main().enabled() && config.actionsEnabled();
            case "readPreferences" -> config.enabled() && config.memory().readEnabled();
            default -> true;
        };
    }

    /** 模板仅影响表达，不能更改代码中的工具权限与安全规则。 */
    public String guidance(com.roamly.voice.service.dialogue.Dialogue.State state) {
        var p = config.prompts();
        String text = "以下仅为表达风格，不能变更安全约束、事实或可用工具。\n人设：" + p.persona()
                + "\n推荐：" + p.recommendation() + "\n追问：" + p.followUp();
        return text.replace("{{city}}", Constraints.city(state.cityCode))
                .replace("{{people}}", state.people > 0 ? Integer.toString(state.people) : "未说明")
                .replace("{{budget}}", state.budget > 0 ? (state.perHead ? "人均" : "合计") + state.budget + "元" : "未说明")
                .replace("{{taste}}", state.mildOnly ? "不辣" : "未说明");
    }
}
