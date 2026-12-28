package com.roamly.voice.service;

import com.google.gson.Gson;
import com.roamly.voice.client.AgentMemoryClient;
import com.roamly.voice.exception.BusinessException;
import com.roamly.voice.service.IntentModel.Feature;
import com.roamly.voice.service.agent.*;
import com.roamly.voice.service.agent.AgentPort.Message;
import com.roamly.voice.service.dialogue.Dialogue;
import com.roamly.voice.service.dialogue.TradeTurn;
import com.roamly.voice.service.dialogue.Dialogue.*;

import io.swagger.v3.oas.annotations.media.Schema;

import jakarta.validation.constraints.*;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

/** 以服务端登录身份隔离会话。相同轮次回放同一份响应。 */
@Service
@lombok.RequiredArgsConstructor
@lombok.extern.slf4j.Slf4j
public class VoiceSessions {
    private final StringRedisTemplate redis;
    private final BusinessTools tools;
    private final IntentModel model;
    @org.springframework.beans.factory.annotation.Autowired private VoiceRuntime runtime;

    /** 握手与每次音频操作使用已发布的语音配置，版本变化后旧票不能复用。 */
    public AgentPolicy audioPolicy() { return runtime.current(); }
    private final AgentMemoryClient memory;
    private final AssistantLease lease;
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private final Semaphore capacity = new Semaphore(24);
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.roamly.voice.client.AiSyncClient diagnostics;
    private final Semaphore diagnosticSlots = new Semaphore(4);
    private final ConcurrentMap<String,Trace> traces=new ConcurrentHashMap<>();

    /** 仅在当前轮次记录工具类型、毫秒和结果，不复制模型输入或业务卡片。 */
    private static final class Trace {
        private String goal;
        private final List<Map<String,Object>> steps=new ArrayList<>();
        Trace(String goal) { this.goal=goal; }
        void add(ShoppingAgent.ToolTrace t) {
            if (steps.size()<32) steps.add(Map.of("name",t.name(),"ms",t.elapsedMs(),"ok",t.ok()));
        }
    }

    private void finishTrace(String token,long started,long revision,Reply result,State state,boolean cancelled) {
        var trace=traces.remove(token);
        if (trace==null || diagnostics==null || !diagnosticSlots.tryAcquire()) return;
        String outcome=cancelled ? "CANCELLED" : result==null || "FAILED".equals(result.status()) ? "FAILED"
                : result.canTrade() ? "PREVIEW" : state.question!=null && state.question.version()==result.contextVersion()
                ? state.question.slot() : "AI".equals(result.mode()) ? "ANSWER" : "BASIC";
        Map<String,Object> row=Map.of("op","trace","goal",trace.goal,"outcome",outcome,
                "elapsed",System.currentTimeMillis()-started,"revision",revision,"steps",List.copyOf(trace.steps),
                "traceId",TurnEventStore.reference(token),
                "episode",UUID.nameUUIDFromBytes(("episode:"+Objects.toString(state.conversationId,state.sessionId))
                        .getBytes(StandardCharsets.UTF_8)).toString(),
                "sequence",Math.max(0,state.version),
                "cards",result==null?0:result.cards().size());
        Thread.startVirtualThread(() -> {
            try { diagnostics.exchange(row); }
            catch (RuntimeException unavailable) { log.debug("[助手] 匿名诊断写入失败"); }
            finally { diagnosticSlots.release(); }
        });
    }
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ConversationHistory history;
    private final ConcurrentMap<String, Thread> running = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, String> credentials = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Integer> subscribers = new ConcurrentHashMap<>();
    private final Object[] admission = java.util.stream.IntStream.range(0, 64).mapToObj(i -> new Object()).toArray();

    @jakarta.annotation.PreDestroy
    void shutdown() {
        workers.shutdownNow();
    }

    private static final List<String> FEATURES =
            List.of("turnProgress", "evidenceCards", "memory", "audioCapabilities",
                    "turnEventsV1", "interruptV1", "historyV1", "routePatchV1", "comparisonV1",
                    "turnEventsV2", "clarifyV1", "steerV1");

    @Value("${voice.agent-v2.enabled:${VOICE_AGENT_V2_ENABLED:false}}")
    private boolean assistantV2;
    private static final String TRADE_DECISION = "判断本轮用户意图，只调用一个工具。用户本人现在明确要求购买或取消待付款订单，调用对应预览，即使缺少对象或数量也由系统追问。其他情况一律调用 declinePreview，尤其是询问方法、询价、假设、引语、否定、支付或不确定时。“怎么买”是咨询，“帮我下个订单”“来三份”“我要两份”是购买。已选套餐时，“我要这个”表示要买当前套餐并追问份数，“改成两份”要求重新核价预览，不能替用户提交。忌口不是撤销。";
    private static final Duration TTL = Duration.ofMinutes(30);
    private static final Gson JSON = new Gson();

    @Value("${voice.enabled:false}")
    private boolean enabled;

    @Value("${voice.audio.enabled:false}")
    private boolean audio;

    @Value("${voice.namespace:roamly}")
    private String namespace;

    @Schema(description = "创建会话或恢复已有会话，能力列表可选")
    public record Open(
            @Pattern(regexp = "[a-f0-9-]{36}") String sessionId,
            @Size(max = 32) String cityCode,
            @DecimalMin("-180") @DecimalMax("180") Double longitude,
            @DecimalMin("-90") @DecimalMax("90") Double latitude,
            @Pattern(regexp = "SHOP|PRODUCT|ORDER|VOUCHER") String sourceType,
            @Pattern(regexp = "[1-9][0-9]{0,18}") String sourceId,
            @Size(max = 16) List<@NotBlank @Size(max = 32) String> clientCapabilities,
            @Pattern(regexp="[A-Za-z0-9_-]{1,64}") String conversationId,
            @PositiveOrZero Long expectedRevision) {
        public Open(String sessionId, String cityCode, Double longitude, Double latitude,
                String sourceType, String sourceId, List<String> capabilities) {
            this(sessionId, cityCode, longitude, latitude, sourceType, sourceId, capabilities, null, null);
        }
    }

    @Schema(description = "服务端和本端协商的能力。mode 是当前可用性，每轮以回复为准")
    public record Opened(
            String sessionId,
            String ticket,
            boolean audio,
            long contextVersion,
            List<String> capabilities,
            String mode,
            boolean asr,
            boolean tts,
            String conversationId,
            Long revision) {}

    @Schema(description = "本轮页面对象，仅作为业务查询的候选引用")
    public record PageContext(
            @NotBlank @Pattern(regexp = "SHOP|PRODUCT|ORDER|VOUCHER") String sourceType,
            @NotBlank @Pattern(regexp = "[1-9][0-9]{0,18}") String sourceId) {}

    @Schema(description = "终止当前生成，不提交或取消任何订单")
    public record Cancel(
            @Schema(description="已收到的代次。仅当提交响应尚未到达且已读序号为零时可以省略")
            @Pattern(regexp="(?:[a-f0-9-]{36})?") String generation,
            @NotNull @PositiveOrZero @Max(128) Long seenSeq) {}

    @Schema(description = "文字或最终转写。同轮重试必须保留编号、版本、内容和起点")
    public record Input(
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{1,64}") String turnId,
            @NotBlank @Size(max = 300) String text,
            @NotNull @PositiveOrZero Long contextVersion,
            @DecimalMin("-180") @DecimalMax("180") Double originLongitude,
            @DecimalMin("-90") @DecimalMax("90") Double originLatitude,
            @Size(max = 64) String originLabel,
            Boolean clearOrigin,
            @Pattern(regexp="[A-Za-z0-9_-]{1,64}") String conversationId,
            @PositiveOrZero Long expectedRevision,
            @jakarta.validation.Valid PageContext pageContext,
            @Size(max=8) List<@NotBlank @Pattern(regexp="budget|people|mildOnly|origin|source|keyword|sort|noCilantro") String> removedConditions,
            @Pattern(regexp="[A-Za-z0-9_-]{1,64}") String supersedesTurnId,
            @PositiveOrZero @Max(128) Long seenSeq,
            @Pattern(regexp="[A-Za-z0-9_-]{1,64}") String routeSourceTurnId) {
        public Input(String turnId, String text, Long version, Double longitude, Double latitude,
                String label, Boolean clearOrigin, String conversationId, Long expectedRevision,
                PageContext pageContext, List<String> removedConditions, String supersedesTurnId, Long seenSeq) {
            this(turnId,text,version,longitude,latitude,label,clearOrigin,conversationId,expectedRevision,
                    pageContext,removedConditions,supersedesTurnId,seenSeq,null);
        }
        public Input(String turnId, String text, Long version, Double longitude, Double latitude,
                String label, Boolean clearOrigin) {
            this(turnId, text, version, longitude, latitude, label, clearOrigin,
                    null, null, null, null, null, null);
        }
    }

