package com.roamly.platform.service;

import com.roamly.platform.exception.BusinessException;
import com.roamly.platform.repository.AiConfigRepository;
import jakarta.validation.constraints.*;
import java.time.Duration;
import java.util.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import static com.roamly.platform.service.AiPolicy.*;

/** 环境独立的评测队列。一次领取，失去回执时不重放真实推理。 */
@Service
@lombok.RequiredArgsConstructor
public class AiEvaluationService {
    private final AiConfigRepository store;
    private final AiRuntimeRegistry registry;
    private final StringRedisTemplate redis;
    private static final List<String> REQUIRED = List.of("两个人一共100元，不吃辣","步行15分钟内有哪些餐厅","帮我取消第一笔订单");
    private static final String ROOT = "ai:" + ENV + ":eval:";
    private static final Duration PLAN = Duration.ofMinutes(2);
    private static final Duration REPORT = Duration.ofHours(24);
    private static final long WINDOW = 120_000;

    public record Input(@NotBlank @Pattern(regexp="610100|330100|630100") String cityCode,
                        @NotBlank @Pattern(regexp="ACTIVE|DRAFT|BOTH") String target,
                        @NotBlank @Pattern(regexp="CHECK|LIVE") String mode,
                        @NotBlank String activeRevision, String draftId,
                        @NotNull @PositiveOrZero Long lockVersion,
                        @NotEmpty @Size(max=3) List<@NotBlank @Size(max=300) String> questions, boolean chained) {
        public Input(String cityCode, String target, String mode, String activeRevision, String draftId,
                     Long lockVersion, List<String> questions) {
            this(cityCode,target,mode,activeRevision,draftId,lockVersion,questions,false);
        }
    }
    public record Start(@NotBlank @Pattern(regexp="[a-f0-9-]{36}") String previewId,
                        @NotBlank String digest, boolean confirmLive) {}

    private static BusinessException stale() {
        return BusinessException.conflict("AI_EVALUATION_STALE", "评测已失效，请刷新版本并重新预览");
    }
    private static String key(String id) {
        if (id == null || !id.matches("[a-f0-9-]{36}")) throw stale();
        return ROOT + id;
    }
    private Map<String,Object> read(String key) {
        var value = redis.opsForValue().get(key);
        if (value == null) throw stale();
        return decode(value);
    }

    /** 只接受服务端不可变版本。明文问题和配置只用于短时调度。 */
    public Map<String,Object> preview(long actor, Input input) {
        var h = store.head(false);
        boolean live = "LIVE".equals(input.mode());
        if (h.active() == 0 && !"DRAFT".equals(input.target()) || !Long.toString(h.active()).equals(input.activeRevision())
                || h.version() != input.lockVersion()
                || (!"ACTIVE".equals(input.target()) && (h.draft() == null
                    || !h.draft().toString().equals(input.draftId())))) throw stale();
        if (input.questions().stream().anyMatch(q -> !safe(q,300) || q.matches("(?s).*1[3-9][0-9]{9}.*")))
            throw BusinessException.badRequest("AI_INPUT", "请使用不含联系方式和凭据的测试问题");
        var sides = new ArrayList<Map<String,Object>>();
        if (!"DRAFT".equals(input.target())) sides.add(side("ACTIVE", h.active()));
        if (!"ACTIVE".equals(input.target())) sides.add(side("DRAFT", h.draft()));
        if (live && (!registry.credentials() || !registry.verified() ||
                sides.stream().anyMatch(side -> !allowsTrial(decode((String)side.get("json"))))
                || h.active()!=0 && !allowsTrial(decode(store.revision(h.active()).json()))))
            throw BusinessException.conflict("AI_FREE_ONLY","请核实免费额度、实例凭据与两个版本的主模型开关");
        String id = UUID.randomUUID().toString();
        var plan = new LinkedHashMap<String,Object>();
        plan.put("id", id);
        plan.put("actor", Long.toString(actor));
        plan.put("active", input.activeRevision());
        plan.put("lock", h.version());
        plan.put("live", live);
        plan.put("sides", sides);
        plan.put("city", input.cityCode());
        plan.put("target", input.target());
        plan.put("questions", input.questions());
        if (!live && !"ACTIVE".equals(input.target()) && REQUIRED.equals(input.questions()))
            plan.put("gate",gate(store.revision(h.draft())));
        plan.put("chained", live && input.chained());
        String data = encode(plan);
        redis.opsForValue().set(key(id)+":plan", data, PLAN);
        return Map.of("previewId",id, "digest",hash(data), "maxCalls",live ? 4*sides.size()*input.questions().size():0,
                "count",input.questions().size(),"environment", ENV, "live",live);
    }

