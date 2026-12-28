package com.roamly.voice.service;

import com.google.gson.*;
import com.roamly.voice.service.agent.AgentPort;
import com.roamly.voice.service.agent.AgentPolicy;
import com.roamly.voice.service.agent.ModelProbe;
import org.springframework.beans.factory.annotation.Autowired;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;

/** 百炼 DeepSeek 兼容协议与高德适配器。所有真实调用先核验按能力隔离的免费额度。 */
@Component
@lombok.extern.slf4j.Slf4j
public class IntentModel implements AgentPort, ModelProbe {
    public enum Feature {
        PLUS,
        FLASH,
        WEATHER,
        ROUTE,
        ASR,
        TTS
    }

    private static final Gson JSON = new Gson();
    private static final HttpClient CLIENT =
            HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(3))
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .build();
    private final Map<Feature, Long> blocked = new ConcurrentHashMap<>();
    private final StringRedisTemplate redis;
    private DevWeather devWeather;

    @Value("${voice.api-key:}")
    private String key;

    @Value("${voice.enabled:false}")
    private boolean enabled;

    @Autowired private VoiceRuntime runtime;
    @Autowired private TextQuota quota;
    @Value("${DASHSCOPE_API_KEY:}") private String modelKey;
    private volatile String lastFailure = "NOT_PROBED";

    @Value("${voice.agent.endpoint:}")
    private String endpoint;

    @Value("${voice.agent.map-key:}")
    private String mapKey;

    @Value("${voice.agent.free-only:}")
    private String verified;

    @Value("${voice.agent.valid-until:}")
    private String validUntil;

    @Value("${voice.agent.daily-limit:0}")
    private int limit;

    @Value("${voice.namespace:roamly}")
    private String namespace;

    public IntentModel(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** 首页只能使用仍然有效、已获准的天气缓存。 */
    String cachedWeather(String city) {
        var selected = policy();
        if (devWeather == null || !enabled || !selected.config().enabled()
                || !selected.permits("getWeather")) return "";
        return devWeather.cachedDescription(city);
    }

    /** 仅显式启用的非商业开发进程可以使用固定的三城天气源。 */
    @Autowired
    void configureDevWeather(org.springframework.core.env.Environment environment) {
        var profiles = Arrays.asList(environment.getActiveProfiles());
        if ("true".equals(environment.getProperty("VOICE_DEV_OPEN_METEO_ENABLED"))
                && profiles.contains("dev") && Set.of("dev", "discovery").containsAll(profiles)) {
            devWeather = new DevWeather(Clock.systemUTC(), this::exchange);
        }
    }

    /** 密钥本身不代表获准外呼。文本模型校验免费资格，其他能力继续执行独立限额。 */
    public boolean available(Feature f) {
        if (blocked.getOrDefault(f, 0L) > System.currentTimeMillis()) return false;
        var snapshot = policy();
        var config = snapshot.config();
        if (!enabled || !config.enabled()) return false;
        if (text(f)) return credential() && validEndpoint() && quota != null && quota.verified()
                && config.quota().textEnabled() && (f == Feature.FLASH ? config.light() : config.main()).enabled();
        if (f == Feature.ASR && !config.audio().asrEnabled()
                || f == Feature.TTS && !config.audio().ttsEnabled()
                || f == Feature.WEATHER && !snapshot.permits("getWeather")
                || f == Feature.ROUTE && !snapshot.permits("planRoute")) return false;
        if (limit <= 0
                || verified == null
                || validUntil == null
                || !Arrays.stream(verified.split(",")).anyMatch(v -> v.trim().equals(f.name())))
            return false;
        try {
            if (!Instant.parse(validUntil).isAfter(Instant.now().plusSeconds(60))) return false;
        } catch (DateTimeException invalid) {
            return false;
        }
        if (blocked.getOrDefault(f, 0L) > System.currentTimeMillis()) return false;
        String secret = (f == Feature.WEATHER || f == Feature.ROUTE) ? mapKey : key;
        return secret != null && !secret.isBlank();
    }

    private static final DefaultRedisScript<Long> RESERVE =
            new DefaultRedisScript<>(
                    "local n=redis.call('incr',KEYS[1]) if n==1 then redis.call('expire',KEYS[1],172800) end return n",
                    Long.class);

    public void reserve(Feature f) {
        if (text(f) || !available(f)) throw new IllegalStateException("external service disabled");
        LocalDate day = LocalDate.now(ZoneOffset.ofHours(8));
        Long n = redis.execute(RESERVE, List.of(namespace + ":voice:allowance:" + f + ":" + day));
        if (n == null || n > limit) {
            blocked.put(
                    f,
                    day.plusDays(1).atStartOfDay().toInstant(ZoneOffset.ofHours(8)).toEpochMilli());
            throw new IllegalStateException("daily request cap");
        }
    }

    private JsonObject send(Feature feature, HttpRequest.Builder request, long deadline) {
        long duration = Math.min(8000, (deadline - System.nanoTime()) / 1_000_000);
        if (duration < 100) throw new IllegalStateException("turn expired");
        if (!text(feature)) reserve(feature);
        long started = System.nanoTime();
        try {
            HttpResponse<String> resp = exchange(request.timeout(Duration.ofMillis(duration)).build());
            if (resp.statusCode() != 200 || resp.body().length() > 1_000_000) {
                if (Set.of(401, 402, 403).contains(resp.statusCode()))
                    block(feature, Long.MAX_VALUE, resp.statusCode() == 401 ? "AUTH_FAILED" : "ALLOCATION_DENIED");
                else if (resp.statusCode() == 429) block(feature, System.currentTimeMillis() + 60000, "RATE_LIMITED");
                throw new IllegalStateException("provider refused");
            }
            var json = JsonParser.parseString(resp.body()).getAsJsonObject();
            if (json.has("error")
                    || json.has("status") && !"1".equals(json.get("status").getAsString())) {
                block(feature, System.currentTimeMillis() + 60000, "PROVIDER_ERROR");
                throw new IllegalStateException("provider unavailable");
            }
            log.info("[助手] 服务={} 耗时={}ms", feature, (System.nanoTime() - started) / 1_000_000);
            return json;
        } catch (Exception failed) {
            if (failed instanceof InterruptedException) Thread.currentThread().interrupt();
            if (Thread.currentThread().isInterrupted() || failed instanceof CancellationException)
                throw new CancellationException("turn interrupted");
            if (!text(feature) && blocked.getOrDefault(feature, 0L) <= System.currentTimeMillis())
                block(feature, System.currentTimeMillis() + 60000, "UNAVAILABLE");
            log.warn("[助手] 暂停调用 {}，原因={}", feature, failed.getClass().getSimpleName());
            throw new IllegalStateException("service unavailable");
        }
    }

    HttpResponse<String> exchange(HttpRequest request) throws java.io.IOException, InterruptedException {
        return CLIENT.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    /** 免费资格过期或模型不可用时均不得续签未确认卡。 */
    public boolean mayRenew() {
        return available(Feature.PLUS) && quota.mayRenew(policy().config().quota());
    }

    static Map<String, Object> function(String name) {
        String description = "declinePreview".equals(name)
                ? "仅回复咨询或澄清。用户询问怎么买、查询历史、否定、转述、假设或意图不明确时选择。不会生成交易预览。"
                : Objects.requireNonNull(DESCRIPTIONS.get(name));
        Map<String, Object> properties = new LinkedHashMap<>();
        if (name.equals("searchShops"))
            properties.put("keyword", Map.of("type", "string", "maxLength", 30));
        if (Set.of("listProducts", "readReviews", "readPosts", "planRoute").contains(name))
            properties.put("ref", Map.of("type", "integer", "minimum", 1, "maximum", 20));
        return Map.of(
                "type",
                "function",
                "function",
                Map.of(
                        "name",
                        name,
                        "description",
                        description,
                        "parameters",
                        Map.of(
                                "type",
                                "object",
                                "properties",
                                properties,
                                "additionalProperties",
                                false)));
    }

    static Map<String, Object> message(Message m) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("role", m.role());
        result.put("content", m.text());
        if (m.toolCallId() != null) result.put("tool_call_id", m.toolCallId());
        if (!m.calls().isEmpty())
            result.put(
                    "tool_calls",
                    m.calls().stream()
                            .map(
                                    c -> {
                                        Map<String, Object> args = new LinkedHashMap<>(c.args());
                                        if (args.containsKey("ref"))
                                            args.put("ref", Integer.valueOf(c.args().get("ref")));
                                        return Map.of(
                                                "id",
                                                c.id(),
                                                "type",
                                                "function",
                                                "function",
                                                Map.of(
                                                        "name",
                                                        c.name(),
                                                        "arguments",
                                                        JSON.toJson(args)));
                                    })
                            .toList());
        return result;
    }

    static Step parse(JsonObject json) {
        var choice = json.getAsJsonArray("choices").get(0).getAsJsonObject();
        if (choice.has("finish_reason") && !Set.of("stop", "tool_calls").contains(choice.get("finish_reason").getAsString()))
            throw new IllegalArgumentException("incomplete response");
        JsonObject m =
                json.getAsJsonArray("choices").get(0).getAsJsonObject().getAsJsonObject("message");
        List<Call> calls = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        if (m.has("tool_calls") && !m.get("tool_calls").isJsonNull())
            for (var el : m.getAsJsonArray("tool_calls")) {
                var tc = el.getAsJsonObject();
                String id = tc.get("id").getAsString();
                if (id.isBlank() || !ids.add(id) || id.length() > 128)
                    throw new IllegalArgumentException("invalid tool id");
                var fn = tc.getAsJsonObject("function");
                Map<String, String> args = new LinkedHashMap<>();
                for (var a :
                        JsonParser.parseString(fn.get("arguments").getAsString())
                                .getAsJsonObject()
                                .entrySet()) {
                    if (!a.getValue().isJsonPrimitive())
                        throw new IllegalArgumentException("invalid arguments");
                    args.put(a.getKey(), a.getValue().getAsString());
                }
                calls.add(new Call(id, fn.get("name").getAsString(), Map.copyOf(args)));
            }
        String content =
                m.has("content") && !m.get("content").isJsonNull()
                        ? m.get("content").getAsString()
                        : "";
        if (calls.isEmpty() && content.isBlank())
            throw new IllegalArgumentException("empty response");
        return new Step(content, List.copyOf(calls));
    }

    private static boolean text(Feature f) { return f == Feature.PLUS || f == Feature.FLASH; }

    /** 与非文本能力隔离，文本模型只有一个供应商额度池与故障状态。 */
    private void block(Feature feature, long until, String code) {
        if (text(feature)) {
            blocked.merge(Feature.PLUS, until, Math::max);
            blocked.merge(Feature.FLASH, until, Math::max);
            runtime.modelResult(false);
            lastFailure = code;
            runtime.suspend();
        } else blocked.merge(feature, until, Math::max);
    }

    private AgentPolicy policy() {
        var current = runtime == null ? AgentPolicy.BASIC : runtime.policy();
        var evaluation = trial.get();
        if (evaluation!=null && current==evaluation.active && current.revision()==0)
            return evaluation.draft;
        return current;
    }

    private boolean credential() { return modelKey != null && !modelKey.isBlank(); }

    private boolean validEndpoint() {
        // 北京公共兼容及试用入口只接受手工指定的完整地址，失败时不切换域名或重试。
        if ("https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions".equals(endpoint)
                || "https://trial.cn-beijing.maas.aliyuncs.com/compatible-mode/v1/chat/completions".equals(endpoint))
            return true;
        try {
            URI uri = URI.create(endpoint);
            return "https".equals(uri.getScheme()) && uri.getHost() != null
                    && !uri.getHost().regionMatches(true, 0, "trial.", 0, 6)
                    && uri.getHost().matches("[a-zA-Z0-9-]+[.]cn-beijing[.]maas[.]aliyuncs[.]com")
                    && uri.getPort() == -1 && uri.getUserInfo() == null
                    && uri.getQuery() == null && uri.getFragment() == null
                    && "/compatible-mode/v1/chat/completions".equals(uri.getRawPath());
        } catch (RuntimeException invalid) { return false; }
    }

    /** 聊天、交易预览和偏好提取均使用固定快照，每次真实请求单独统计。 */
    @Override
    public Step complete(boolean light, List<Message> messages, Set<String> tools, long deadline) {
        return invoke(light, messages, tools, deadline, UUID.randomUUID().toString()).step();
    }

    private record Invocation(Step step, long tokens) {}

    /** 首发评测仅在线程内绑定候选。始终核验环境、凭据、额度与签名任务授权。 */
    static final class Trial {
        final AgentPolicy active, draft;
        final java.util.function.BooleanSupplier authorized;
        int sent;
        long tokens;
        boolean unknown;
        Trial(AgentPolicy active, AgentPolicy draft, java.util.function.BooleanSupplier authorized) {
            this.active = active;
            this.draft = draft;
            this.authorized = authorized;
        }
    }

    private final ThreadLocal<Trial> trial = new ThreadLocal<>();

    <T> T trial(Trial request, java.util.function.Supplier<T> operation) {
        trial.set(request);
        try { return operation.get(); }
        finally { trial.remove(); }
    }

    private Invocation invoke(boolean light, List<Message> messages, Set<String> tools, long deadline, String id) {
        return invoke(light, messages, tools, deadline, id, null);
    }

    /** 只有证据已齐备的最终回答走流式读取，仅统计实际返回的用量。 */
    @Override
    public Step summarize(boolean light, List<Message> messages, long deadline, Consumer<String> delta) {
        return invoke(light, messages, Set.of(), deadline, UUID.randomUUID().toString(), delta).step();
    }

    private Invocation invoke(boolean light, List<Message> messages, Set<String> tools, long deadline,
            String id, Consumer<String> delta) {
        var feature = light ? Feature.FLASH : Feature.PLUS;
        var selected = policy();
        if (!available(feature) || light && !tools.isEmpty() || !tools.stream().allMatch(selected::permits))
            throw new IllegalStateException("model disabled");
        var evaluation = trial.get();
        if (evaluation != null && (runtime.policy() != evaluation.active || evaluation.sent >= 4
                || !evaluation.draft.config().enabled() || !evaluation.draft.config().quota().textEnabled()
                || !(light ? evaluation.draft.config().light() : evaluation.draft.config().main()).enabled()
                || !tools.stream().allMatch(evaluation.draft::permits)
                || !evaluation.authorized.getAsBoolean()))
            throw new CancellationException("evaluation stopped");
        var params = (evaluation == null ? selected : evaluation.draft).config().inference();
        String body = payload(messages, tools, params);
        if (delta != null) {
            var streaming = JsonParser.parseString(body).getAsJsonObject();
            streaming.addProperty("stream", true);
            var options = new JsonObject();
            options.addProperty("include_usage", true);
            streaming.add("stream_options", options);
            body = JSON.toJson(streaming);
        }
        long start = System.nanoTime(), startedAt = System.currentTimeMillis();
        long finish = Math.min(deadline, start + params.timeoutMs() * 1_000_000L);
        long actual = -1;
        boolean sent = false;
        String status = "FAILED";
        try {
            if (policy() != selected || !available(feature) || Thread.currentThread().isInterrupted()
                    || finish - start < 100_000_000L) throw new CancellationException("turn expired");
            var request = HttpRequest.newBuilder(URI.create(endpoint))
                    .header("Authorization", "Bearer " + modelKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body));
            sent = true;
            if (evaluation != null) evaluation.sent++;
            var json = delta == null ? send(feature, request, finish)
                    : stream(feature, request, finish, part -> {
                        if (selected != policy()) throw new CancellationException("configuration changed");
                        delta.accept(part);
                    });
            actual = actualTokens(json);
            if (actual > 0) runtime.metrics.counter("roamly.voice.tokens", "role", feature.name()).increment(actual);
            if (selected != policy()) throw new IllegalStateException("configuration changed");
            var result = normalizeDecision(parse(json),tools);
            if (result.calls().stream().anyMatch(call -> !tools.contains(call.name())))
                throw new IllegalArgumentException("tool not allowed");
            runtime.metrics.counter("roamly.voice.requests", "role", feature.name(), "result", "ok").increment();
            runtime.modelResult(true);
            lastFailure = "OK";
            status = "OK";
            return new Invocation(result, actual);
        } catch (CancellationException stopped) {
            status = "CANCELLED";
            runtime.metrics.counter("roamly.voice.requests", "role", feature.name(), "result", "cancelled").increment();
            throw stopped;
        } catch (RuntimeException failure) {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException("turn interrupted");
            if (available(feature)) lastFailure = "INVALID_RESPONSE";
            runtime.metrics.counter("roamly.voice.requests", "role", feature.name(), "result", "failed").increment();
            throw failure;
        } finally {
            if (evaluation != null && sent) {
                if (actual < 0) evaluation.unknown = true;
                else evaluation.tokens += actual;
            }
            if (sent) quota.record(id, feature.name(), selected.revision(), startedAt,
                    (System.nanoTime() - start) / 1_000_000L, actual,
                    Thread.currentThread().isInterrupted() ? "CANCELLED" : status);
            runtime.metrics.timer("roamly.voice.request.duration", "role", feature.name())
                    .record(System.nanoTime() - start, java.util.concurrent.TimeUnit.NANOSECONDS);
        }
    }

    private JsonObject stream(Feature feature, HttpRequest.Builder builder, long deadline,
            Consumer<String> delta) {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) throw new IllegalStateException("turn expired");
        var request = builder.timeout(Duration.ofNanos(remaining)).header("Accept", "text/event-stream").build();
        try {
            var response = CLIENT.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (var body = response.body()) {
                if (response.statusCode() != 200) {
                    if (Set.of(401, 402, 403).contains(response.statusCode()))
                        block(feature, Long.MAX_VALUE, response.statusCode() == 401 ? "AUTH_FAILED" : "ALLOCATION_DENIED");
                    if (response.statusCode() == 429)
                        block(feature, System.currentTimeMillis() + 60000, "RATE_LIMITED");
                    throw new IllegalStateException("provider refused");
                }
                // ofInputStream 的请求超时只覆盖响应头，另设整个响应体的硬截止时间。
                var watchdog = Thread.startVirtualThread(() -> {
                    try {
                        java.util.concurrent.TimeUnit.NANOSECONDS.sleep(Math.max(0, deadline - System.nanoTime()));
                        body.close();
                    } catch (InterruptedException complete) {
                        Thread.currentThread().interrupt();
                    } catch (java.io.IOException ignored) {
                        // 已在主读取路径关闭。
                    }
                });
                try {
                    if (response.headers().firstValue("Content-Type").orElse("").contains("application/json")) {
                        byte[] raw = body.readNBytes(1_000_001);
                        if (raw.length > 1_000_000) throw new IllegalStateException("provider response too large");
                        var json = JsonParser.parseString(new String(raw, StandardCharsets.UTF_8)).getAsJsonObject();
                        var step = parse(json);
                        if (!step.calls().isEmpty()) throw new IllegalStateException("unexpected tool");
                        delta.accept(step.text());
                        return json;
                    }
                    return ModelStream.read(body, delta);
                } finally {
                    watchdog.interrupt();
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new CancellationException("turn interrupted");
        } catch (java.io.IOException interrupted) {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException("turn interrupted");
            throw new IllegalStateException("stream interrupted", interrupted);
        }
    }

    static long actualTokens(JsonObject response) {
        try {
            var value = response.getAsJsonObject("usage").getAsJsonPrimitive("total_tokens");
            if (value.isNumber()) return Math.max(-1, value.getAsBigDecimal().longValueExact());
        } catch (RuntimeException unavailable) {
            // 未报告或无法可靠解析时返回未知，不能按零用量入账。
        }
        return -1;
    }

    private static boolean previewDecision(Set<String> tools) {
        return tools.equals(Set.of("previewPurchase")) || tools.equals(Set.of("previewCancel"));
    }

    /** 拒绝提议只是分类结果，不进入业务工具注册表。混合调用和自带参数仍按非法协议拦截。 */
    static Step normalizeDecision(Step step, Set<String> tools) {
        if (previewDecision(tools) && step.calls().size()==1) {
            var call=step.calls().getFirst();
            if ("declinePreview".equals(call.name()) && call.args().isEmpty())
                return new Step("",List.of());
        }
        return step;
    }

    static String payload(List<Message> messages, Set<String> tools, AgentPolicy.Inference params) {
        var payload = new LinkedHashMap<String, Object>();
        payload.put("model", AgentPolicy.MODEL);
        payload.put("messages", messages.stream().map(IntentModel::message).toList());
        payload.put("temperature", params.temperature());
        payload.put("max_tokens", params.maxTokens());
        payload.put("enable_thinking", false);
        if (!tools.isEmpty()) {
            var names=new ArrayList<>(tools);
            if (previewDecision(tools)) names.add("declinePreview");
            payload.put("tools", names.stream().map(IntentModel::function).toList());
            payload.put("tool_choice", "auto");
        } else {
            // 有工具历史的总结请求需保留原工具定义并明确禁用调用，否则模型可能输出原始协议文本。
            var previous = messages.stream().flatMap(message -> message.calls().stream())
                    .map(Call::name).filter(DESCRIPTIONS::containsKey).distinct().sorted().toList();
            if (!previous.isEmpty()) {
                payload.put("tools", previous.stream().map(IntentModel::function).toList());
                payload.put("tool_choice", "none");
            }
        }
        return JSON.toJson(payload);
    }

    /** 试调只能执行固定非业务问题，不接受客户端传入提示词或凭据。 */
    @Override
    public ProbeResult probe(long revision, String role, boolean live) {
        String id = UUID.randomUUID().toString();
        long start = System.nanoTime();
        var snapshot = policy();
        if (revision != snapshot.revision() || !Set.of("PLUS", "FLASH").contains(role))
            return new ProbeResult(false, "INVALID_REVISION_OR_ROLE", AgentPolicy.MODEL, id, 0, 0);
        var f = Feature.valueOf(role);
        if (!available(f)) return new ProbeResult(false, reason(), AgentPolicy.MODEL, id, 0, 0);
        if (!live) return new ProbeResult(true, "CONFIGURED", AgentPolicy.MODEL, id, 0, 0);
        try (var scope = runtime.bind(snapshot)) {
            var result = invoke(f == Feature.FLASH, List.of(Message.text("user", "请只回复：正常")),
                    Set.of(), start + 8_000_000_000L, id);
            return new ProbeResult(true, "OK", AgentPolicy.MODEL, id, (System.nanoTime()-start)/1_000_000,
                    result.tokens());
        } catch (RuntimeException denied) {
            return new ProbeResult(false, lastFailure, AgentPolicy.MODEL, id, (System.nanoTime()-start)/1_000_000, -1);
        }
    }

    private String reason() {
        if (!enabled || !policy().config().enabled()) return "DISABLED";
        if (!credential()) return "CREDENTIAL_MISSING";
        if (!validEndpoint()) return "ENDPOINT_UNVERIFIED";
        if (quota == null || !quota.verified()) return "QUOTA_UNVERIFIED";
        return "OK".equals(lastFailure) ? "ROLE_DISABLED" : lastFailure;
    }

    @Override
    public Map<String, Object> usage() {
        var view = quota.usage();
        view.put("quotaVerified", quota.verified() && validEndpoint());
        view.put("credentialConfigured", credential());
        view.put("model", AgentPolicy.MODEL);
        view.put("dailyLimit", policy().config().quota().dailyLimit());
        view.put("reason", available(Feature.PLUS) || available(Feature.FLASH) ? lastFailure : reason());
        return view;
    }

    private JsonObject map(Feature f, String path, String args, long deadline) {
        if (!available(f)) throw new IllegalStateException("map disabled");
        return send(
                f,
                HttpRequest.newBuilder(
                                URI.create(
                                        "https://restapi.amap.com/"
                                                + path
                                                + "?"
                                                + args
                                                + "&key="
                                                + URLEncoder.encode(
                                                        mapKey, StandardCharsets.UTF_8)))
                        .GET(),
                deadline);
    }

    @Override
    public Weather weather(String city, boolean forecast, long deadline) {
        if (city == null || !city.matches("[0-9]{6}"))
            throw new IllegalArgumentException("invalid city");
        if (devWeather != null) {
            var selected = policy();
            if (!enabled || !selected.config().enabled() || !selected.permits("getWeather"))
                throw new IllegalStateException("weather disabled");
            var result = devWeather.get(city, forecast, deadline);
            if (selected != policy()) throw new IllegalStateException("weather policy changed");
            return result;
        }
        var info =
                map(
                                Feature.WEATHER,
                                "v3/weather/weatherInfo",
                                "city=" + city + "&extensions=" + (forecast ? "all" : "base"),
                                deadline)
                        .getAsJsonArray(forecast ? "forecasts" : "lives")
                        .get(0)
                        .getAsJsonObject();
        if (!city.equals(info.get("adcode").getAsString()))
            throw new IllegalArgumentException("different city");
        String report = info.get("reporttime").getAsString();
        Instant time =
                LocalDateTime.parse(report.replace(' ', 'T')).toInstant(ZoneOffset.ofHours(8));
        if (time.isBefore(Instant.now().minusSeconds(forecast ? 86400 : 10800))
                || time.isAfter(Instant.now().plusSeconds(300)))
            throw new IllegalStateException("stale weather");
        String description;
        if (forecast) {
            StringJoiner days = new StringJoiner("，");
            for (var row : info.getAsJsonArray("casts")) {
                var day = row.getAsJsonObject();
                days.add(
                        day.get("date").getAsString()
                                + " "
                                + day.get("dayweather").getAsString()
                                + " "
                                + day.get("nighttemp").getAsString()
                                + "~"
                                + day.get("daytemp").getAsString()
                                + "℃");
            }
            description = days.toString();
        } else
            description =
                    info.get("weather").getAsString()
                            + " "
                            + info.get("temperature").getAsString()
                            + "℃";
        return new Weather(info.get("city").getAsString(), report, description);
    }

    @Override
    public Route route(Point origin, Point dest, boolean driving, long deadline) {
        var path =
                map(
                                Feature.ROUTE,
                                "v5/direction/" + (driving ? "driving" : "walking"),
                                "origin="
                                        + origin.longitude()
                                        + ","
                                        + origin.latitude()
                                        + "&destination="
                                        + dest.longitude()
                                        + ","
                                        + dest.latitude()
                                        + "&show_fields=cost",
                                deadline)
                        .getAsJsonObject("route")
                        .getAsJsonArray("paths")
                        .get(0)
                        .getAsJsonObject();
        long meters = path.get("distance").getAsLong(),
                seconds = path.getAsJsonObject("cost").get("duration").getAsLong();
        if (meters < 0 || seconds <= 0) throw new IllegalStateException("invalid route");
        return new Route(meters, seconds);
    }
}