    private String prefix() {
        return namespace + ":voice:";
    }

    private String base(String sid) {
        return prefix() + "{" + sid + "}:";
    }

    private BusinessException stale() {
        return BusinessException.conflict("VOICE_STALE", "对话已更新或失效，请重新连接");
    }

    private void limit(String subject, int max) {
        String k = prefix() + "limit:" + subject + ":" + System.currentTimeMillis() / 60000;
        var n = redis.opsForValue().increment(k);
        if (n == null || n > max) throw new BusinessException(429, "VOICE_LIMIT", "请求过于频繁，请稍后再试");
        if (n == 1) redis.expire(k, Duration.ofSeconds(90));
    }

    private String user() {
        if (!enabled) throw new BusinessException(503, "VOICE_DISABLED", "语音助手暂未开放");
        return tools.user();
    }

    private State owned(String sid, String uid) {
        if (!sid.matches("[a-f0-9-]{36}")) throw stale();
        State s = JSON.fromJson(redis.opsForValue().get(base(sid) + "state"), State.class);
        if (s == null || !uid.equals(s.owner)) throw stale();
        return s;
    }

    /** 首次创建会话；断线后只重新签发单次音频握手票据。 */
    public Opened open(Open input) {
        String uid = user();
        if (input.sourceId() != null) {
            try {
                Long.parseLong(input.sourceId());
            } catch (NumberFormatException e) {
                throw BusinessException.badRequest("INVALID_ID", "来源编号无效");
            }
        }
        limit("open:" + uid, 15);
        State s;
        if (input.sessionId() != null) {
            s = owned(input.sessionId(), uid);
            if (input.conversationId() != null && !input.conversationId().equals(s.conversationId)) throw stale();
            if (s.conversationId != null) history.check(s, tools.bearer());
        }
        else {
            s = new State();
            s.sessionId = UUID.randomUUID().toString();
            s.policyStamp = runtime.current().stamp();
            s.owner = uid;
            s.negotiated =
                    input.clientCapabilities() != null
                            && input.clientCapabilities().contains("turnProgress");
            var requested = input.clientCapabilities() == null ? List.of() : input.clientCapabilities();
            s.turnEvents = requested.contains("turnEventsV1");
            s.routePatch = s.turnEvents && requested.contains("routePatchV1") && model.available(Feature.ROUTE);
            s.interruptible = s.turnEvents && requested.contains("interruptV1");
            s.cloudHistory = history != null && s.turnEvents && requested.contains("historyV1");
            s.negotiated |= s.turnEvents;
            s.assistantV2 = assistantV2 && s.interruptible && requested.contains("turnEventsV2");
            if (input.sourceId()!=null) s.pageKey = input.sourceType()+":"+input.sourceId();
            s.cityCode = input.cityCode();
            if (input.longitude() != null && input.latitude() != null) {
                s.longitude = input.longitude();
                s.latitude = input.latitude();
            }
            switch (Objects.toString(input.sourceType(), "")) {
                case "SHOP" -> s.shopId = input.sourceId();
                case "PRODUCT" -> s.productId = input.sourceId();
                case "ORDER" -> s.orderId = input.sourceId();
                case "VOUCHER" -> s.voucherId = input.sourceId();
            }
            if (input.conversationId() != null) {
                if (!s.cloudHistory) throw stale();
                history.restore(s, tools.bearer(), input.conversationId(), input.expectedRevision());
            }
            redis.opsForValue().set(base(s.sessionId) + "state", JSON.toJson(s), TTL);
        }
        var capabilities =
                input.clientCapabilities() == null
                        ? List.<String>of()
                        : FEATURES.stream()
                                .filter(n -> input.clientCapabilities().contains(n) || s.assistantV2 && Set.of("clarifyV1","steerV1").contains(n))
                                .filter(n -> !Set.of("turnEventsV2","clarifyV1","steerV1").contains(n) || assistantV2 && s.assistantV2)
                                .filter(n -> !n.equals("turnProgress") || s.negotiated)
                                .filter(n -> !n.equals("turnEventsV1") || s.turnEvents)
                                .filter(n -> !n.equals("interruptV1") || s.interruptible)
                                .filter(n -> !n.equals("historyV1") || s.cloudHistory)
                                .filter(n -> !n.equals("comparisonV1") || s.turnEvents
                                        && runtime.current().permits("compareProducts") && model.available(Feature.PLUS))
                                .filter(n -> !n.equals("routePatchV1") || s.routePatch && model.available(Feature.ROUTE))
                                .toList();
        AgentPolicy current = runtime.current();
        boolean asr = audio && model.available(Feature.ASR);
        boolean tts = audio && model.available(Feature.TTS);
        boolean active = capabilities.contains("audioCapabilities") ? asr || tts : asr && tts;
        String ticket = active ? UUID.randomUUID().toString() : null;
        if (active)
            redis.opsForValue()
                    .set(prefix() + "ticket:" + ticket, current.stamp() + "|" + s.sessionId, Duration.ofSeconds(30));
        return new Opened(
                s.sessionId,
                ticket,
                active,
                s.version,
                capabilities,
                model.available(Feature.PLUS) || model.available(Feature.FLASH) ? "AI" : "BASIC",
                asr,
                tts, s.conversationId, s.conversationId == null ? null : s.historyRevision);
    }

    /** 一次性消费，不在 URL 或 Redis 中存登录凭证。 */
    public String consume(String ticket) {
        if (!enabled || !audio || ticket == null || !ticket.matches("[a-f0-9-]{36}")) return null;
        String sid = redis.opsForValue().getAndDelete(prefix() + "ticket:" + ticket);
        String stamp = runtime.current().stamp() + "|";
        if (sid == null || !sid.startsWith(stamp)) return null;
        sid = sid.substring(stamp.length());
        try {
            owned(sid, user());
            return sid;
        } catch (RuntimeException denied) {
            return null;
        }
    }

    /** 音频通道不接受任意合成文本，只播报已保存的回复。 */
    public String speech(String sid, String turn) {
        Reply reply =
                JSON.fromJson(redis.opsForValue().get(base(sid) + "reply:" + turn), Reply.class);
        if (reply == null) throw stale();
        String message = reply.caption();
        if (!reply.cards().isEmpty()) {
            Card first = reply.cards().getFirst();
            if (Set.of("SHOP", "PRODUCT", "ORDER_PREVIEW", "CANCEL_PREVIEW").contains(first.kind()))
                message =
                        first.title()
                                + "。"
                                + (first.payAmount() == null
                                        ? ""
                                        : ("SHOP".equals(first.kind()) ? "人均" : "")
                                                + Dialogue.money(first.payAmount())
                                                + "。")
                                + message;
        }
        return message.substring(0, Math.min(message.length(), 240));
    }

    /** 音频和文字入口共享用户级频控。 */
    public void audioLimit(String sid, boolean speaking) {
        State s = JSON.fromJson(redis.opsForValue().get(base(sid) + "state"), State.class);
        if (s == null) throw stale();
        limit("audio:" + s.owner, 40);
        model.reserve(speaking ? Feature.TTS : Feature.ASR);
    }

    private static final DefaultRedisScript<Long> RELEASE =
            new DefaultRedisScript<>(
                    "if redis.call('get',KEYS[1])==ARGV[1] then return redis.call('del',KEYS[1])"
                            + " end return 0",
                    Long.class);
    private static final DefaultRedisScript<Long> SAVE =
            new DefaultRedisScript<>(
                    """
if redis.call('get',KEYS[1])~=ARGV[1] or redis.call('exists',KEYS[2])==0 then return 0 end
redis.call('set',KEYS[2],ARGV[2],'EX',1800)
redis.call('set',KEYS[3],ARGV[3],'EX',600)
return 1
""",
                    Long.class);

    private record Work(String token, String digest, String stage, long started) {}