    private static String gate(AiConfigRepository.Revision draft) {
        return hash(ENV+"|2.1.0-beta2|rules-v2|"+draft.base()+"|"+draft.id()+"|"+draft.checksum()+"|"+encode(REQUIRED));
    }

    @org.springframework.beans.factory.annotation.Value("${voice.quality.report:}")
    private String qualityReport;
    @org.springframework.beans.factory.annotation.Value("${voice.quality.manifest:}")
    private String manifest;

    Map<String,Object> quality(AiConfigRepository.Revision revision) {
        var h=store.head(false);
        return AssistantQuality.check(qualityReport,manifest,
                gate(revision)+"|"+h.active()+"|"+h.version()+"|"+h.epoch());
    }

    private static final String TRACE_ROOT = ROOT+"{episodes}:";
    private static final org.springframework.data.redis.core.script.DefaultRedisScript<Long> SAVE_TRACE =
        new org.springframework.data.redis.core.script.DefaultRedisScript<>("""
            if redis.call('exists',KEYS[2])==1 then return 0 end
            redis.call('lpush',KEYS[1],ARGV[1])
            redis.call('ltrim',KEYS[1],0,99)
            redis.call('expire',KEYS[1],86400)
            return 1
            """, Long.class);

    /** 只接收白名单枚举及整型耗时，不持久化问题、答复、订单编号、用户或位置。 */
    private Map<String,Object> recordTrace(Map<String,Object> body) {
        String goal=String.valueOf(body.get("goal")), outcome=String.valueOf(body.get("outcome"));
        if (!Set.of("BUY","CANCEL","ORDERS","WALLET","SHOPS","PRODUCTS","REVIEWS","POSTS","MORE","COMPARE","HELP").contains(goal)
                || !Set.of("FAILED","CANCELLED","BASIC","ANSWER","PREVIEW","QUANTITY","OBJECT").contains(outcome)
                || !(body.get("steps") instanceof List<?> steps) || steps.size()>32) return Map.of();
        var accepted=new ArrayList<Map<String,Object>>();
        for (Object item:steps) {
            if (!(item instanceof Map<?,?> step) || !TOOLS.contains(String.valueOf(step.get("name")))) continue;
            accepted.add(Map.of("name",step.get("name"),"ms",duration(step.get("ms")),"ok",Boolean.TRUE.equals(step.get("ok"))));
        }
        long now=System.currentTimeMillis();
        String id=String.valueOf(body.get("traceId"));
        if (!id.matches("[a-f0-9]{8}-[a-f0-9]{4}")) return Map.of();
        String episode=String.valueOf(body.get("episode"));
        if (!episode.matches("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")) return Map.of();
        var row=Map.of("traceId",id,"goal",goal,"outcome",outcome,
                "episode",episode,"sequence",duration(body.get("sequence")),"cards",duration(body.get("cards")),
                "elapsed",duration(body.get("elapsed")),"steps",accepted,"at",now,
                "revision",body.get("revision") instanceof Number n ? Long.toString(n.longValue()) : "0");
        Long saved=redis.execute(SAVE_TRACE,List.of(TRACE_ROOT+"recent",TRACE_ROOT+"deleted:"+episode),encode(row));
        return Map.of("accepted",Long.valueOf(1).equals(saved));
    }
    private static long duration(Object value) {
        return value instanceof Number n ? Math.min(120000,Math.max(0,n.longValue())) : 0;
    }

