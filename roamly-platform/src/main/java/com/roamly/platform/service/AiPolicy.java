package com.roamly.platform.service;

import com.roamly.platform.exception.BusinessException;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.regex.Pattern;

/** 配置协议 V1。结构、引用和能力均由服务端声明，禁止透传供应商参数。 */
final class AiPolicy {
    static final String ENV = "cloud";
    static final String MODEL = "deepseek-v4.1-flash-1214";
    static final List<String> TOOLS = List.of("getWeather", "readPreferences", "searchShops", "listProducts",
            "readReviews", "readPosts", "compareProducts", "planRoute", "nextPage", "listMyVouchers",
            "listMyOrders", "previewPurchase", "previewCancel");
    static final Map<String, Object> BASIC = Map.ofEntries(
            Map.entry("enabled", false), Map.entry("actionsEnabled", false), Map.entry("providerRef", "dashscope"),
            Map.entry("region", "cn-beijing"), Map.entry("credentialRef", "DASHSCOPE_API_KEY"),
            Map.entry("main", Map.of("enabled", false, "model", MODEL)),
            Map.entry("light", Map.of("enabled", false, "model", MODEL)),
            Map.entry("inference", Map.of("temperature", 0.2, "maxTokens", 600, "enableThinking", false, "timeoutMs", 6000)),
            Map.entry("prompts", Map.of("persona", "你是本地生活助手。", "recommendation", "结合预算和口味推荐有依据的套餐。",
                    "followUp", "必要时追问人数和预算。")),
            Map.entry("tools", Map.of("enabled", TOOLS, "maxCalls", 4)),
            Map.entry("memory", Map.of("readEnabled", false, "learningEnabled", false, "retentionDays", 90)),
            Map.entry("audio", Map.of("asrEnabled", false, "ttsEnabled", false, "asrModel", "paraformer-realtime-v2",
                    "ttsModel", "cosyvoice-v2", "speaker", "longwan_v2", "timeoutMs", 8000)),
            Map.entry("quota", Map.of("dailyLimit", 0, "reserveTokens", 0)));
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern SECRET = Pattern.compile(
            "(?i)sk-[a-z0-9_-]{5,}|bearer\\s|(?:password|token|secret|api[_ -]?key|密钥|口令)\\s*[:=：]|-----BEGIN|[\\w+/=-]{32,}");
    private static final Pattern VARIABLES = Pattern.compile("\\{\\{(city|people|budget|taste)}}");
    private static final Map<String, List<Integer>> LIMITS = Map.of(
            "inference.temperature", List.of(0, 1), "inference.maxTokens", List.of(64, 2048),
            "inference.timeoutMs", List.of(1000, 8000), "tools.maxCalls", List.of(1, 8),
            "memory.retentionDays", List.of(1, 365), "audio.timeoutMs", List.of(1000, 30000),
            "quota.dailyLimit", List.of(-1, 100000), "quota.reserveTokens", List.of(0, 10000000));

    private AiPolicy() {}

    /** 只有显式 -1 表示不设日次数上限。零、缺失与非法值均不可放行。 */
    static boolean callsAvailable(Object value) {
        if (!(value instanceof Integer || value instanceof Long)) return false;
        long calls = ((Number) value).longValue();
        return calls == -1 || calls > 0;
    }

    static Map<String, String> validate(Map<String, Object> config) {
        return validate(config, false);
    }