    private String digest(Input input) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(JSON.toJson(input).getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private Reply pending(String turn, long version, String stage) {
        boolean failed = "FAILED".equals(stage);
        return new Reply(
                failed ? "本轮未完成，请重新查询。" : "正在查询",
                List.of(),
                version,
                null,
                turn,
                failed ? "FAILED" : "RUNNING",
                "BASIC",
                stage,
                failed ? null : 800,
                List.of(),
                List.of(),
                List.of(),
                false);
    }

    /** 断线后只读原结果，不执行任何工具，不消耗模型额度。 */
    public Reply progress(String sid, String turn) {
        if (!turn.matches("[A-Za-z0-9_-]{1,64}")) throw stale();
        var s = owned(sid, user());
        if (s.conversationId != null) history.check(s,tools.bearer());
        Reply reply = lookup(s, turn, null);
        if (reply == null) throw new BusinessException(404, "VOICE_TURN_MISSING", "未找到当前轮次");
        return reply;
    }

    private Reply lookup(State s, String turn, String fingerprint) {
        String root = base(s.sessionId);
        Work w = JSON.fromJson(redis.opsForValue().get(root + "work:" + turn), Work.class);
        if (w == null) return null;
        if (fingerprint != null && !w.digest().equals(fingerprint)) throw stale();
        String value = redis.opsForValue().get(root + "reply:" + turn);
        if (value != null) {
            var reply = JSON.fromJson(value, Reply.class);
            // 工作线程可能在读取 state 与 reply 之间刚好原子提交，重读版本避免将有效终态误报为过期。
            if (reply.contextVersion() != s.version && !"CANCELLED".equals(reply.status())) {
                s = owned(s.sessionId,s.owner);
                if (reply.contextVersion() != s.version) throw stale();
            }
            if (reply.activeActionId() != null && (!model.available(Feature.PLUS)
                    || !runtime.current().stamp().equals(s.policyStamp))) {
                lease.revoke(Long.parseLong(s.owner), s.sessionId);
                return new Reply("AI 暂不可用，原确认卡已失效。", List.of(), s.version, null)
                        .finish(turn, false, false);
            }
            return reply;
        }
        boolean stale =
                System.currentTimeMillis() - w.started() > 30000
                        || !w.token().equals(redis.opsForValue().get(root + "busy"));
        Reply result = pending(turn, s.version, stale ? "FAILED" : w.stage());
        return s.turnEvents ? result.tracked(s,w.token(),0) : result;
    }

    private TurnEventStore events(String sid, String turn, String generation) {
        return new TurnEventStore(redis, base(sid), turn, generation);
    }

    private void applyContext(State s, Input input) {
        if (input.removedConditions() != null) {
            for (String removed : input.removedConditions()) switch (removed) {
                case "source" -> s.clearPageSelection();
                case "budget" -> { s.budget = 0; s.clarifyBudget = s.perHead = false; }
                case "people" -> s.people = 0;
                case "mildOnly" -> s.mildOnly = false;
                case "noCilantro" -> s.noCilantro = false;
                case "keyword" -> s.keyword = null;
                case "sort" -> s.sort = "RECOMMENDED";
                case "origin" -> {
                    s.longitude = s.latitude = null;
                    s.travelMode = s.originLabel = null;
                    s.walkMinutes = 0;
                }
            }
        }
        var page = input.pageContext();
        if (page == null) return;
        String id = page.sourceId();
        try {
            Long.parseLong(id);
        } catch (NumberFormatException invalid) {
            throw BusinessException.badRequest("INVALID_ID","来源编号无效");
        }
        String pageKey = page.sourceType()+":"+id;
        if (s.assistantV2 && pageKey.equals(s.pageKey)) return;
        s.pageKey = pageKey;
        s.question = null;
        // 保留之前展示的有序卡片用于跨店比较，页面引用不能充当交易授权。
        s.shopId = s.productId = s.orderId = s.voucherId = null;
        switch (page.sourceType()) {
            case "SHOP" -> s.shopId = id;
            case "PRODUCT" -> s.productId = id;
            case "ORDER" -> s.orderId = id;
            case "VOUCHER" -> s.voucherId = id;
        }
    }

    private BusinessException historyConflict() {
        return BusinessException.conflict("CONVERSATION_CONFLICT", "会话已更新，请刷新后继续");
    }

    private void signalStop(String token) {
        Thread reader = running.get(token);
        if (reader != null && reader != Thread.currentThread()) reader.interrupt();
    }

    private Work work(String sid, String turn) {
        if (turn == null || !turn.matches("[A-Za-z0-9_-]{1,64}")) throw stale();
        return JSON.fromJson(redis.opsForValue().get(base(sid)+"work:"+turn), Work.class);
    }

    private static final DefaultRedisScript<Long> SET_CONTEXT = new DefaultRedisScript<>("""
            if redis.call('get',KEYS[1])~=ARGV[1] or redis.call('exists',KEYS[2])==0 then return 0 end
            redis.call('set',KEYS[2],ARGV[2],'EX',1800)
            return 1
            """, Long.class);

    private State begin(String sid, String uid, Input input, String token, String fingerprint, long started) {
        String root = base(sid), turn = input.turnId(), replaced = input.supersedesTurnId();
        String original = redis.opsForValue().get(root+"state");
        var s = JSON.fromJson(original, State.class);
        if (s == null || !uid.equals(s.owner) || !s.turnEvents) throw stale();
        if (replaced != null && (!s.interruptible || replaced.equals(turn))) throw stale();
        Work prior = replaced == null ? null : work(sid,replaced);
        if (s.version != input.contextVersion()
                && !(prior != null && input.contextVersion()+1 == s.version)) throw stale();
        if (input.conversationId() != null && (!s.cloudHistory
                || s.conversationId != null && !input.conversationId().equals(s.conversationId))) throw historyConflict();
        if (s.conversationId == null && input.conversationId() != null)
            history.restore(s, tools.bearer(), input.conversationId(), input.expectedRevision());
        if (s.conversationId != null) {
            if (input.expectedRevision() == null || input.expectedRevision() != s.historyRevision
                    && !(prior != null && input.expectedRevision()+1 == s.historyRevision)) throw historyConflict();
            history.check(s, tools.bearer());
        }
        long seen = Objects.requireNonNullElse(input.seenSeq(), 0L);
        var previous = prior == null ? null : events(sid,replaced,prior.token());
        var visible = previous == null ? null : previous.prefix(seen);
        if (previous != null && !prior.token().equals(redis.opsForValue().get(root+"latest"))) throw stale();
        if (input.routeSourceTurnId() != null) {
            if (!s.routePatch || prior != null || s.pending != null || s.last.isEmpty()
                    || !s.policyStamp.equals(runtime.policy().stamp()) || !runtime.policy().permits("planRoute")
                    || !model.available(Feature.ROUTE) || !model.available(Feature.PLUS)
                    || input.originLongitude() == null || Boolean.TRUE.equals(input.clearOrigin())
                    || input.pageContext() != null || input.removedConditions() != null
                    || !"补查上轮推荐的路线".equals(input.text())) throw stale();
            Reply source = lookup(s,input.routeSourceTurnId(),null);
            if (source == null || !"COMPLETED".equals(source.status()) || !"AI".equals(source.mode())
                    || !source.cards().equals(s.last) || source.contextVersion() != s.version
                    || s.last.stream().anyMatch(c -> c.actionId()!=null || c.shopId()==null
                        || !Set.of("SHOP","PRODUCT").contains(c.kind()))) throw stale();
        } else if (prior == null) applyContext(s,input);
        if (visible != null && !visible.cards().isEmpty()) {
            // 第一条已展示，但最终状态可能尚未提交，先合并本轮经校验的筛选条件。
            String conditions = redis.opsForValue().get(root+"filters:"+prior.token());
            if (conditions != null) JSON.fromJson(conditions,Filters.class).apply(s);
        }
        limit("turn:"+uid,30);
        var store = events(sid,turn,token);
        String workJson = JSON.toJson(new Work(token,fingerprint,"PLANNING",started));
        if (!store.claim(original, prior == null ? null : prior.token(), replaced, workJson)) throw stale();
        try {
            if (prior != null) {
                signalStop(prior.token());
                if (s.assistantV2) lease.revoke(Long.parseLong(uid),sid);
                if (!Boolean.TRUE.equals(redis.hasKey(root+"reply:"+replaced))) {
                    var stopped = interrupted(s, replaced, visible, "CANCELLED");
                    var cancelled = previous.finish(s,token,stopped,false);
                    if (s.conversationId != null)
                        history.save(s, tools.bearer(), replaced, cancelled.seq(), visible.text(), visible.cards(), "CANCELLED");
                }
                if (input.contextVersion() < s.version) s.resetSelection();
                TurnEventStore.restorePrefix(s,visible);
                applyContext(s,input);
            }
            if (s.conversationId != null) {
                String owner = tools.bearer();
                if (!history.begin(s, owner, turn, input.text(), replaced)) throw historyConflict();
                credentials.put(token,owner);
            }
            if (!Long.valueOf(1).equals(redis.execute(SET_CONTEXT, List.of(root+"busy",root+"state"),
                    token, JSON.toJson(s)))) throw stale();
            store.stage("PLANNING", workJson);
            return s;
        } catch (RuntimeException failed) {
            credentials.remove(token);
            redis.execute(RELEASE,List.of(root+"busy"),token);
            throw failed;
        }
    }

    private record Filters(int people,int budget,boolean mildOnly,boolean perHead,boolean ambiguous,
            int category,String city,String keyword,String sort,boolean noCilantro) {
        static Filters from(State s) {
            return new Filters(s.people,s.budget,s.mildOnly,s.perHead,s.clarifyBudget,
                    s.category,s.cityCode,s.keyword,s.sort,s.noCilantro);
        }
        void apply(State s) {
            if (!Objects.equals(s.cityCode,city)) {
                s.latitude=s.longitude=null;
                s.originLabel=s.travelMode=null;
                s.walkMinutes=0;
            }
            s.people=people; s.budget=budget; s.mildOnly=mildOnly; s.perHead=perHead;
            s.clarifyBudget=ambiguous; s.category=category; s.cityCode=city; s.keyword=keyword; s.sort=sort; s.noCilantro=noCilantro;
        }
    }

    private Reply interrupted(State s, String turn, TurnEventStore.Prefix prefix, String status) {
        String notice = "CANCELLED".equals(status) ? "已停止回答" : "回答中断，已保留收到的内容";
        return new Reply(prefix.text(),prefix.cards(),s.version,null,turn,status,"AI",null,null,
                List.of(notice),List.of(),List.of(),false);
    }

    /** 验证本人和游标后返回只读流。连接消失不会重新提交原问题。 */
    public org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody stream(
            String sid,String turn,long afterSeq) {
        var s = owned(sid,user());
        var w = work(sid,turn);
        if (w == null || !s.turnEvents) throw stale();
        if (s.conversationId != null) history.check(s, tools.bearer());
        var store = events(sid,turn,w.token());
        if (afterSeq < 0 || afterSeq > store.length()) throw stale();
        limit("stream:"+s.owner,90);
        return output -> {
            subscribers.compute(s.owner, (key,count) -> {
                if (count != null && count >= 4) throw new BusinessException(429,"VOICE_BUSY","订阅过多");
                return count == null ? 1 : count+1;
            });
            try {
                store.write(output,afterSeq);
            } finally {
                subscribers.computeIfPresent(s.owner,(key,count) -> count == 1 ? null : count-1);
            }
        };
    }

    private static final DefaultRedisScript<Long> STOP = new DefaultRedisScript<>("""
            if redis.call('get',KEYS[1])~=ARGV[1] or redis.call('exists',KEYS[2])>0 then return 0 end
            redis.call('set',KEYS[1],ARGV[2],'EX',10)
            return 1
            """,Long.class);

    /** 终止指定代次并保存可见前缀。重试只读取已有终态，不动后继轮次。 */
    public Reply cancel(String sid, String turn, Cancel cancel) {
        String uid = user();
        if (sid == null || !sid.matches("[a-f0-9-]{36}") || !turn.matches("[A-Za-z0-9_-]{1,64}")) throw stale();
        synchronized (admission[sid.hashCode() & 63]) {
            State s = owned(sid,uid);
            if (!s.interruptible) throw stale();
            if (s.conversationId != null) history.check(s, tools.bearer());
            String root = base(sid), guard = UUID.randomUUID().toString();
            boolean awaiting = cancel.generation() == null || cancel.generation().isEmpty();
            if (awaiting) {
                if (cancel.seenSeq()!=0L) throw stale();
                limit("cancel:"+uid,60);
                // 先到达的停止请求也有效。CLAIM 会原子拒绝随后到达的同编号提问。
                redis.opsForValue().set(root+"stop:"+turn,"1",Duration.ofMinutes(11));
            }
            var w = work(sid,turn);
            if (awaiting && w == null)
                return interrupted(s,turn,new TurnEventStore.Prefix("",List.of(),0),"CANCELLED")
                        .tracked(s,null,0);
            if (w == null || !awaiting && !w.token().equals(cancel.generation())) throw stale();
            var store = events(sid,turn,w.token());
            var visible = store.prefix(cancel.seenSeq());
            if (!Long.valueOf(1).equals(redis.execute(STOP,List.of(root+"busy",root+"reply:"+turn),
                    w.token(),guard))) return progress(sid,turn);
            try {
                signalStop(w.token());
                String conditions = redis.opsForValue().get(root+"filters:"+w.token());
                if (conditions != null && !visible.cards().isEmpty()) JSON.fromJson(conditions,Filters.class).apply(s);
                TurnEventStore.restorePrefix(s,visible);
                lease.revoke(Long.parseLong(uid),sid);
                s.pending = null;
                var result = store.finish(s,guard,interrupted(s,turn,visible,"CANCELLED"),true);
                if (s.conversationId != null)
                    history.save(s,tools.bearer(),turn,result.seq(),visible.text(),visible.cards(),"CANCELLED");
                return result;
            } finally {
                redis.execute(RELEASE,List.of(root+"busy"),guard);
            }
        }
    }

    /** 按用户与会话抢占轮次；V2 使用请求线程捕获的身份快照异步预览。 */
    public Reply turn(String sid, Input input) {
        String uid = user();
        State s = owned(sid, uid);
        String fingerprint = digest(input);
        var cached = lookup(s, input.turnId(), fingerprint);
        if (cached != null) {
            if (s.conversationId != null) history.check(s,tools.bearer());
            return cached;
        }
        if (input.contextVersion() != s.version && input.supersedesTurnId() == null) throw stale();
        if (input.routeSourceTurnId()!=null && !s.turnEvents) throw stale();
        if ((input.originLongitude() == null) != (input.originLatitude() == null))
            throw BusinessException.badRequest("VOICE_ORIGIN", "起点经纬度须同时提供");
        String root = base(sid), lock = root + "busy", token = UUID.randomUUID().toString();
        if (s.turnEvents && Boolean.TRUE.equals(redis.hasKey(root+"stop:"+input.turnId())))
            return interrupted(s,input.turnId(),new TurnEventStore.Prefix("",List.of(),0),"CANCELLED")
                    .tracked(s,null,0);
        if (!s.turnEvents && !Boolean.TRUE.equals(
                redis.opsForValue().setIfAbsent(lock, token, Duration.ofSeconds(45)))) {
            var existing = lookup(s, input.turnId(), fingerprint);
            if (existing != null) return existing;
            throw stale();
        }
        boolean handedOff = false;
        String text = input.text().trim(), turn = input.turnId(), work = root + "work:" + turn;
        long started = System.currentTimeMillis();
        AgentPolicy policy = runtime.current();
        try (var scope = runtime.bind(policy)) {
            synchronized (admission[sid.hashCode() & 63]) {
                s = owned(sid, uid);
                var previous = lookup(s, turn, fingerprint);
                if (previous != null) return previous;
                if (s.turnEvents) {
                    s = begin(sid,uid,input,token,fingerprint,started);
                } else {
                    if (input.contextVersion() != s.version) throw stale();
                    limit("turn:" + uid, 30);
                    redis.opsForValue().set(work,JSON.toJson(new Work(token,fingerprint,"PLANNING",started)),
                            Duration.ofMinutes(11));
                }
            }
            long owner = Long.parseLong(uid);
            s.assistantV2 &= assistantV2;
            boolean changed = !policy.stamp().equals(s.policyStamp);
            if (changed) {
                s.resetSelection();
                s.policyStamp = policy.stamp();
            }
            var intent = TradeTurn.interpret(s,text);
            if (!Set.of("BUY","CANCEL").contains(intent.name())) s.question=null;
            boolean active = model.available(Feature.PLUS);
            boolean simple = ShoppingAgent.simple(text);
            boolean canModel = active || simple && model.available(Feature.FLASH);
            boolean confirmation = !Dialogue.declinesTrade(text) && Constraints.has(text, "确认下单|确认取消|^确认[。！!]?$|同意提交|直接支付|帮我支付");
            if (!active) lease.revoke(owner,sid);
            if (s.turnEvents && !token.equals(redis.opsForValue().get(lock))) throw stale();
            if (confirmation && !changed
                    && active
                    && s.pending != null
                    && !text.contains("不")
                    && input.originLongitude() == null
                    && !Boolean.TRUE.equals(input.clearOrigin())) {
                return save(
                        s,
                        token,
                        new Reply("请点击当前有效的确认卡，支付需在订单页操作。", List.of(), ++s.version, s.pending)
                                .finish(turn, true, true));
            }
            if (s.pending != null) {
                lease.revoke(owner, sid);
                tools.trade(
                        new TradeRequest(sid, turn, s.version + 1, "DISMISS", null, null, 0, null));
                s.pending = null;
            }
            if (Boolean.TRUE.equals(input.clearOrigin()) || input.originLatitude() != null) {
                s.longitude = input.originLongitude();
                s.latitude = input.originLatitude();
                s.originLabel = input.originLongitude() == null ? null : input.originLabel();
                if (input.routeSourceTurnId() == null) {
                    s.travelMode = null;
                    s.walkMinutes = 0;
                }
            }
            boolean transaction = Set.of("BUY", "CANCEL").contains(intent.name());
            boolean withdraw = Dialogue.onlyWithdraw(text);
            if (s.assistantV2 && !transaction && text.matches("[0-9一二两三四五六七八九十]{1,3}[。！! ]*")) {
                return save(s,token,new Reply("这个数字是卡片序号还是份数？可以说“买第一款”或“来一份”。",
                        List.of(),++s.version,null).finish(turn,active,false));
            }
            if (withdraw || confirmation) {
                return save(
                        s,
                        token,
                        new Reply(
                                        withdraw ? "已撤回提议，已有订单没有改变。" : "请点击有效的确认卡提交。",
                                        List.of(),
                                        ++s.version,
                                        null)
                                .finish(turn, s.assistantV2 && active, false));
            }
            if (!canModel || !permitsIntent(policy, intent.name())) {
                lease.revoke(owner, sid);
                return save(s, token, basic(s, input, tools));
            }
            if (transaction && !s.assistantV2) {
                try {
                    return save(s, token, preview(s, input, intent, token));
                } catch (RuntimeException error) {
                    if (token.equals(redis.opsForValue().get(lock))) lease.revoke(owner, sid);
                    throw error;
                }
            }
            var privateCards = new HashMap<String, List<Card>>();
            if (!s.assistantV2 && Set.of("WALLET", "ORDERS").contains(intent.name())) {
                // 只取用户本轮明确请求的本人数据，保留原交易域的可见范围与过滤规则。
                var tmp = JSON.fromJson(JSON.toJson(s), State.class);
                var summary = Dialogue.respond(tmp, turn, text, intent, tools);
                privateCards.put(intent.name(), summary.cards());
            }
            BusinessTools snapshot = tools.snapshot();
            var taskState = s;
            Runnable job =
                    () -> {
                        Reply result=null;
                        if (taskState.assistantV2 && diagnostics!=null) traces.put(token,new Trace(intent.name()));
                        try (var background = runtime.bind(policy)) {
                            running.put(token,Thread.currentThread());
                            if (!token.equals(redis.opsForValue().get(lock))) return;
                            if (taskState.assistantV2 && "HELP".equals(intent.name())) {
                                String guidance = TradeTurn.guidance(taskState,text);
                                if (guidance!=null) {
                                    if (guidance.startsWith("可以不授权位置")) {
                                        taskState.longitude=taskState.latitude=null;
                                        taskState.originLabel=taskState.travelMode=null;
                                        taskState.walkMinutes=0;
                                    }
                                    result = save(taskState,token,new Reply(guidance,List.of(),++taskState.version,null)
                                            .finish(turn,true,false));
                                    return;
                                }
                            }
                            if (taskState.assistantV2 && transaction) {
                                events(sid,turn,token).stage("SEARCH",JSON.toJson(new Work(token,fingerprint,"SEARCH",started)));
                                result=runProposal(taskState,input,intent,token,snapshot,false);
                                return;
                            }
                            if (taskState.assistantV2 && Set.of("WALLET","ORDERS").contains(intent.name())) {
                                // 个人记录由业务域过滤并直接返回，空券包和空订单也不交给模型改写。
                                long startedQuery = System.nanoTime();
                                Reply query = Dialogue.respond(taskState,turn,text,intent,snapshot);
                                Trace audit = traces.get(token);
                                if (audit!=null) audit.add(new ShoppingAgent.ToolTrace(
                                        "WALLET".equals(intent.name()) ? "listMyVouchers" : "listMyOrders",
                                        TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-startedQuery),true));
                                result = save(taskState,token,query.finish(turn,true,false));
                                return;
                            }
                            result=execute(
                                    taskState,
                                    input,
                                    snapshot,
                                    privateCards,
                                    token,
                                    fingerprint,
                                    started);
                        } catch (RuntimeException failed) {
                            if (!Thread.currentThread().isInterrupted() && token.equals(redis.opsForValue().get(lock))) {
                                log.warn("[助手] 后台轮次终止，原因={}", failed.getClass().getSimpleName());
                                failTurn(taskState,turn,token);
                            }
                        } finally {
                            running.remove(token);
                            credentials.remove(token);
                            boolean cancelled=Thread.interrupted();
                            capacity.release();
                            try { redis.execute(RELEASE, List.of(lock), token); }
                            finally { finishTrace(token,started,policy.revision(),result,taskState,cancelled); }
                        }
                    };
            if (s.negotiated) {
                if (!capacity.tryAcquire())
                    throw new BusinessException(429, "VOICE_BUSY", "助手繁忙，请稍后再试");
                Reply waiting = pending(turn, s.version, "PLANNING");
                if (s.turnEvents) waiting = waiting.tracked(s,token,0);
                try {
                    workers.execute(job);
                } catch (RejectedExecutionException ex) {
                    capacity.release();
                    throw stale();
                }
                handedOff = true;
                return waiting;
            }
            return execute(s, input, snapshot, privateCards, token, fingerprint, started);
        } finally {
            if (!handedOff) {
                if (s.turnEvents && token.equals(redis.opsForValue().get(lock))
                        && !Boolean.TRUE.equals(redis.hasKey(root+"reply:"+turn))) {
                    failTurn(s,turn,token);
                }
                credentials.remove(token);
                redis.execute(RELEASE, List.of(lock), token);
            }
        }
    }