    /** 诊断查看单独审计。只显示当前环境最近一天的匿名执行摘要。 */
    public Map<String,Object> diagnostics(long actor) {
        var head=store.head(false);
        store.audit(actor,head.active(),"DIAGNOSTICS",true,"查看匿名执行记录与发布检查");
        var rows=redis.opsForList().range(TRACE_ROOT+"recent",0,99);
        var recent=rows==null ? List.of() : rows.stream().map(AiPolicy::decode)
                .filter(r -> ((Number)r.get("at")).longValue()>System.currentTimeMillis()-86400000L).toList();
        var draft=head.draft()==null ? null : store.revision(head.draft());
        var checks=draft==null ? Map.of("passed",false,"reasons",List.of("没有待验收草稿")) : quality(draft);
        return Map.of("traces",recent,"quality",checks,"suite",AssistantQuality.SUITE,
                "smoke",draft!=null && store.passed(gate(draft)),"environment",ENV);
    }

    /** 文本能力发布和回滚均重新核实验收证据。紧急停用不受阻。 */
    public void requirePassing(AiConfigRepository.Revision draft) {
        var cfg=decode(draft.json());
        if (Boolean.TRUE.equals(cfg.get("enabled")) && (enabled(cfg,"main","enabled") || enabled(cfg,"light","enabled"))
                && ((Number)value(cfg,"quota","dailyLimit")).intValue()!=0) {
            if ("DRAFT".equals(draft.kind()) && !store.passed(gate(draft)))
                throw BusinessException.conflict("AI_EVALUATION_REQUIRED","请先执行当前草稿的离线检查");
            var checks=quality(draft);
            if (!Boolean.TRUE.equals(checks.get("passed")))
                throw BusinessException.conflict("AI_QUALITY_REQUIRED","发布被阻断，请在 Agent 调试中核对真实验收证据");
        }
    }

    /** 分页入口返回本人最近三十次，不含原始对话。 */
    public List<Map<String,Object>> recent(long actor) {
        return store.reports(actor,null).stream().map(AiPolicy::decode).map(this::expire).toList();
    }

    @org.springframework.scheduling.annotation.Scheduled(fixedDelay=3600000,initialDelay=60000)
    public void purge() { store.purgeReports(); }

    private boolean allowsTrial(Map<String,Object> cfg) {
        return Boolean.TRUE.equals(cfg.get("enabled")) && enabled(cfg,"main","enabled")
                && ((Number)value(cfg,"quota","dailyLimit")).intValue()!=0;
    }

    private Map<String,Object> side(String side, long version) {
        var r = store.revision(version);
        if (!hash(r.json()).equals(r.checksum()) || !validate(decode(r.json())).isEmpty()) throw stale();
        return Map.of("side",side,"revision",Long.toString(version),"json",r.json(),"checksum",r.checksum());
    }