    // 只读回放允许已退役的成对模型，旧版本仍不可激活、发布、回滚或试调。
    static Map<String, String> validate(Map<String, Object> config, boolean history) {
        var errors = new TreeMap<String, String>();
        compare("", BASIC, config, errors);
        if (history && config != null && config.get("main") instanceof Map<?,?> main
                && config.get("light") instanceof Map<?,?> light
                && "deepseek-v4.1-flash-1017".equals(main.get("model"))
                && main.get("model").equals(light.get("model"))) {
            errors.remove("main.model");
            errors.remove("light.model");
        }
        if (errors.isEmpty() && Boolean.TRUE.equals(config.get("actionsEnabled"))) {
            if (!enabled(config, "main", "enabled") || !Boolean.TRUE.equals(config.get("enabled")))
                errors.put("actionsEnabled", "执行业务操作需要启用助手与主角色");
            List<?> tools = (List<?>) value(config, "tools", "enabled");
            if (!tools.contains("previewPurchase") && !tools.contains("previewCancel"))
                errors.put("tools.enabled", "至少启用一种预览工具");
        }
        return errors;
    }

    static boolean enabled(Map<String, Object> config, String group, String field) {
        return Boolean.TRUE.equals(value(config, group, field));
    }

    static Object value(Map<String, Object> config, String group, String field) {
        return ((Map<?, ?>) config.get(group)).get(field);
    }

    private static void compare(String path, Object reference, Object raw, Map<String, String> errors) {
        boolean valid;
        if (reference instanceof Map<?, ?> schema && raw instanceof Map<?, ?> input) {
            if (!schema.keySet().containsAll(input.keySet())) errors.put(path.isEmpty() ? "config" : path, "含未授权参数");
            schema.forEach((key, value) -> compare(path.isEmpty() ? key.toString() : path + "." + key, value, input.get(key), errors));
            return;
        } else if (reference instanceof Boolean) {
            valid = raw instanceof Boolean && (!path.equals("inference.enableThinking") || Boolean.FALSE.equals(raw));
        } else if (reference instanceof Number && raw instanceof Number number) {
            var limit = LIMITS.get(path);
            valid = number.doubleValue() >= limit.get(0) && number.doubleValue() <= limit.get(1)
                    && (path.equals("inference.temperature") || raw instanceof Integer || raw instanceof Long);
        } else if (reference instanceof List<?> && raw instanceof List<?> tools) {
            valid = tools.size() <= TOOLS.size() && tools.stream().allMatch(t -> t instanceof String && TOOLS.contains(t))
                    && new HashSet<>(tools).size() == tools.size();
        } else if (path.startsWith("prompts.") && raw instanceof String prompt) {
            valid = safe(prompt, 600) && !VARIABLES.matcher(prompt).replaceAll("").matches("(?s).*[{}].*");
        } else {
            valid = reference.equals(raw);
        }
        if (!valid) errors.put(path, "字段缺失，或取值超出服务端允许范围");
    }

    static boolean safe(String text, int maxLength) {
        return text != null && !text.isBlank() && text.length() <= maxLength && !SECRET.matcher(text).find()
                && text.chars().noneMatch(c -> c < 32 && c != '\n' && c != '\r' && c != '\t');
    }

    static List<String> diff(Map<String, Object> before, Map<String, Object> after) {
        var result = new ArrayList<String>();
        before.forEach((key, value) -> {
            if (value instanceof Map<?, ?> group && after.get(key) instanceof Map<?, ?> next)
                group.forEach((name, old) -> {
                    if (!Objects.equals(old, next.get(name))) result.add(key + "." + name);
                });
            else if (!Objects.equals(value, after.get(key))) result.add(key);
        });
        Collections.sort(result);
        return result;
    }

    private static Object sorted(Object input) {
        if (!(input instanceof Map<?, ?> map)) return input;
        var result = new TreeMap<String, Object>();
        map.forEach((key, value) -> result.put(key.toString(), sorted(value)));
        return result;
    }

    static String encode(Object data) {
        try {
            return JSON.writeValueAsString(sorted(data));
        } catch (Exception ignored) {
            throw BusinessException.badRequest("AI_CONFIG_INVALID", "配置格式无效");
        }
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> decode(String text) {
        try {
            return JSON.readValue(text, Map.class);
        } catch (Exception ignored) {
            throw new BusinessException(503, "AI_CONFIG_UNREADABLE", "配置暂时不可用");
        }
    }

    static String hash(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