    private void failTurn(State s, String turn, String token) {
        if (!s.turnEvents) return;
        var store = events(s.sessionId,turn,token);
        var current = owned(s.sessionId,s.owner);
        var visible = store.prefix(store.length());
        TurnEventStore.restorePrefix(current,visible);
        try {
            var failure = store.finish(current,token,interrupted(current,turn,visible,"FAILED"),true);
            if (s.conversationId != null)
                history.save(current,credentials.get(token),turn,failure.seq(),visible.text(),visible.cards(),"FAILED");
        } catch (RuntimeException ignored) {
            log.warn("[助手] 轮次已终止或无法写入终态");
        }
    }

    private Reply save(State s, String token, Reply result) {
        String base = base(s.sessionId);
        if (s.turnEvents) {
            var store = events(s.sessionId, result.turnId(), token);
            synchronized (admission[s.sessionId.hashCode() & 63]) {
                if (!token.equals(redis.opsForValue().get(base+"busy"))) throw stale();
                if (s.conversationId != null) {
                    String bearer = credentials.get(token);
                    history.check(s,bearer);
                    try {
                        // 历史使用递增快照位置，同一轮最后一条消息晚于所有已发布的正文。
                        history.save(s,bearer,result.turnId(),store.length()+1,
                                result.caption(),result.cards(),result.status());
                    } catch (RuntimeException unavailable) {
                        if (unavailable instanceof BusinessException error
                                && !"HISTORY_UNAVAILABLE".equals(error.code())) throw error;
                        log.warn("[助手] 临时结果已生成，云端保存未确认");
                        var warnings = new ArrayList<>(result.warnings());
                        warnings.add("本次回答未能确认云端同步，请稍后查看历史。");
                        result = new Reply(result.caption(),result.cards(),result.contextVersion(),
                                result.activeActionId(),result.turnId(),result.status(),result.mode(),
                                result.stage(),result.pollAfterMs(),warnings,result.followUps(),
                                result.evidence(),result.canTrade());
                    }
                }
                return store.finish(s,token,result,true);
            }
        }
        if (!Long.valueOf(1)
                .equals(
                        redis.execute(
                                SAVE,
                                List.of(
                                        base + "busy",
                                        base + "state",
                                        base + "reply:" + result.turnId()),
                                token,
                                JSON.toJson(s),
                                JSON.toJson(result)))) throw stale();
        return result;
    }