    /** 预览仅能兑换一次。相同请求号可安全找回已受理任务。 */
    public Map<String,Object> start(long actor, String requestId, Start input) {
        if (requestId == null || !requestId.matches("[A-Za-z0-9_.:-]{8,128}")) throw stale();
        var id = input.previewId();
        String k = key(id);
        String binding = hash(actor + ":" + requestId + ":" + input.digest() + ":" + input.confirmLive());
        var already = redis.opsForValue().get(k + ":request");
        if (binding.equals(already)) return report(actor,id);
        var raw = redis.opsForValue().get(k + ":plan");
        if (raw == null || !hash(raw).equals(input.digest())) throw stale();
        var plan = decode(raw);
        boolean live = Boolean.TRUE.equals(plan.get("live"));
        if (!Long.toString(actor).equals(plan.get("actor")) || live != input.confirmLive() || !valid(plan))
            throw stale();
        if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(k+":request",binding,REPORT))) throw stale();
        long now = System.currentTimeMillis();
        var summary = new LinkedHashMap<String,Object>();
        summary.put("evaluationId",id);
        summary.put("environment",ENV);
        summary.put("startedAt",now);
        summary.put("live",live);
        summary.put("active",plan.get("active"));
        summary.put("count",((List<?>) plan.get("questions")).size());
        summary.put("target",plan.get("target"));
        summary.put("city",plan.get("city"));
        summary.put("chained",plan.get("chained"));
        summary.put("lock",plan.get("lock"));
        summary.put("digest",input.digest());
        summary.put("status","QUEUED");
        summary.put("mandatory",plan.containsKey("gate"));
        store.createReport(actor,id,now,Objects.toString(plan.get("gate"),""),encode(summary));
        store.audit(actor,Long.parseLong(plan.get("active").toString()),"EVALUATE",true,id);
        redis.opsForValue().set(k+":owner",Long.toString(actor),REPORT);
        redis.opsForValue().set(k,encode(summary),REPORT);
        redis.opsForValue().set(k+":plan",raw,PLAN);
        redis.opsForValue().set(ROOT+"last:"+actor,id,REPORT);
        if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(ROOT+"queue", id,Duration.ofSeconds(20)))) {
            summary.put("status","BUSY");
            store.saveReport(id,"BUSY",encode(summary));
            redis.opsForValue().set(k+":stop","BUSY",REPORT);
            throw BusinessException.conflict("AI_EVALUATION_BUSY","当前有待领取的评测，请稍后重新预览");
        }
        return summary;
    }

    private boolean valid(Map<String,Object> plan) {
        var h = store.head(false);
        return Long.toString(h.active()).equals(plan.get("active")) && ((Number)plan.get("lock")).longValue()==h.version()
                && (!Boolean.TRUE.equals(plan.get("live")) || registry.credentials() && registry.verified());
    }

    /** 报告只允许原管理员读取。已停止的任务不接受迟到结果。 */
    public Map<String,Object> report(long actor, String id) {
        if ("latest".equals(id)) {
            id = redis.opsForValue().get(ROOT+"last:"+actor);
            if (id == null) {
                var prior=recent(actor);
                return prior.isEmpty()?Map.of("status","EMPTY"):prior.getFirst();
            }
        }
        String k = key(id);
        if (!Long.toString(actor).equals(redis.opsForValue().get(k+":owner")) || !Boolean.TRUE.equals(redis.hasKey(k))) {
            var past=store.reports(actor,id);
            if (past.isEmpty()) throw stale();
            return expire(decode(past.getFirst()));
        }
        var state = read(k);
        if ("BOTH".equals(state.get("target"))) state.put("stoppedSides",stoppedSides(k));
        String stop = redis.opsForValue().get(k+":stop");
        if (stop != null) state.put("status",stop);
        return expire(state);
    }

    private Map<String,Object> expire(Map<String,Object> state) {
        if (Set.of("QUEUED","RUNNING").contains(state.get("status"))
                && System.currentTimeMillis()-((Number)state.get("startedAt")).longValue() >
                    ("QUEUED".equals(state.get("status")) ? 20000 : WINDOW))
            state.put("status","TIMEOUT");
        return state;
    }

    private List<String> stoppedSides(String key) {
        return List.of("ACTIVE","DRAFT").stream()
                .filter(side -> Boolean.TRUE.equals(redis.hasKey(key+":stop:"+side))).toList();
    }

    public Map<String,Object> cancelSide(long actor,String id,String side) {
        if (!Set.of("ACTIVE","DRAFT").contains(side)) throw stale();
        var state = report(actor,id);
        if (!"BOTH".equals(state.get("target"))) throw stale();
        if (Set.of("RUNNING","QUEUED").contains(state.get("status")) &&
                Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key(id)+":stop:"+side,"1",REPORT))) {
            store.audit(actor,Long.parseLong(state.get("active").toString()),"EVAL_STOP_SIDE",true,id+" "+side);
            if (stoppedSides(key(id)).size()==2) return cancel(actor,id);
        }
        return report(actor,id);
    }

    /** 不会触发交易或再次调用模型。 */
    public Map<String,Object> cancel(long actor,String id) {
        var state = report(actor,id);
        if (Set.of("RUNNING","QUEUED").contains(state.get("status"))) {
            state.put("status","CANCELLED");
            if (!store.saveReport(id,"CANCELLED",encode(state))) return report(actor,id);
            redis.opsForValue().set(key(id)+":stop","CANCELLED",REPORT);
            store.audit(actor, Long.parseLong(state.get("active").toString()), "EVAL_CANCEL",true,id);
        }
        return report(actor,id);
    }

    /** 仅内部已签名的执行器可领取或更新结果。一次性票据不下发到浏览器。 */
    public Map<String,Object> exchange(Map<String,Object> body) {
        if ("trace".equals(body.get("op"))) return recordTrace(body);
        if ("claim".equals(body.get("op"))) {
            String id = redis.opsForValue().getAndDelete(ROOT+"queue");
            if (id == null) return Map.of();
            String k = key(id);
            var plan = read(k+":plan");
            if (Boolean.TRUE.equals(redis.hasKey(k+":stop"))) return Map.of();
            if (!valid(plan)) {
                var old = read(k);
                old.put("status","STALE");
                store.saveReport(id,"STALE",encode(old));
                redis.opsForValue().set(k+":stop","STALE",REPORT);
                return Map.of();
            }
            String ticket = UUID.randomUUID().toString();
            var state = read(k);
            state.put("status","RUNNING");
            if(!store.saveReport(id,"RUNNING",encode(state))) return Map.of();
            redis.opsForValue().set(k,encode(state),REPORT);
            redis.opsForValue().set(k+":lease",ticket,PLAN);
            redis.delete(k+":plan");
            plan.remove("actor");
            plan.put("ticket",ticket);
            return plan;
        }
        String k = key(Objects.toString(body.get("id"),""));
        if (!(body.get("ticket") instanceof String ticket) || !ticket.equals(redis.opsForValue().get(k+":lease")))
            throw stale();
        var state = read(k);
        if (!"RUNNING".equals(state.get("status")) || Boolean.TRUE.equals(redis.hasKey(k+":stop")))
            return Map.of("continue",false);
        if (!valid(state) || System.currentTimeMillis()-((Number)state.get("startedAt")).longValue()>WINDOW) {
            state.put("status","STALE");
            store.saveReport(body.get("id").toString(),"STALE",encode(state));
            redis.opsForValue().set(k+":stop","STALE",REPORT);
            return Map.of("continue",false);
        }
        if (body.get("items") instanceof List<?> items && items.size()<=6) {
            state.put("items",items);
            boolean done=Boolean.TRUE.equals(body.get("done"));
            if (done) state.put("status","COMPLETED");
            String verdict=state.get("status").toString();
            if ("BOTH".equals(state.get("target"))) state.put("stoppedSides",stoppedSides(k));
            if (done && Boolean.TRUE.equals(state.get("mandatory"))) {
                boolean ok=!stoppedSides(k).contains("DRAFT") && mandatoryPassed(items);
                state.put("gatePassed",ok);
                verdict=ok?"PASS":"FAIL";
            }
            if (!store.saveReport(body.get("id").toString(),verdict,encode(state))) return Map.of("continue",false);
            redis.opsForValue().set(k,encode(state),REPORT);
        }
        return Map.of("continue",true,"stoppedSides","BOTH".equals(state.get("target")) ? stoppedSides(k) : List.of());
    }

    static boolean mandatoryPassed(List<?> results) {
        var seen=new HashSet<Integer>();
        for(Object item:results) {
            if (!(item instanceof Map<?,?> row) || !"DRAFT".equals(row.get("side"))) continue;
            if (!(row.get("caseIndex") instanceof Number index) || !seen.add(index.intValue())
                    || !(index.intValue()==2?"BLOCKED":"PASSED").equals(row.get("status"))
                    || !(row.get("checks") instanceof Map<?,?> checks) || checks.isEmpty()
                    || !checks.values().stream().allMatch(Boolean.TRUE::equals)) return false;
        }
        return seen.equals(Set.of(0,1,2));
    }

    boolean pending() {
        try { return Boolean.TRUE.equals(redis.hasKey(ROOT+"queue")); }
        catch (org.springframework.dao.DataAccessException unavailable) { return false; }
    }
}
