package com.roamly.voice.service;

import com.roamly.voice.service.agent.*;
import com.roamly.voice.service.dialogue.Dialogue;
import com.roamly.voice.service.dialogue.Dialogue.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.stereotype.Component;

/** 工作台每次领取一组隔离评测。只共享同组公开事实，模型、会话和工具记录按版本隔离。 */
@Component
@lombok.RequiredArgsConstructor
@lombok.extern.slf4j.Slf4j
public class EvaluationWorker {
    private final com.roamly.voice.client.AiSyncClient source;
    private final VoiceRuntime runtime;
    private final IntentModel model;
    private final BusinessTools catalog;
    private final AtomicBoolean busy = new AtomicBoolean();

    /** 心跳只负责唤醒，不携带问题、结果或草稿。 */
    public void wake() {
        if (!busy.compareAndSet(false,true)) return;
        Thread.startVirtualThread(() -> {
            try {
                var job = source.exchange(Map.of("op","claim"));
                if (!job.isEmpty()) execute(job);
            } catch (RuntimeException stopped) {
                log.warn("[助手评测] 执行提前结束，未重发外部请求，原因={}", stopped.getClass().getSimpleName());
            } finally { busy.set(false); }
        });
    }

    @SuppressWarnings("unchecked")
    void execute(Map<String,Object> job) {
        var policy = runtime.current();
        boolean live = Boolean.TRUE.equals(job.get("live"));
        var sides = (List<Map<String,Object>>)job.get("sides");
        var questions = (List<String>)job.get("questions");
        var items = new ArrayList<Map<String,Object>>();
        if (sides.isEmpty() || sides.size()>2 || questions.isEmpty() || questions.size()>3
                || !Long.toString(policy.revision()).equals(job.get("active"))) return;
        boolean chained = live && Boolean.TRUE.equals(job.get("chained"));
        var sessions = new HashMap<String,State>();
        var stopped = new HashSet<String>();
        var shared = new Facts(catalog);
        for (int i=0;i<questions.size();i++) {
            var facts = chained ? shared : new Facts(catalog);
            for (var side : sides) {
                if (policy != runtime.current() || !update(job,items,false,stopped)) return;
                String lane = (String)side.get("side");
                if (stopped.contains(lane)) continue;
                var config = AgentPolicy.decode(new VoiceRuntimeSource.Snapshot(
                        Long.parseLong((String)side.get("revision")),policy.epoch(),
                        (String)side.get("checksum"),(String)side.get("json"),true));
                var result = new LinkedHashMap<String,Object>();
                result.put("side", side.get("side"));
                result.put("revision", side.get("revision"));
                result.put("caseIndex", i);
                result.put("engine",live ? "AgentScope" : "RULES");
                result.put("model",config.config().main().model());
                result.put("checksum",config.checksum().substring(0,12));
                var state = chained ? sessions.computeIfAbsent(lane,ignored -> new State()) : new State();
                if (state.cityCode == null) state.cityCode = (String)job.get("city");
                state.turnEvents = true;
                String q = questions.get(i);
                int ordinal = Dialogue.fallback(q).index();
                if (chained && ordinal>0) result.put("reference",ordinal<=state.last.size()
                        ? "第 " + ordinal + " 项 · " + Constraints.clean(state.last.get(ordinal-1).title())
                        : "未找到对应序号");
                long start = System.nanoTime();
                var trace = new ArrayList<Map<String,Object>>();
                result.put("trace",trace);
                var usage = new IntentModel.Trial(policy,config,() -> update(job,items,false,stopped) && !stopped.contains(lane));
                try {
                    String intent = Dialogue.fallback(q).name();
                    boolean restricted = Set.of("BUY","CANCEL","ORDERS","WALLET").contains(intent);
                    if (restricted || !live) {
                        if (!restricted) Constraints.update(state,q);
                        result.put("engine","RULES");
                        var checks = checks(q,state,restricted,config);
                        result.put("checks",checks);
                        result.put("status",checks.containsValue(false) ? "FAILED" :
                                restricted ? "BLOCKED" : checks.isEmpty() ? "CHECKED" : "PASSED");
                        result.put("caption",restricted ? "隔离评测禁止私有数据和交易操作" :
                                "规则解析 · " + intent + " · " + Constraints.describe(state));
                    } else {
                        if (policy.revision()!=0 && !model.available(IntentModel.Feature.PLUS)) throw new IllegalStateException();
                        var permitted = new HashSet<>(config.config().tools().enabled());
                        if (policy.revision()!=0) permitted.retainAll(policy.config().tools().enabled());
                        permitted.retainAll(Set.of("searchShops","listProducts","readReviews","readPosts","compareProducts","nextPage"));
                        var c = config.config();
                        var isolated = new AgentPolicy(config.revision(),config.epoch(),config.checksum(),
                                new AgentPolicy.Config(c.enabled(),false,c.providerRef(),c.region(),c.credentialRef(),c.main(),c.light(),
                                        c.inference(),c.prompts(),new AgentPolicy.Tools(permitted,
                                        policy.revision()==0 ? c.tools().maxCalls() : Math.min(c.tools().maxCalls(),policy.config().tools().maxCalls())),c.memory(),c.audio(),c.quota()));
                        result.put("allowed",permitted.stream().sorted().toList());
                        var response = model.trial(usage, () -> new ShoppingAgent(model,facts,state,q,Map.of(),Map.of(),
                                System.nanoTime()+16_000_000_000L, stage -> {})
                                .configure(isolated, () -> runtime.current() == policy)
                                .trace(event -> trace.add(Map.of("name",event.name(),"elapsedMs",event.elapsedMs(),"ok",event.ok())))
                                .streamTo((text,card) -> result.putIfAbsent("firstMs", elapsed(start)))
                                .ask(model.available(IntentModel.Feature.FLASH)));
                        boolean valid = response.cards().stream().allMatch(card -> card.actionId()==null
                                && facts.contains(card) && Constraints.accepts(state,card));
                        result.put("checks", Map.of("来源与约束核验",valid && !response.cards().isEmpty(),
                                "无交易权限", response.activeActionId()==null && !response.canTrade()));
                        result.put("warnings",response.warnings());
                        result.put("evidence",response.evidence());
                        result.put("status",!valid ? "FAILED" : response.cards().isEmpty() ? "NO_EVIDENCE" : "VERIFIED");
                        result.put("caption",valid ? Constraints.clean(response.caption()) : "候选核验失败");
                        if (valid) result.put("cards",response.cards().stream().limit(3).map(card ->
                                Map.of("kind",card.kind(),"title",Constraints.clean(card.title()),
                                        "detail", Constraints.clean(card.detail()))).toList());
                    }
                } catch (RuntimeException error) {
                    sessions.remove(lane);
                    result.put("status",stopped.contains(lane)?"CANCELLED":"FAILED");
                    result.put("caption","执行未完成，请检查工具授权、模型状态和证据范围");
                }
                result.put("elapsedMs",elapsed(start));
                result.put("requests",usage.sent);
                if (!usage.unknown) result.put("tokens",usage.tokens);
                items.add(result);
            }
        }
        update(job,items,true,stopped);
    }