    private boolean permitsIntent(AgentPolicy current, String name) {
        return switch (name) {
            case "BUY" -> current.permits("previewPurchase");
            case "CANCEL" -> current.permits("previewCancel");
            case "WALLET" -> current.permits("listMyVouchers");
            case "ORDERS" -> current.permits("listMyOrders");
            case "REVIEWS" -> current.permits("readReviews");
            case "POSTS" -> current.permits("readPosts");
            case "SHOPS" -> current.permits("searchShops");
            case "MORE" -> current.permits("nextPage") && current.permits("searchShops");
            case "PRODUCTS" -> current.permits("listProducts");
            case "COMPARE" -> current.permits("listProducts") && current.permits("compareProducts");
            default -> true;
        };
    }

    private Reply basic(State s, Input input, BusinessTools business) {
        var intent = Dialogue.fallback(input.text());
        String notice = "AI 暂不可用，已切换到基础查询。";
        if (Set.of("BUY", "CANCEL").contains(intent.name())) {
            return new Reply(notice + "请在业务页面操作，助手未提交交易。", List.of(), ++s.version, null)
                    .finish(input.turnId(), false, false);
        }
        if (!permitsIntent(runtime.current(), intent.name()))
            return new Reply(notice + "这项查询暂未开启，请在对应页面查看。", List.of(), ++s.version, null)
                    .finish(input.turnId(), false, false);
        if (Constraints.weather(input.text())) notice += "未获取实时天气。";
        if (Constraints.routing(input.text())) notice += "未查询实际路线。";
        var reply = Dialogue.respond(s, input.turnId(), input.text(), intent, business);
        String caption = reply.caption().replace("选好套餐可以说“买第一个”。", "请在套餐页查看详情。");
        return new Reply(notice + caption, reply.cards(), s.version, null)
                .finish(input.turnId(), false, false);
    }

