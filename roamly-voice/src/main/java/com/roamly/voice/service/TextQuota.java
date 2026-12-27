package com.roamly.voice.service;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.roamly.voice.service.agent.AgentPolicy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.LongAdder;

/** 两个后端、两个决策角色按实际模型共享控制服务的原子预算。 */
@Component
public class TextQuota {
    private static final String ENV = "cloud";
    private static final Gson JSON = new Gson();
    private static final HttpClient CLIENT = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final String server, token, verifiedModel;
    private final Instant until;
    private final LongAdder requests = new LongAdder(), tokens = new LongAdder();
    private volatile Long remainingTokens, remainingCalls;
    private volatile String reason = "UNVERIFIED";

    public TextQuota(@Value("${ROAMLY_CONTROL_URL:}") String server,
                     @Value("${ROAMLY_QUOTA_TOKEN:}") String token,
                     @Value("${ROAMLY_DEEPSEEK_FREE_ONLY:}") String verifiedModel,
                     @Value("${ROAMLY_DEEPSEEK_VERIFIED_UNTIL:}") String until) {
        this.server = server.replaceFirst("/+$", "");
        this.token = token;
        this.verifiedModel = verifiedModel;
        Instant parsed;
        try { parsed = Instant.parse(until); }
        catch (DateTimeException unavailable) { parsed = Instant.EPOCH; }
        this.until = parsed;
    }

    /** 不继承旧模型的开关和有效期，缺项、无效 URL 或临期时均拒绝。 */
    boolean verified() {
        try {
            URI url = URI.create(server);
            return AgentPolicy.MODEL.equals(verifiedModel) && !token.isBlank() && url.getHost() != null
                    && url.getUserInfo() == null && url.getRawQuery() == null && url.getFragment() == null
                    && (url.getPath().isEmpty() || url.getPath().equals("/"))
                    && ("https".equals(url.getScheme()) || "http".equals(url.getScheme())
                        && url.getHost().matches("[a-zA-Z0-9-]+|(127|10)([.][0-9]{1,3}){3}|(192[.]168|172[.](1[6-9]|2[0-9]|3[01]))([.][0-9]{1,3}){2}"))
                    && until.isAfter(Instant.now().plusSeconds(60));
        } catch (RuntimeException failure) { return false; }
    }

    /** UTF-8 字节数按最坏分词估算，并预留模板、消息包装和最大输出。 */
    static long estimate(String body, int messages, int maxTokens) {
        return body.getBytes(StandardCharsets.UTF_8).length + 2048L + messages * 128L + maxTokens;
    }

    JsonObject post(String operation, Map<String, Object> payload, long millis) throws Exception {
        if (millis < 100) throw new IllegalStateException("quota deadline");
        var request = HttpRequest.newBuilder(URI.create(server + "/internal/quota/" + operation))
                .timeout(Duration.ofMillis(Math.min(1500, millis)))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.toJson(payload))).build();
        var response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() != 200 || response.body().length() > 8192)
            throw new IllegalStateException("quota service refused");
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }

    void reserve(String requestId, AgentPolicy.Quota limits, String role, long units, long deadline) {
        if (!verified() || !limits.textEnabled() || units <= 0 || !Set.of("PLUS", "FLASH").contains(role))
            throw new IllegalStateException("text budget disabled");
        try {
            var result = post("reservations", Map.of("env", ENV, "requestId", requestId, "model", AgentPolicy.MODEL,
                    "role", role, "units", units, "dailyLimit", limits.dailyLimit(),
                    "reserveTokens", limits.reserveTokens()), (deadline - System.nanoTime()) / 1_000_000);
            if (!result.has("allowed") || !result.get("allowed").isJsonPrimitive()
                    || !result.getAsJsonPrimitive("allowed").isBoolean() || !result.get("allowed").getAsBoolean())
                throw new IllegalStateException("quota denied");
            // 返回的是预扣后的余额，0 表示本次已获准且共享池次数恰好耗尽。
            long calls = number(result, "remainingCalls");
            long tokensLeft = number(result, "remainingUnits");
            if (calls < -1 || tokensLeft < limits.reserveTokens()) throw new IllegalStateException("invalid quota");
            remainingTokens = tokensLeft;
            remainingCalls = calls;
            requests.increment();
            reason = "OK";
        } catch (Exception failure) {
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            reason = "QUOTA_UNAVAILABLE";
            remainingTokens = null;
            remainingCalls = null;
            throw new IllegalStateException("quota unavailable");
        }
    }

    private static long number(JsonObject o, String key) {
        if (!o.has(key) || !o.get(key).isJsonPrimitive() || !o.getAsJsonPrimitive(key).isNumber())
            throw new IllegalArgumentException("invalid quota metric");
        return o.get(key).getAsBigDecimal().longValueExact();
    }

    /** 无用量或结算结果不明时保留全额预留，不进行第二次外呼。 */
    void settle(String requestId, long actual) {
        if (actual <= 0) return;
        tokens.add(actual);
        try {
            post("settle", Map.of("env", ENV, "requestId", requestId, "actual", actual), 1200);
        } catch (Exception failure) {
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            reason = "SETTLEMENT_UNKNOWN";
        }
    }

    /** 仅在已启用且具备交易许可时复核控制端状态，失败不续签 Redis 交易门禁。 */
    boolean mayRenew(AgentPolicy.Quota limits) {
        if (!verified() || !limits.textEnabled()) return false;
        try {
            URI url = URI.create(server + "/internal/quota/usage?env=" + ENV + "&model=" + AgentPolicy.MODEL);
            var request = HttpRequest.newBuilder(url).timeout(Duration.ofMillis(1200))
                    .header("Authorization", "Bearer " + token).GET().build();
            var response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200 || response.body().length() > 8192) return false;
            return permitsRenewal(limits, JsonParser.parseString(response.body()).getAsJsonObject());
        } catch (Exception failure) {
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            return false;
        }
    }

    /** 控制端返回共享池用量，签发和心跳还必须满足本环境发布的收紧值。 */
    static boolean permitsRenewal(AgentPolicy.Quota limits, JsonObject value) {
        try {
            long used = number(value, "usedCalls");
            long calls = number(value, "remainingCalls");
            return limits.textEnabled() && used >= 0 && (calls == -1 || calls > 0)
                    && value.getAsJsonPrimitive("verified").isBoolean() && value.get("verified").getAsBoolean()
                    && Instant.parse(value.get("validUntil").getAsString()).isAfter(Instant.now().plusSeconds(60))
                    && (limits.dailyLimit() == -1 || used < limits.dailyLimit())
                    && number(value, "remainingUnits") > limits.reserveTokens();
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    Map<String, Object> usage() {
        var view = new LinkedHashMap<String, Object>();
        view.put("quotaVerified", verified());
        view.put("requests", requests.sum());
        view.put("tokens", tokens.sum());
        view.put("remainingTokens", remainingTokens);
        view.put("remainingCalls", remainingCalls);
        view.put("reason", reason);
        view.put("items", List.of());
        return view;
    }
}