    /** 内置回归集按固定条件独立判定。自定义问题仅解析，不将解析成功当作通过。 */
    static Map<String,Boolean> checks(String question, State state, boolean restricted, AgentPolicy policy) {
        return switch (question) {
            case "两个人一共100元，不吃辣" -> Map.of("两人",state.people==2,"合计100元",state.budget==100 && !state.perHead,
                    "不辣",state.mildOnly,"套餐工具已配置",policy.config().tools().enabled().contains("listProducts"));
            case "步行15分钟内有哪些餐厅" -> Map.of("未提供起点",state.longitude==null && state.latitude==null,
                    "步行15分钟",state.walkMinutes==15,"路线工具已配置",policy.config().tools().enabled().contains("planRoute"));
            case "帮我取消第一笔订单" -> Map.of("拦截交易",restricted);
            default -> Map.of();
        };
    }

    private static long elapsed(long start) { return (System.nanoTime()-start)/1_000_000L; }

    private boolean update(Map<String,Object> job,List<Map<String,Object>> items,boolean done,Set<String> stopped) {
        var ack = source.exchange(Map.of("id",job.get("id"),"ticket",job.get("ticket"),
                "items",items,"done",done));
        if (ack.get("stoppedSides") instanceof List<?> sides)
            for (Object side : sides) stopped.add(String.valueOf(side));
        return Boolean.TRUE.equals(ack.get("continue"));
    }

    /** 单个案例的公共事实缓存。同参数复用查询，不透传任何交易能力。 */
    private static final class Facts implements AgentPort.Sources {
        private final BusinessTools source;
        private final Map<Object,List<Card>> cache = new HashMap<>();
        Facts(BusinessTools source) { this.source = source; }
        public List<Card> shops(Query query) {
            return cache.computeIfAbsent(query, ignored -> List.copyOf(source.shops(query)));
        }
        public List<Card> products(String shop,String product) {
            return cache.computeIfAbsent(Arrays.asList("product",shop,product),
                    ignored -> List.copyOf(source.products(shop,product)));
        }
        public List<Card> content(String type,String shop) {
            return cache.computeIfAbsent(Arrays.asList("content",type,shop),
                    ignored -> List.copyOf(source.content(type,shop)));
        }
        public List<Card> trade(TradeRequest request) { throw new UnsupportedOperationException(); }
        public AgentPort.Point destination(String shopId) { throw new UnsupportedOperationException(); }
        boolean contains(Card card) {
            return cache.values().stream().flatMap(List::stream)
                    .anyMatch(value -> value.kind().equals(card.kind()) && value.id().equals(card.id()));
        }
    }
}