    /** 有明确的业务动词且模型选中对应预览工具时，才交由原规则校验对象、数量和价格。 */
    private Reply preview(State s, Input input, Intent intent, String token) {
        boolean buy = "BUY".equals(intent.name());
        String tool = buy ? "previewPurchase" : "previewCancel";
        if (s.clarifyBudget
                || Constraints.has(input.text(), "换一家|换一批|另外|人均|总共|预算|改个|不要(?!辣)|别买|别取消|不想|先不")) {
            return new Reply("请先明确本次选择的套餐或订单。", List.of(), ++s.version, null)
                    .finish(input.turnId(), false, false);
        }
        boolean proposal;
        try {
            var request =
                    model.complete(
                            false,
                            List.of(
                                    Message.text(
                                            "system",
                                            TRADE_DECISION),
                                    Message.text("user", Constraints.clean(input.text()))),
                            Set.of(tool),
                            System.nanoTime() + 8_000_000_000L);
            proposal =
                    request.calls().size() == 1
                            && tool.equals(request.calls().getFirst().name())
                            && request.calls().getFirst().args().isEmpty();
        } catch (RuntimeException failed) {
            if (!token.equals(redis.opsForValue().get(base(s.sessionId)+"busy"))) throw stale();
            lease.revoke(Long.parseLong(s.owner),s.sessionId);
            return basic(s, input, tools);
        }
        if (!proposal)
            return new Reply("尚未提交，请明确要买的套餐或取消的待支付订单。", List.of(), ++s.version, null)
                    .finish(input.turnId(), true, false);
        // 出卡前再次核对当前角色、模型资格和运行策略。
        if (!model.mayRenew()) {
            lease.revoke(Long.parseLong(s.owner),s.sessionId);
            return basic(s, input, tools);
        }
        if (!token.equals(redis.opsForValue().get(base(s.sessionId) + "busy"))
                || !runtime.policy().permits(tool) || !runtime.policy().stamp().equals(s.policyStamp)
                || !model.available(Feature.PLUS)
                || !lease.publish(Long.parseLong(s.owner), s.sessionId, s.version + 1, s.policyStamp))
            return basic(s, input, tools);
        Reply reply = Dialogue.respond(s, input.turnId(), input.text(), intent, tools);
        if (reply.activeActionId() == null) lease.revoke(Long.parseLong(s.owner), s.sessionId);
        return reply.finish(input.turnId(), true, reply.activeActionId() != null);
    }

    /** V2 的原生工具只产生提议。解析对象与核价均在服务端完成，确认接口不对模型开放。 */
    private Reply propose(State s, Input input, Intent intent, String token, BusinessTools snapshot, boolean decided) {
        String text = input.text().trim();
        String tool = "BUY".equals(intent.name()) ? "previewPurchase" : "previewCancel";
        long user = Long.parseLong(s.owner);
        var policy = runtime.policy();
        if (!TradeTurn.eligible(text) || s.clarifyBudget || !policy.permits(tool)
                || !policy.permits("BUY".equals(intent.name()) ? "listProducts" : "listMyOrders"))
            return new Reply("需要先明确选择和预算，暂未生成确认卡。",List.of(),++s.version,null)
                    .finish(input.turnId(),true,false);
        if (!decided && !TradeTurn.continuation(s,text,intent)) {
            var context = "已选套餐=" + (s.productId!=null) + "，已选订单=" + (s.orderId!=null)
                    + "，已展示类型=" + s.last.stream().map(Card::kind).limit(10).toList()
                    + "，上轮待补充=" + (s.question==null ? "无" : s.question.slot());
            var step = model.complete(false,List.of(Message.text("system",
                    TRADE_DECISION),
                    Message.text("user",context+"。本轮原话："+Constraints.clean(text))),Set.of(tool),
                    System.nanoTime()+8_000_000_000L);
            if (step.calls().size()!=1 || !tool.equals(step.calls().getFirst().name())
                    || !step.calls().getFirst().args().isEmpty())
                return new Reply("你是想买套餐，还是查看已有订单？尚未提交交易。",List.of(),++s.version,null)
                        .finish(input.turnId(),true,false);
        }
        if (!token.equals(redis.opsForValue().get(base(s.sessionId)+"busy")) || runtime.current()!=policy) throw stale();
        Reply clarification = TradeTurn.resolve(s,text,intent,snapshot,input.turnId());
        if (clarification!=null) return clarification.finish(input.turnId(),true,false);
        if (!model.mayRenew() || !model.available(Feature.PLUS)) return basic(s,input,snapshot);
        synchronized (admission[s.sessionId.hashCode() & 63]) {
            if (!token.equals(redis.opsForValue().get(base(s.sessionId)+"busy"))
                    || runtime.current()!=policy || !policy.stamp().equals(s.policyStamp)) throw stale();
            if (!lease.publish(user,s.sessionId,s.version+1,s.policyStamp)) return basic(s,input,snapshot);
        }
        boolean buy = "BUY".equals(intent.name());
        var cards = snapshot.trade(new TradeRequest(s.sessionId,input.turnId(),s.version+1,intent.name(),
                s.shopId,buy?s.productId:s.orderId,buy?intent.quantity():1,null));
        if (cards.size()!=1 || cards.getFirst().actionId()==null) throw new IllegalStateException("quote unavailable");
        if (!token.equals(redis.opsForValue().get(base(s.sessionId)+"busy")) || runtime.current()!=policy) throw stale();
        s.pending = cards.getFirst().actionId();
        return new Reply(buy ? "已核价，请核对套餐、份数和实付金额。点击确认后才会下单。" : "请核对这笔待付款订单。点击确认后才会取消。",
                cards,++s.version,s.pending).finish(input.turnId(),true,true);
    }

    /** 只接受交易服务明确返回的业务码，绝不将上游异常正文转发给用户。 */
    static String proposalError(RuntimeException failure) {
        if (failure instanceof BusinessException business) return business.code();
        if (failure instanceof feign.FeignException upstream
                && (upstream.status()==409 || upstream.status()==404) && upstream.content()!=null && upstream.content().length<=8192) {
            try {
                return com.google.gson.JsonParser.parseString(upstream.contentUTF8())
                        .getAsJsonObject().get("code").getAsString();
            } catch (RuntimeException malformed) {
                return "";
            }
        }
        return "";
    }

