package com.roamly.voice.service;

import com.google.gson.Gson;
import com.google.gson.JsonParser;
import com.roamly.voice.exception.BusinessException;
import com.roamly.voice.service.dialogue.Dialogue.Card;
import com.roamly.voice.service.dialogue.Dialogue.Reply;
import com.roamly.voice.service.dialogue.Dialogue.State;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

/** 一个临时会话内按 Redis 序号重放。所有键共享会话 hash tag，写入只允许正在执行的一轮。 */
public final class TurnEventStore {
    private static final Gson JSON = new Gson();
    private static final int MAX = 128;
    private final StringRedisTemplate redis;
    private final String root;
    private final String turn;
    private final String generation;
    private final String list;

    public record Event(String turnId, String generation, long seq, String type, Map<String, Object> payload) {
        public Event { payload = Map.copyOf(payload); }
    }

    record Prefix(String text, List<Card> cards, long seq) {}

    TurnEventStore(StringRedisTemplate redis, String root, String turn, String generation) {
        this.redis = redis;
        this.root = root;
        this.turn = turn;
        this.generation = generation;
        this.list = root + "events:" + turn;
    }

    // 冻结旧代次和登记新轮在同一 Redis 操作内完成。替代请求先于旧 POST 到达时用墓碑阻止迟到请求。
    private static final DefaultRedisScript<Long> CLAIM = new DefaultRedisScript<>("""
            if redis.call('get',KEYS[1])~=ARGV[1] or redis.call('exists',KEYS[3],KEYS[4])>0 then return 0 end
            local active=redis.call('get',KEYS[2])
            if active and active~=ARGV[2] then return 0 end
            if ARGV[2]~='' and not active and redis.call('get',KEYS[5])~=ARGV[2] then return 0 end
            if ARGV[2]=='' and redis.call('exists',KEYS[6])>0 then return 0 end
            if ARGV[5]~='' then redis.call('set',KEYS[7],'1','EX',660) end
            redis.call('set',KEYS[2],ARGV[3],'EX',45)
            redis.call('set',KEYS[3],ARGV[4],'EX',660)
            redis.call('set',KEYS[5],ARGV[3],'EX',660)
            return 1
            """, Long.class);

    boolean claim(String expectedState, String previous, String replaced, String work) {
        String old = Objects.toString(replaced, "");
        return Long.valueOf(1).equals(redis.execute(CLAIM, List.of(root+"state", root+"busy",
                root+"work:"+turn, root+"stop:"+turn, root+"latest", root+"work:"+old, root+"stop:"+old),
                expectedState, Objects.toString(previous, ""), generation, work, old));
    }

    private static final DefaultRedisScript<Long> APPEND = new DefaultRedisScript<>("""
            if redis.call('get',KEYS[1])~=ARGV[1] or redis.call('exists',KEYS[2])==0
              or redis.call('exists',KEYS[4])==1 then return 0 end
            if redis.call('llen',KEYS[3])~=tonumber(ARGV[2]) then return 0 end
            if ARGV[3]~='' then redis.call('set',KEYS[5],ARGV[3],'EX',660) end
            for i=4,#ARGV do redis.call('rpush',KEYS[3],ARGV[i]) end
            redis.call('expire',KEYS[3],600)
            return 1
            """, Long.class);

    long length() {
        return Objects.requireNonNull(redis.opsForList().size(list));
    }

    private String line(long seq, String type, Map<String,Object> payload) {
        String result = JSON.toJson(new Event(turn, generation, seq, type, payload));
        if (seq > MAX || result.length() > 16384) throw new IllegalStateException("event too large");
        return result;
    }

    private void append(long seq, String work, List<String> rows) {
        var args = new ArrayList<String>(List.of(generation, Long.toString(seq), work));
        args.addAll(rows);
        if (!Long.valueOf(1).equals(redis.execute(APPEND, List.of(root+"busy", root+"state",
                list, root+"reply:"+turn, root+"work:"+turn), args.toArray())))
            throw new CancellationException("inactive turn");
    }

