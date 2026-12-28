package com.roamly.voice.service.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.durable.*;
import io.agentscope.durable.DurableTypes.*;
import io.agentscope.durable.store.RecordStore;
import java.util.*;
import java.util.function.Function;

/** 单个只读比较任务的隔离检查点。外层以 Redis CAS 原子发布各角色的状态。 */
public final class DurableComparison {
    private static final ObjectMapper JSON = new ObjectMapper();
    public record Fact(int ordinal, Long amount, Integer minimum, Integer maximum, Long seconds, String mode) {}
    public record Input(List<Fact> facts,int people) {
        public Input { facts=List.copyOf(facts); }
    }
    public record Result(String summary,String checkpoint) {}

    /** 只允许处理脱敏序号和已查到的数据。两个独立角色均无外呼或写业务能力。 */
    public static Result run(String role,Input input,String snapshot) {
        if (!Set.of("price","travel").contains(role) || input.facts().isEmpty() || input.facts().size()>20)
            throw new IllegalArgumentException("invalid role");
        var documents=Documents.read(snapshot);
        var key=new SessionKey("roamly",role);
        HarnessAdapter agent=new HarnessAdapter() {
            @Override public Capabilities capabilities() {
                return new Capabilities("v1",RecoveryBoundary.CHECKPOINT,EventDelivery.COMPLETED,false,List.of("text/plain"));
            }
            @Override public void execute(HarnessContext context) {
                var frame=context.initialFrame();
                var output=JSON.getNodeFactory().textNode(role.equals("price")?price(input):travel(input));
                context.commit(new Commit("verified-v1",frame.turn().revision(),output,List.of(),List.of(),List.of(),
                        List.of(),TurnStatus.SUCCEEDED,null,output,null));
            }
        };
        try(var runtime=DurableRuntime.builder().backend(new TransactionalSessionBackend(documents))
                .definition(role,"v1","v1").harness(role,"v1",agent).parallelism(1).build()) {
            var session=runtime.createSession(key,role);
            var turn=session.submit("compare-v1",role);
            if (turn.status().status()!=TurnStatus.SUCCEEDED) runtime.tick(turn.threadKey());
            var result=turn.status();
            if (result.status()!=TurnStatus.SUCCEEDED) throw new IllegalStateException("role incomplete "+result.status());
            return new Result(result.output().asText(),documents.write());
        }
    }

    private static String price(Input data) {
        var options=data.facts().stream().filter(f->f.amount()!=null && f.amount()>=0 &&
                (data.people()==0 || f.minimum()!=null && f.maximum()!=null && f.minimum()<=data.people() && data.people()<=f.maximum()))
                .sorted(Comparator.comparing(Fact::amount)).toList();
        if (options.size()<2) return "可核实的同人数套餐不足两项，暂不比较价格。";
        var best=options.getFirst();
        return "按已展示的套餐实付比较，第 "+best.ordinal()+" 项为 ¥"+java.math.BigDecimal.valueOf(best.amount(),2)
                +"，比第 "+options.get(1).ordinal()+" 项少 ¥"+java.math.BigDecimal.valueOf(options.get(1).amount()-best.amount(),2)+"。";
    }

    private static String travel(Input data) {
        var options=data.facts().stream().filter(f->f.seconds()!=null && f.seconds()>0 && f.mode()!=null)
                .sorted(Comparator.comparing(Fact::seconds)).toList();
        if (options.size()<2 || options.stream().map(Fact::mode).distinct().count()!=1)
            return "缺少同一起点和出行方式的路线，请选起点补查后再比较。";
        var best=options.getFirst();
        return "已核实的路线中，第 "+best.ordinal()+" 项"+("DRIVE".equals(best.mode())?"驾车":"步行")
                +"约 "+((best.seconds()+59)/60)+" 分钟，用时最短。";
    }

    /** 每次执行从外层快照创建私有副本，失败时整份丢弃，不共享未提交字段。 */
    public static final class Documents implements RecordStore {
        public Map<String,TreeMap<String,JsonNode>> records=new TreeMap<>();
        public Map<String,Map<String,Work>> work=new TreeMap<>();
        static Documents read(String snapshot) {
            try { return snapshot==null ? new Documents():JSON.readValue(snapshot,Documents.class); }
            catch(Exception ex) { throw new IllegalStateException("invalid checkpoint",ex); }
        }
        String write() {
            try { return JSON.writeValueAsString(this); }
            catch(Exception ex) { throw new IllegalStateException("checkpoint unavailable",ex); }
        }
        private static List<String> page(Set<String> values,String prefix,String after,int max) {
            return values.stream().filter(k->k.startsWith(prefix) && (after==null || k.compareTo(after)>0))
                    .sorted().limit(max).toList();
        }
        @Override public synchronized List<String> keys(String prefix,String after,int max) {
            return page(records.keySet(),prefix,after,max);
        }
        @Override public synchronized List<Work> ready(String queue,int limit) { return ready(queue,null,limit); }
        @Override public synchronized List<Work> ready(String queue,String scope,int limit) {
            long now=System.currentTimeMillis();
            return work.getOrDefault(queue,Map.of()).values().stream().filter(w->w.readyAt()<=now &&
                    (scope==null || scope.equals(w.scope()))).sorted(Comparator.comparingLong(Work::readyAt)).limit(limit).toList();
        }
        @Override public synchronized <T> T transaction(String scope,Function<Transaction,T> action) {
            return action.apply(tx(scope,System.currentTimeMillis()));
        }
        private Transaction tx(String scope,long time) {
            return new Transaction(){
                @Override public Transaction scope(String other){return tx(other,time);}
                @Override public long now(){return time;}
                @Override public JsonNode get(String part){
                    var row=records.get(scope);
                    var value=row==null?null:row.get(part);
                    return value==null?null:value.deepCopy();
                }
                @Override public void put(String part,JsonNode value){
                    var row=records.computeIfAbsent(scope,k->new TreeMap<>());
                    if(value==null)row.remove(part);else row.put(part,value.deepCopy());
                }
                @Override public List<String> keys(String prefix,String after,int max){
                    return page(records.getOrDefault(scope,new TreeMap<>()).keySet(),prefix,after,max);
                }
                @Override public void schedule(String queue,String id,long at,JsonNode value){
                    var jobs=work.computeIfAbsent(queue,k->new TreeMap<>());
                    String k=scope+"|"+id;
                    if(value==null)jobs.remove(k);else jobs.put(k,new Work(scope,id,at,value.deepCopy()));
                }
            };
        }
    }
}