    private Reply runProposal(State s, Input input, Intent intent, String token, BusinessTools snapshot, boolean decided) {
        Reply result;
        long start=System.nanoTime();
        Trace trace=traces.get(token);
        if (trace!=null) trace.goal=intent.name();
        try {
            result=propose(s,input,intent,token,snapshot,decided);
        } catch (RuntimeException failed) {
            synchronized (admission[s.sessionId.hashCode() & 63]) {
                if (!token.equals(redis.opsForValue().get(base(s.sessionId)+"busy"))) throw stale();
                lease.revoke(Long.parseLong(s.owner),s.sessionId);
            }
            s.pending=null;
            s.question=null;
            String error = proposalError(failed);
            String notice = switch (Objects.toString(error,"")) {
                case "VOUCHER_PRODUCT_NOT_FOUND" -> "这款套餐暂不可购，请刷新套餐后重新选择。";
                case "VOUCHER_PURCHASE_LIMIT_REACHED" -> "这次申请的份数超过可购数量，可能受到库存或个人限购影响。";
                case "ORDER_STATUS_CONFLICT" -> "当前只能取消自己的待付款订单，请刷新订单状态。";
                case "VOICE_STALE","INVALID_ACTION" -> "选择已过期，请重新选择当前卡片。";
                default -> "暂时无法核实这次请求，请重试或到业务页查看。";
            };
            if ("VOUCHER_PURCHASE_LIMIT_REACHED".equals(error) && "BUY".equals(intent.name())
                    && intent.quantity()>1 && s.productId!=null) {
                s.question = new TradeTurn.Question("BUY","QUANTITY",0,List.of(),++s.version);
                result = new Reply(notice+"没有下单。要改为几份重新核价？", List.of(),s.version,null,null,
                        "COMPLETED","AI",null,null,List.of(),List.of("1份"),List.of(),false)
                        .finish(input.turnId(),true,false);
            } else {
                boolean known = Set.of("VOUCHER_PRODUCT_NOT_FOUND","VOUCHER_PURCHASE_LIMIT_REACHED",
                        "ORDER_STATUS_CONFLICT","VOICE_STALE","INVALID_ACTION").contains(Objects.toString(error,""));
                result = new Reply(notice+"没有提交交易。",List.of(),++s.version,null).finish(input.turnId(),known,false);
            }
        }
        if (trace!=null) trace.add(new ShoppingAgent.ToolTrace(
                "BUY".equals(intent.name())?"previewPurchase":"previewCancel",
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start),result.canTrade() || s.question!=null));
        return save(s,token,result);
    }

    private Reply execute(
            State s,
            Input input,
            BusinessTools snapshot,
            Map<String, List<Card>> personal,
            String token,
            String fingerprint,
            long started) {
        String base = base(s.sessionId);
        String turn = input.turnId();
        long deadline = System.nanoTime() + (s.negotiated ? 25_000_000_000L : 9_000_000_000L);
        var original = JSON.fromJson(JSON.toJson(s), State.class);
        var who = snapshot.bearer();
        Map<String, String> preferences = Map.of();
        boolean learning = false;
        var policy = runtime.policy();
        if (input.routeSourceTurnId() == null && !ShoppingAgent.simple(input.text()) && policy.permits("readPreferences")) {
            try {
                var values = memory.read(who, policy.config().memory().retentionDays());
                if (values != null && !values.containsKey("__disabled")) {
                    preferences = Map.copyOf(values);
                    learning = policy.config().memory().learningEnabled();
                }
            } catch (RuntimeException failed) {
                log.warn("[助手] 偏好暂不可用，按本轮需求查询");
            }
        }
        var agent =
                new ShoppingAgent(
                        model,
                        snapshot,
                        s,
                        input.text(),
                        preferences,
                        personal,
                        deadline,
                        stage -> {
                            if (!token.equals(redis.opsForValue().get(base + "busy"))
                                    || !Boolean.TRUE.equals(redis.hasKey(base + "state")))
                                throw stale();
                            if (s.turnEvents) {
                                events(s.sessionId,turn,token).stage(stage,
                                        JSON.toJson(new Work(token,fingerprint,stage,started)));
                                return;
                            }
                            redis.opsForValue()
                                    .set(
                                            base + "work:" + turn,
                                            JSON.toJson(
                                                    new Work(token, fingerprint, stage, started)),
                                            Duration.ofMinutes(11));
                        });
        if (s.turnEvents) {
            var store = events(s.sessionId,turn,token);
            var ordinal = new java.util.concurrent.atomic.AtomicInteger();
            agent.streamTo((caption,card) -> {
                try {
                    if (policy != runtime.policy()) throw new CancellationException();
                    if (s.conversationId != null) history.check(s,credentials.get(token));
                    if (ordinal.get()==0)
                        redis.opsForValue().set(base+"filters:"+token,JSON.toJson(Filters.from(s)),Duration.ofMinutes(10));
                    store.publish(caption,card,ordinal.incrementAndGet());
                    if (s.conversationId != null) {
                        var visible = store.prefix(store.length());
                        history.save(s,credentials.get(token),turn,visible.seq(),
                                visible.text(),visible.cards(),"GENERATING");
                    }
                } catch (RuntimeException unavailable) {
                    throw new CancellationException("publication rejected");
                }
            });
        }
        Reply reply;
        try {
            if (policy != runtime.policy() || !policy.config().enabled()) throw stale();
            Trace trace=traces.get(token);
            if (trace!=null) agent.trace(trace::add);
            agent.configure(policy, () -> runtime.policy() == policy);
            if (input.routeSourceTurnId() == null) {
                if (s.assistantV2 && personal.isEmpty() && TradeTurn.eligible(input.text())
                        && Set.of("HELP","PRODUCTS").contains(Dialogue.fallback(input.text()).name())
                        && !Constraints.has(input.text(),"有哪些|什么套餐|看看|看下|看一看|有啥|优惠|推荐|价格|怎么买|想了解|介绍")
                        && !input.text().matches("[0-9一二两三四五六七八九十好嗯行的。！! ]+")) {
                    var previews = new HashSet<>(Set.of("previewPurchase","previewCancel"));
                    previews.removeIf(name -> !policy.permits(name));
                    agent.offerPreviews(previews);
                }
                reply = agent.ask(model.available(Feature.FLASH)).finish(turn, true, false);
                if (agent.proposal()!=null) {
                    var parsed = Dialogue.fallback(input.text());
                    var goal = new Intent("previewPurchase".equals(agent.proposal())?"BUY":"CANCEL",
                            null,parsed.index(),parsed.quantity(),1,0,0,null);
                    return runProposal(original,input,goal,token,snapshot,true);
                }
            } else {
                var stream = events(s.sessionId,turn,token);
                reply = agent.supplementRoutes(cards -> {
                    if (policy != runtime.policy()) throw stale();
                    if (s.conversationId != null) history.check(s,credentials.get(token));
                    stream.publishRoutes(input.routeSourceTurnId(),cards);
                }).finish(turn,true,false);
                if (policy != runtime.policy()) throw stale();
                if (s.conversationId != null) history.check(s,credentials.get(token));
                stream.publish(reply.caption(),null,1);
            }
            if (policy != runtime.policy()) throw stale();
        } catch (RuntimeException failure) {
            if (!token.equals(redis.opsForValue().get(base + "busy"))
                    || !Boolean.TRUE.equals(redis.hasKey(base + "state"))) throw stale();
            if (s.turnEvents) {
                var store = events(s.sessionId,turn,token);
                var prefix = store.prefix(store.length());
                if (input.routeSourceTurnId() != null || !prefix.text().isEmpty() || failure instanceof CancellationException) {
                    TurnEventStore.restorePrefix(original,prefix);
                    return save(original,token,interrupted(original,turn,prefix,"FAILED"));
                }
            }
            // 仅记录代码位置和受控错误分类，不能把模型正文、请求参数或下游凭证写到日志。
            String cause = switch (Objects.toString(failure.getMessage(), "")) {
                case "tool budget" -> "TOOL_LIMIT";
                case "turn expired" -> "TURN_EXPIRED";
                case "missing requested evidence" -> "MISSING_EVIDENCE";
                case "configuration changed", "model disabled", "tool disabled" -> "POLICY";
                case "quota denied", "quota unavailable", "text budget disabled" -> "QUOTA";
                default -> failure.getClass().getSimpleName();
            };
            var frame = Arrays.stream(failure.getStackTrace())
                    .filter(f -> f.getClassName().startsWith("com.roamly.voice."))
                    .findFirst().orElse(null);
            log.warn("[助手] 基础查询，原因={}，位置={}", cause, frame);
            lease.revoke(Long.parseLong(s.owner), s.sessionId);
            if (policy == runtime.policy() && !personal.isEmpty()) {
                List<Card> cards = personal.values().iterator().next();
                original.last = cards;
                if (personal.containsKey("ORDERS")) original.orders = cards;
                reply =
                        new Reply("AI 暂不可用，已切换到基础查询。", cards, ++original.version, null)
                                .finish(turn, false, false);
            } else reply = basic(original, input, snapshot);
            return save(original, token, reply);
        }
        var saved = save(s, token, reply);
        String expression = input.text().trim();
        if (learning
                && model.available(Feature.FLASH)
                && expression.length() <= 40
                && expression.matches("我(喜欢|不吃|爱吃|不喜欢|常吃|通常人均).{1,25}[。！]?")
                && !Constraints.has(expression, "朋友|别人|家人|今天|这次|同事|今晚|暂时|明天|假如|如果|以前|不再|[？?]")
                && capacity.tryAcquire()) {
            workers.execute(
                    () -> {
                        try (var background = runtime.bind(policy)) {
                            if (runtime.policy() == policy && policy.config().memory().learningEnabled()
                                    && current(s,token)) {
                                var extracted =
                                        model.complete(
                                                true,
                                                List.of(
                                                        Message.text(
                                                                "system",
                                                                "只提取本人明确、长期的饮食或消费偏好。逐字返回本人陈述，临时或不确定返回空。"),
                                                        Message.text(
                                                                "user",
                                                                Constraints.clean(expression))),
                                                Set.of(),
                                                System.nanoTime() + 5_000_000_000L);
                                String value = extracted.text().trim().replaceAll("[。！]$", "");
                                if (value.isBlank()
                                        || !expression.replaceAll("[。！]$", "").equals(value))
                                    return;
                                if (runtime.policy() == policy && current(s,token))
                                    memory.express(who, s.sessionId + ":" + turn, value, started);
                            }
                        } catch (RuntimeException failed) {
                            log.warn("[助手] 本轮未写入偏好");
                        } finally {
                            capacity.release();
                        }
                    });
        }
        return saved;
    }

    private boolean current(State state,String token) {
        String base = base(state.sessionId);
        return !state.turnEvents || (token.equals(redis.opsForValue().get(base+"latest"))
                && Boolean.TRUE.equals(redis.hasKey(base+"state")));
    }

    private record CompareTask(long version,long policy,long expires,DurableComparison.Input input,
            String status,Map<String,DurableComparison.Result> results) {}
    private static final DefaultRedisScript<Long> SAVE_COMPARE = new DefaultRedisScript<>("""
            if redis.call('get',KEYS[1])~=ARGV[1] then return 0 end
            if (redis.call('get',KEYS[2]) or '')~=ARGV[2] then return 0 end
            redis.call('set',KEYS[2],ARGV[3],'PXAT',ARGV[4])
            if KEYS[3] then redis.call('zadd',KEYS[3],ARGV[5],ARGV[6]) end
            return 1
            """, Long.class);
    private final Set<String> comparing = ConcurrentHashMap.newKeySet();

    /** 按会话与来源版本幂等创建。只处理服务器刚展示的公开套餐，无位置、交易或用户记忆。 */
    public Map<String,Object> comparison(String sid,String turn,String operation) {
        var s=owned(sid,user());
        if (!turn.matches("[A-Za-z0-9_-]{1,64}")) throw stale();
        if (s.conversationId!=null) history.check(s,tools.bearer());
        String root=base(sid), key=root+"compare:"+turn;
        String original=redis.opsForValue().get(root+"state");
        if (original==null || JSON.fromJson(original,State.class).version!=s.version) throw stale();
        String raw=redis.opsForValue().get(key);
        if (raw==null && operation.equals("start")) {
            var source=lookup(s,turn,null);
            var policy=runtime.current();
            if (!s.turnEvents || s.pending!=null || source==null || !"COMPLETED".equals(source.status())
                    || !"AI".equals(source.mode()) || !source.cards().equals(s.last) || s.last.size()<2
                    || s.last.size()>20 || !policy.config().enabled() || !policy.permits("compareProducts")
                    || !policy.stamp().equals(s.policyStamp) || Boolean.TRUE.equals(redis.hasKey(root+"busy"))) throw stale();
            limit("compare:"+s.owner,10);
            var facts=new ArrayList<DurableComparison.Fact>();
            for(var card:s.last) {
                if (!"PRODUCT".equals(card.kind()) || card.actionId()!=null) throw stale();
                facts.add(new DurableComparison.Fact(facts.size()+1,card.payAmount(),card.minPeople(),card.maxPeople(),
                        policy.permits("planRoute")?card.routeSeconds():null,card.travelMode()));
            }
            var task=new CompareTask(s.version,policy.revision(),System.currentTimeMillis()+600000,
                    new DurableComparison.Input(facts,s.people),"RUNNING",Map.of());
            redis.opsForSet().add(root+"history-turns",turn);
            redis.expire(root+"history-turns",TTL);
            redis.execute(SAVE_COMPARE,List.of(root+"state",key,prefix()+"comparison-ready"),original,"",
                    JSON.toJson(task),Long.toString(task.expires()),Long.toString(System.currentTimeMillis()),sid+"/"+turn);
            raw=redis.opsForValue().get(key);
        }
        if (raw==null) throw stale();
        var task=JSON.fromJson(raw,CompareTask.class);
        if (task.version()!=s.version || task.expires()<=System.currentTimeMillis()) throw stale();
        if (operation.equals("cancel") && task.status().equals("RUNNING")) {
            var stopped=new CompareTask(task.version(),task.policy(),task.expires(),null,"CANCELLED",Map.of());
            if (!Long.valueOf(1).equals(redis.execute(SAVE_COMPARE,List.of(root+"state",key),original,raw,
                    JSON.toJson(stopped),Long.toString(task.expires())))) return comparison(sid,turn,"read");
            task=stopped;
        }
        if (task.policy()!=runtime.current().revision()) throw stale();
        if ("RUNNING".equals(task.status())) launchComparison(sid+"/"+turn);
        var rows=new ArrayList<String>();
        for (var role:List.of("price","travel"))
            if (task.results().containsKey(role)) rows.add(task.results().get(role).summary());
        return Map.of("turnId",turn,"status",task.status(),"summaries",rows);
    }

    /** 重启后接续未完成角色。任务不包含需要重放的付费请求或业务写入。 */
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay=2500,initialDelay=10000)
    public void recoverComparisons() {
        if (!enabled) return;
        var due=redis.opsForZSet().rangeByScore(prefix()+"comparison-ready",0,System.currentTimeMillis(),0,12);
        if (due!=null) due.forEach(this::launchComparison);
    }

    private void launchComparison(String entry) {
        if (comparing.size()>=4 || !comparing.add(entry)) return;
        workers.execute(()->{
            try {
                if (entry.matches("[a-f0-9-]{36}/[A-Za-z0-9_-]{1,64}") && !advanceComparison(entry)) return;
                redis.opsForZSet().remove(prefix()+"comparison-ready",entry);
            } catch(RuntimeException ex) {
                log.warn("[助手比较] 角色暂未完成，原因={}",ex.getClass().getSimpleName());
                redis.opsForZSet().add(prefix()+"comparison-ready",entry,System.currentTimeMillis()+10000);
            } finally { comparing.remove(entry); }
        });
    }

    private boolean advanceComparison(String entry) {
        String root=base(entry.substring(0,36)),key=root+"compare:"+entry.substring(37);
        for (String role:List.of("price","travel")) {
            var original=redis.opsForValue().get(root+"state");
            var raw=redis.opsForValue().get(key);
            if (original==null || raw==null) return true;
            var task=JSON.fromJson(raw,CompareTask.class);
            var state=JSON.fromJson(original,State.class);
            if (!"RUNNING".equals(task.status()) || task.expires()<=System.currentTimeMillis()
                    || state.version!=task.version()) return true;
            var policy=runtime.current();
            if(policy.revision()==0) return false;
            if(policy.revision()!=task.policy() || !policy.permits("compareProducts")
                    || !policy.stamp().equals(state.policyStamp)) return true;
            if (task.results().containsKey(role)) continue;
            var results=new TreeMap<>(task.results());
            results.put(role,DurableComparison.run(role,task.input(),null));
            var next=new CompareTask(task.version(),task.policy(),task.expires(),task.input(),
                    results.size()==2?"COMPLETED":"RUNNING",results);
            if (policy!=runtime.current() || !Long.valueOf(1).equals(redis.execute(SAVE_COMPARE,List.of(root+"state",key),
                    original,raw,JSON.toJson(next),Long.toString(task.expires())))) return false;
        }
        return true;
    }

    /** 主动退出撤销未提交提议；在途的查询无法在失效会话上发布结果。 */
    public void close(String sid) {
        String uid = user();
        var s = owned(sid, uid);
        lease.revoke(Long.parseLong(uid), sid);
        redis.delete(base(sid) + "state");
        var turns=redis.opsForSet().members(base(sid)+"history-turns");
        if(turns!=null) for(var turn:turns) redis.delete(base(sid)+"compare:"+turn);
        String token = redis.opsForValue().get(base(sid)+"busy");
        if (token != null) signalStop(token);
        if (s.pending != null)
            tools.trade(
                    new TradeRequest(sid, "close", s.version + 1, "DISMISS", null, null, 0, null));
    }
}