    static String reference(String generation) {
        return UUID.nameUUIDFromBytes(generation.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString().substring(0,13);
    }

    void stage(String stage, String work) {
        long seq = length();
        append(seq, work, List.of(line(seq+1, "stage", Map.of("stage", stage))));
    }

    /** 路线事件不含价格、交易字段、起点坐标，客户端必须同时匹配来源和卡片。 */
    void publishRoutes(String sourceTurnId, List<Card> cards) {
        long seq = length();
        var patches = cards.stream().map(c -> new RouteFields(c.kind(), c.id(), c.shopId(),
                c.longitude(), c.latitude(), c.routeMeters(), c.routeSeconds(), c.travelMode(), c.originLabel())).toList();
        append(seq,"",List.of(line(seq+1,"routePatch",Map.of("sourceTurnId",sourceTurnId,"patches",patches))));
    }

    private record RouteFields(String kind, String id, String shopId, Double longitude, Double latitude,
            Long routeMeters, Long routeSeconds, String travelMode, String originLabel) {}

    void publish(String text, Card card, int ordinal) {
        long seq = length();
        var rows = new ArrayList<String>();
        String block = turn+"-"+ordinal;
        rows.add(line(seq+1, "text", Map.of("blockId",block,"ordinal",ordinal,"text",text)));
        if (card != null && card.actionId() == null)
            rows.add(line(seq+2, "card", Map.of("blockId",block,"ordinal",ordinal,"card",card)));
        append(seq, "", rows);
    }

    Prefix prefix(long seen) {
        var cards = new ArrayList<Card>();
        var caption = new StringJoiner("\n");
        long end = length();
        if (seen < 0 || seen > end) throw BusinessException.conflict("VOICE_STALE","显示进度已变化");
        if (seen > 0) for (String row : Objects.requireNonNull(redis.opsForList().range(list, 0, seen-1))) {
            var e = JsonParser.parseString(row).getAsJsonObject();
            var payload = e.getAsJsonObject("payload");
            switch (e.get("type").getAsString()) {
                case "text" -> caption.add(payload.get("text").getAsString());
                case "card" -> cards.add(JSON.fromJson(payload.get("card"), Card.class));
            }
        }
        return new Prefix(caption.toString(), List.copyOf(cards), seen);
    }

    static void restorePrefix(State s, Prefix prefix) {
        var cards = prefix.cards();
        if (cards.isEmpty()) return;
        s.resetSelection();
        s.last = cards;
        String kind = cards.getFirst().kind();
        if ("SHOP".equals(kind)) s.shops = cards;
        if ("PRODUCT".equals(kind)) s.products = cards;
        if ("ORDER".equals(kind)) s.orders = cards;
        if (cards.size() == 1) {
            Card first = cards.getFirst();
            s.shopId = first.shopId();
            if ("PRODUCT".equals(kind)) s.productId = first.id();
            if ("ORDER".equals(kind)) s.orderId = first.id();
            if ("VOUCHER".equals(kind)) s.voucherId = first.id();
        }
    }

    private static final DefaultRedisScript<Long> FINISH = new DefaultRedisScript<>("""
            if redis.call('get',KEYS[1])~=ARGV[1] or redis.call('exists',KEYS[2])==0
              or redis.call('exists',KEYS[4])==1 then return 0 end
            if redis.call('llen',KEYS[3])~=tonumber(ARGV[2]) then return 0 end
            if ARGV[3]~='' then redis.call('set',KEYS[2],ARGV[3],'EX',1800) end
            redis.call('set',KEYS[4],ARGV[4],'EX',600)
            for i=5,#ARGV do redis.call('rpush',KEYS[3],ARGV[i]) end
            redis.call('expire',KEYS[3],600)
            return 1
            """, Long.class);

    Reply finish(State state, String writer, Reply reply, boolean commitState) {
        long start = length(), seq = start;
        var lines = new ArrayList<String>();
        if ("COMPLETED".equals(reply.status()) && prefix(start).text().isEmpty()) {
            lines.add(line(++seq, "text", Map.of("blockId",turn+"-1","ordinal",1,"text",reply.caption())));
            int ordinal = 0;
            for (Card card : reply.cards()) {
                if (card.actionId() != null) continue;
                ordinal++;
                lines.add(line(++seq, "card", Map.of("blockId",turn+"-"+ordinal,"ordinal",ordinal,"card",card)));
            }
        }
        if (!reply.followUps().isEmpty())
            lines.add(line(++seq, "followUps", Map.of("items",reply.followUps())));
        for (String warning : reply.warnings()) lines.add(line(++seq, "warning", Map.of("text",warning)));
        var meta = new LinkedHashMap<String,Object>();
        meta.put("contextVersion",reply.contextVersion());
        meta.put("mode",reply.mode());
        if (state.assistantV2) {
            Map<String,String> filters=new LinkedHashMap<>();
            if (state.people>0) filters.put("people",state.people+"人");
            if (state.budget>0) filters.put("budget",(state.perHead?"人均":state.clarifyBudget?"预算":"合计")+state.budget+"元");
            if (state.mildOnly) filters.put("mildOnly","不辣");
            if (state.noCilantro) filters.put("noCilantro","不要香菜");
            if (state.keyword!=null && state.keyword.matches("咖啡|甜品|烧烤|烤肉|火锅|川菜|披萨|奶茶|日料|烤鱼|小吃|按摩|桌游|密室|电影|KTV"))
                filters.put("keyword",state.keyword);
            meta.put("filters",filters);
            meta.put("traceId",reference(generation));
            if (state.question!=null && state.question.version()==state.version)
                meta.put("question",state.question.slot());
        }
        meta.put("status",reply.status());
        if (state.conversationId != null) {
            meta.put("conversationId",state.conversationId);
            meta.put("revision",state.historyRevision);
        }
        String terminal = switch (reply.status()) {
            case "CANCELLED" -> "cancelled";
            case "FAILED" -> "failed";
            default -> "done";
        };
        lines.add(line(++seq, terminal, meta));
        Reply result = reply.tracked(state, generation, seq);
        var args = new ArrayList<String>(List.of(writer, Long.toString(start),
                commitState ? JSON.toJson(state) : "", JSON.toJson(result)));
        args.addAll(lines);
        if (!Long.valueOf(1).equals(redis.execute(FINISH, List.of(root+"busy",root+"state",
                list,root+"reply:"+turn),args.toArray()))) throw new CancellationException("inactive turn");
        return result;
    }

    // 每次只读一个小批次。重连时仍读取同一列表，不切换到可能漏消息的临时订阅。
    void write(OutputStream output, long after) throws IOException {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(28);
        while (System.nanoTime() < until && Boolean.TRUE.equals(redis.hasKey(root+"state"))) {
            var batch = redis.opsForList().range(list, after, after+15);
            if (batch == null || batch.isEmpty()) {
                if (Boolean.TRUE.equals(redis.hasKey(root+"reply:"+turn))
                        && after >= length()) return;
                if (!generation.equals(redis.opsForValue().get(root+"busy")) && after >= length()) return;
                try {
                    Thread.sleep(65);
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                    return;
                }
                continue;
            }
            for (var row : batch) {
                output.write((row + "\n").getBytes(StandardCharsets.UTF_8));
                output.flush();
                after++;
                String type = JsonParser.parseString(row).getAsJsonObject().get("type").getAsString();
                if (Set.of("done","cancelled","failed").contains(type)) return;
            }
        }
    }
}
