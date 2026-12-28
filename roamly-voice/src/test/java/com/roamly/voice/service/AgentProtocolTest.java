package com.roamly.voice.service;

import static org.junit.jupiter.api.Assertions.*;
import static com.roamly.voice.service.agent.PolicyFixture.ACTIVE;
import static org.mockito.Mockito.*;

import com.google.gson.JsonParser;
import com.roamly.voice.client.AgentMemoryClient;
import com.roamly.voice.service.IntentModel.Feature;
import com.roamly.voice.service.agent.AgentPort.*;
import com.roamly.voice.service.dialogue.Dialogue.*;

import org.junit.jupiter.api.*;
import org.springframework.data.redis.core.*;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

class AgentProtocolTest {
    @Test
    void summaryExplicitlyDisablesFurtherToolsButKeepsHistoricalSchema() {
        var history = List.of(Message.text("user", "西安推荐"),
                new Message("assistant", "", List.of(new Call("t", "searchShops", Map.of())), null),
                new Message("tool", "门店候选", List.of(), "t"));
        var body = JsonParser.parseString(IntentModel.payload(history, Set.of(),
                ACTIVE.config().inference())).getAsJsonObject();
        assertEquals("none", body.get("tool_choice").getAsString());
        assertEquals(1, body.getAsJsonArray("tools").size());
        assertEquals("searchShops", body.getAsJsonArray("tools").get(0).getAsJsonObject()
                .getAsJsonObject("function").get("name").getAsString());
        assertFalse(IntentModel.payload(List.of(Message.text("user", "你好")), Set.of(),
                ACTIVE.config().inference()).contains("tool_choice"));
    }

    private VoiceSessions sessions;
    private final IntentModel model = mock(IntentModel.class);
    private final BusinessTools tools = mock(BusinessTools.class);
    private final AssistantLease lease = mock(AssistantLease.class);
    private final Map<String, String> store = new ConcurrentHashMap<>();
    private final Map<String,List<String>> streams = new ConcurrentHashMap<>();

    private List<String> events(String key) {
        return streams.computeIfAbsent(key,k -> new CopyOnWriteArrayList<>());
    }

    // 在无网络单测中保留 Redis 原子脚本的代次和游标条件。真实脚本另由联调覆盖。
    private synchronized Long evaluate(List<String> keys,Object[] args) {
        String first = keys.getFirst(), token = (String) args[0];
        if (!token.equals(store.get(first))) return 0L;
        if (keys.size()==7) {
            if (store.containsKey(keys.get(2)) || store.containsKey(keys.get(3))) return 0L;
            String active = store.get(keys.get(1));
            if (active!=null && !active.equals(args[1])) return 0L;
            store.put(keys.get(1),(String)args[2]);
            store.put(keys.get(2),(String)args[3]);
            store.put(keys.get(4),(String)args[2]);
            if (!"".equals(args[4])) store.put(keys.get(6),"1");
        } else if (keys.size()==5 || keys.size()==4) {
            List<String> list = events(keys.get(2));
            if (store.containsKey(keys.get(3)) || list.size()!=Integer.parseInt((String)args[1])) return 0L;
            if (!"".equals(args[2])) store.put(keys.get(keys.size()==4 ? 1 : 4),(String)args[2]);
            if (keys.size()==4) store.put(keys.get(3),(String)args[3]);
            for (int i=keys.size()==4 ? 4 : 3; i<args.length; i++) list.add((String)args[i]);
        } else if (keys.size()==2) {
            if (keys.get(1).endsWith(":state")) store.put(keys.get(1),(String)args[1]);
            else if (!store.containsKey(keys.get(1))) store.put(first,(String)args[1]);
            else return 0L;
        } else if (keys.size()==1) store.remove(first);
        else {
            store.put(keys.get(1),(String)args[1]);
            store.put(keys.get(2),(String)args[2]);
        }
        return 1L;
    }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setup() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(redis.opsForSet()).thenReturn(mock(SetOperations.class));
        ListOperations<String,String> lists=mock(ListOperations.class);
        when(redis.opsForList()).thenReturn(lists);
        when(lists.size(anyString())).thenAnswer(i -> (long)events(i.getArgument(0)).size());
        when(lists.range(anyString(),anyLong(),anyLong())).thenAnswer(i -> {
            var rows=List.copyOf(events(i.getArgument(0)));
            int first = Math.toIntExact(i.<Long>getArgument(1));
            int last = Math.min(rows.size(),Math.toIntExact(i.<Long>getArgument(2))+1);
            return rows.subList(Math.min(first,last),last);
        });
        when(values.increment(anyString())).thenReturn(1L);
        when(values.get(anyString())).thenAnswer(i -> store.get(i.getArgument(0, String.class)));
        when(redis.hasKey(anyString()))
                .thenAnswer(i -> store.containsKey(i.getArgument(0, String.class)));
        when(values.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenAnswer(i -> store.putIfAbsent(i.getArgument(0), i.getArgument(1)) == null);
        doAnswer(
                        i -> {
                            store.put(i.getArgument(0), i.getArgument(1));
                            return null;
                        })
                .when(values)
                .set(anyString(), anyString(), any(Duration.class));
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class)))
                .thenAnswer(i -> evaluate(i.getArgument(1),(Object[])i.getRawArguments()[2]));
        when(tools.user()).thenReturn("7");
        when(tools.snapshot()).thenReturn(tools);
        when(tools.shops(any())).thenReturn(List.of(Card.item("SHOP", "1", "1", "面馆", "", 3000L)));
        sessions = new VoiceSessions(redis, tools, model, mock(AgentMemoryClient.class), lease);
        var runtime = mock(VoiceRuntime.class);
        when(runtime.current()).thenReturn(ACTIVE);
        when(runtime.policy()).thenReturn(ACTIVE);
        ReflectionTestUtils.setField(sessions, "runtime", runtime);
        ReflectionTestUtils.setField(sessions, "enabled", true);
        ReflectionTestUtils.setField(sessions, "namespace", "test");
    }

    @AfterEach
    void close() {
        sessions.shutdown();
    }

    private VoiceSessions.Opened open(boolean progress) {
        return sessions.open(
                new VoiceSessions.Open(
                        null,
                        "610100",
                        null,
                        null,
                        null,
                        null,
                        progress ? List.of("turnProgress", "memory") : null));
    }

    private VoiceSessions.Input ask(String text) {
        return new VoiceSessions.Input("t1", text, 0L, null, null, null, null);
    }

    @Test
    void absentQuotaIsClosedEvenWithKey() {
        var bean = new IntentModel(mock(StringRedisTemplate.class));
        ReflectionTestUtils.setField(bean, "enabled", true);
        ReflectionTestUtils.setField(bean, "key", "test");
        assertFalse(bean.available(Feature.PLUS));
        assertThrows(IllegalStateException.class, () -> bean.reserve(Feature.PLUS));
        ReflectionTestUtils.setField(bean, "verified", "PLUS");
        ReflectionTestUtils.setField(bean, "limit", 1);
        ReflectionTestUtils.setField(bean, "validUntil", "2020-01-01T00:00:00Z");
        assertFalse(bean.available(Feature.PLUS));
        ReflectionTestUtils.setField(bean, "validUntil", "2099-01-01T00:00:00Z");
        assertFalse(bean.available(Feature.PLUS));
        assertFalse(bean.available(Feature.FLASH));
        assertFalse(bean.available(Feature.TTS));
    }

    @Test
    void protocolRoundTrip() {
        var step =
                IntentModel.parse(
                        JsonParser.parseString(
                                        """
            {"choices":[{"message":{"content":null,"tool_calls":[{"id":"a","function":{"name":"getWeather","arguments":"{}"}}]}}]}
            """)
                                .getAsJsonObject());
        assertEquals("getWeather", step.calls().getFirst().name());
        assertEquals(
                "a",
                IntentModel.message(new Message("tool", "晴", List.of(), "a")).get("tool_call_id"));
        assertTrue(
                IntentModel.message(new Message("assistant", "", step.calls(), null))
                        .containsKey("tool_calls"));
    }

    @Test
    void disabledModelReturnsReadOnlyAndRejectsCrossAccount() {
        var sid = open(true).sessionId();
        var r = sessions.turn(sid, ask("最近天气推荐吃什么"));
        assertEquals("BASIC", r.mode());
        assertTrue(r.caption().contains("基础查询"));
        assertEquals(1, r.cards().size());
        assertEquals(r, sessions.turn(sid, ask("最近天气推荐吃什么")));
        assertThrows(RuntimeException.class, () -> sessions.turn(sid, ask("新问题")));
        var no =
                sessions.turn(
                        sid, new VoiceSessions.Input("t2", "买第一个", 1L, null, null, null, null));
        assertFalse(no.canTrade());
        assertTrue(no.cards().isEmpty());
        verify(tools, never()).trade(any());
        verify(model, never()).complete(anyBoolean(), anyList(), anySet(), anyLong());
        when(tools.user()).thenReturn("8");
        assertThrows(RuntimeException.class, () -> sessions.progress(sid, "t2"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void streamedPrefixPrecedesCompletionAndCancelIsIdempotent() throws Exception {
        var first = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(model.available(Feature.PLUS)).thenReturn(true);
        when(model.complete(eq(false),anyList(),anySet(),anyLong()))
                .thenReturn(new Step("",List.of(new Call("a","searchShops",Map.of()))));
        when(model.summarize(eq(false),anyList(),anyLong(),any())).thenAnswer(i -> {
            var delta = (java.util.function.Consumer<String>)i.getArgument(3);
            delta.accept("[1]适合尝试本地面食。\n");
            first.countDown();
            release.await(3,TimeUnit.SECONDS);
            return new Step("",List.of());
        });
        var sid=sessions.open(new VoiceSessions.Open(null,"610100",null,null,null,null,
                List.of("turnEventsV1","interruptV1"))).sessionId();
        try {
            var reply=sessions.turn(sid,ask("西安吃什么"));
            assertNotNull(reply.generation());
            assertTrue(first.await(2,TimeUnit.SECONDS));
            var lines=streams.values().iterator().next();
            assertTrue(lines.getLast().contains("\"type\":\"card\""));
            assertTrue(lines.get(lines.size()-2).contains("\"type\":\"text\""));
            assertEquals("RUNNING",sessions.progress(sid,"t1").status());
            var cancel = new VoiceSessions.Cancel(reply.generation(),(long)lines.size());
            Reply stopped = sessions.cancel(sid,"t1",cancel);
            assertEquals("CANCELLED",stopped.status());
            assertEquals("面馆",stopped.cards().getFirst().title());
            assertEquals(stopped,sessions.cancel(sid,"t1",cancel));
            var output = new java.io.ByteArrayOutputStream();
            sessions.stream(sid,"t1",cancel.seenSeq()).writeTo(output);
            var replay = output.toString(java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(replay.contains("\"type\":\"cancelled\""));
            assertFalse(replay.contains("面馆"));
            verify(lease,never()).offline();
            verify(tools,never()).trade(any());
        } finally {
            release.countDown();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void immediateFollowUpUsesOnlyCardsThatWereSeenAndBlocksLateWrites() throws Exception {
        when(model.available(Feature.PLUS)).thenReturn(true);
        when(tools.shops(any())).thenReturn(List.of(Card.item("SHOP","1","1","面馆","",3000L),
                Card.item("SHOP","2","2","小吃店","",4200L)));
        when(tools.products(eq("1"),isNull())).thenReturn(
                List.of(Card.item("PRODUCT","9","1","双人套餐","",9000L)));
        when(model.complete(eq(false),anyList(),anySet(),anyLong()))
                .thenReturn(new Step("", List.of(new Call("one","searchShops",Map.of()))))
                .thenReturn(new Step("", List.of(new Call("two","listProducts",Map.of()))));
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var ready = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(model.summarize(eq(false),anyList(),anyLong(),any())).thenAnswer(i -> {
            var delta = (java.util.function.Consumer<String>)i.getArgument(3);
            if (calls.getAndIncrement()==0) {
                delta.accept("[1]试试当地面食。\n");
                ready.countDown();
                try {
                    release.await(4,TimeUnit.SECONDS);
                } catch (InterruptedException stopped) {
                    // 即使提供方忽略取消并继续交付，迟到片段仍须被服务端丢弃。
                }
                delta.accept("[2]迟到的建议。\n");
            } else delta.accept("[1]可以看看这份双人组合。\n");
            return new Step("",List.of());
        });
        var sid=sessions.open(new VoiceSessions.Open(null,"610100",null,null,null,null,
                List.of("turnEventsV1","interruptV1"))).sessionId();
        try {
            var first=sessions.turn(sid,ask("西安吃什么"));
            assertTrue(ready.await(2,TimeUnit.SECONDS));
            var old=streams.values().iterator().next();
            long cursor=old.size();
            var next = new VoiceSessions.Input("t2","这家有哪些套餐",0L,null,null,null,null,
                    null,null,null,List.of(),"t1",cursor);
            Reply reply=sessions.turn(sid,next);
            for (int i=0; i<100 && "RUNNING".equals(reply.status()); i++) {
                Thread.sleep(10);
                reply=sessions.progress(sid,"t2");
            }
            assertEquals("COMPLETED",reply.status());
            assertNotEquals(first.generation(),reply.generation());
            assertEquals("9",reply.cards().getFirst().id());
            assertEquals("CANCELLED",sessions.progress(sid,"t1").status());
            assertTrue(old.getLast().contains("\"type\":\"cancelled\""));
            assertFalse(old.toString().contains("迟到的建议"));
            verify(tools,times(1)).products("1",null);
            verify(tools,never()).trade(any());
            verify(lease,never()).offline();
        } finally {
            release.countDown();
        }
    }

    @Test
    void stopBeforePostBlocksLateQuestionWithoutModelOrTrade() {
        var sid=sessions.open(new VoiceSessions.Open(null,"610100",null,null,null,null,
                List.of("turnEventsV1","interruptV1"))).sessionId();
        assertThrows(RuntimeException.class,() -> sessions.cancel(sid,"t1",new VoiceSessions.Cancel(null,1L)));
        Reply stopped=sessions.cancel(sid,"t1",new VoiceSessions.Cancel(null,0L));
        assertEquals("CANCELLED",stopped.status());
        assertEquals(stopped,sessions.turn(sid,ask("买第一张券")));
        verify(model,never()).complete(anyBoolean(),anyList(),anySet(),anyLong());
        verify(tools,never()).trade(any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void realSseDecoderAndNdjsonSubscriptionFlushFirstCardBeforeProviderFinishes() throws Exception {
        when(model.available(Feature.PLUS)).thenReturn(true);
        when(tools.shops(any())).thenReturn(List.of(Card.item("SHOP","1","1","同盛祥","",4800L),
                Card.item("SHOP","2","2","贾三灌汤包","",3200L)));
        when(model.complete(eq(false),anyList(),anySet(),anyLong()))
                .thenReturn(new Step("",List.of(new Call("a","searchShops",Map.of()))));
        var visible = new CountDownLatch(1);
        var waiting = new CountDownLatch(1);
        var output = new java.io.ByteArrayOutputStream() {
            @Override public synchronized void flush() {
                if (toString(java.nio.charset.StandardCharsets.UTF_8).contains("\"type\":\"card\""))
                    visible.countDown();
            }
        };
        try (var pipe = new java.io.PipedInputStream(8192);
                var provider = new java.io.PipedOutputStream(pipe);
                var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            when(model.summarize(eq(false),anyList(),anyLong(),any())).thenAnswer(inv -> {
                waiting.countDown();
                return IntentModel.parse(ModelStream.read(pipe,inv.getArgument(3)));
            });
            var sid = sessions.open(new VoiceSessions.Open(null,"610100",null,null,null,null,
                    List.of("turnEventsV1","interruptV1"))).sessionId();
            // 此用例只提供门店，验证模型流顺序。预算与人数由套餐事实用例单独验证。
            var pending = sessions.turn(sid,ask("西安吃晚饭，有什么推荐？"));
            assertEquals("RUNNING",pending.status());
            assertTrue(waiting.await(2,TimeUnit.SECONDS));
            var streaming = sessions.stream(sid,"t1",0);
            var subscriber = workers.submit(() -> { streaming.writeTo(output); return true; });
            try {
                String first = """
                        data: {"choices":[{"delta":{"reasoning_content":"内部思考"}}]}
                        data: {"choices":[{"delta":{"content":"[2]试试地道"}}]}
                        data: {"choices":[{"delta":{"content":"小吃。\\n"}}]}
                        """;
                for (byte b : first.getBytes(java.nio.charset.StandardCharsets.UTF_8)) provider.write(b);
                provider.flush();
                assertTrue(visible.await(2,TimeUnit.SECONDS),"上游尚未完成时必须已刷新首张卡");
                String early=output.toString(java.nio.charset.StandardCharsets.UTF_8);
                assertTrue(early.contains("贾三灌汤包"));
                assertFalse(early.contains("同盛祥"));
                assertFalse(early.contains("内部思考"));
                assertFalse(early.contains("\"type\":\"done\""));
                assertFalse(subscriber.isDone());
                String rest = """
                        data: {"choices":[{"delta":{"content":"[1]可以品尝泡馍。\\n"}}]}
                        data: {"choices":[{"delta":{},"finish_reason":"stop"}]}
                        data: {"choices":[],"usage":{"total_tokens":59}}
                        data: [DONE]
                        """;
                provider.write(rest.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                provider.flush();
                assertTrue(subscriber.get(3,TimeUnit.SECONDS));
                var lines=output.toString(java.nio.charset.StandardCharsets.UTF_8).lines()
                        .map(row -> JsonParser.parseString(row).getAsJsonObject()).toList();
                for (int i=0;i<lines.size();i++) {
                    assertEquals(i+1,lines.get(i).get("seq").getAsInt());
                    assertEquals(pending.generation(),lines.get(i).get("generation").getAsString());
                }
                assertEquals(List.of("text","card","text","card","done"),lines.stream()
                        .map(row -> row.get("type").getAsString())
                        .filter(type -> Set.of("text","card","done").contains(type)).toList());
                var done=sessions.progress(sid,"t1");
                assertEquals(List.of("2","1"),done.cards().stream().map(Card::id).toList());
                assertEquals(lines.size(),done.seq());
            } finally {
                subscriber.cancel(true);
            }
        }
    }

    private Reply awaitCompletion(String sid, String turn) throws Exception {
        for (int i=0;i<300;i++) {
            var result=sessions.progress(sid,turn);
            if (!"RUNNING".equals(result.status()) && store.keySet().stream().noneMatch(k->k.endsWith(":busy"))) {
                assertEquals("COMPLETED",result.status());
                return result;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("turn did not finish");
    }

    @Test
    @SuppressWarnings("unchecked")
    void routeSupplementBindsVersionAndReplaysOnlyThePatchAndSummary() throws Exception {
        when(model.available(Feature.PLUS)).thenReturn(true);
        when(model.available(Feature.ROUTE)).thenReturn(true);
        when(model.complete(eq(false),anyList(),anySet(),anyLong()))
                .thenReturn(new Step("",List.of(new Call("a","searchShops",Map.of()))))
                .thenReturn(new Step("NEAR",List.of()));
        when(model.summarize(eq(false),anyList(),anyLong(),any())).thenAnswer(i -> {
            ((java.util.function.Consumer<String>)i.getArgument(3)).accept("[1]适合尝试本地面食。\n");
            return new Step("",List.of());
        });
        when(tools.destination("1")).thenReturn(new Point(108.1,34,"面馆"));
        when(model.route(any(),any(),eq(false),anyLong())).thenReturn(new Route(550,480));
        var session=sessions.open(new VoiceSessions.Open(null,"610100",null,null,null,null,
                List.of("turnEventsV1","routePatchV1")));
        assertTrue(session.capabilities().contains("routePatchV1"));
        String sid=session.sessionId();
        sessions.turn(sid,ask("西安吃什么"));
        Reply source=awaitCompletion(sid,"t1");
        assertFalse(source.cards().isEmpty());
        assertThrows(RuntimeException.class,()->sessions.turn(sid,new VoiceSessions.Input(
                "bad","补查上轮推荐的路线",source.contextVersion(),108.0,34.0,"钟楼",false,null,null,null,null,null,null,"notMine")));
        var request=new VoiceSessions.Input("t2","补查上轮推荐的路线",source.contextVersion(),108.0,34.0,
                "钟楼",false,null,null,null,null,null,null,"t1");
        sessions.turn(sid,request);
        Reply updated=awaitCompletion(sid,"t2");
        assertEquals(480L,updated.cards().getFirst().routeSeconds());
        assertEquals(updated,sessions.turn(sid,request));
        verify(tools,times(1)).shops(any());
        verify(model,times(1)).route(any(),any(),eq(false),anyLong());
        var rows=streams.values().stream().filter(list -> list.stream().anyMatch(row->row.contains("routePatch")))
                .findFirst().orElseThrow();
        var types=rows.stream().map(row->JsonParser.parseString(row).getAsJsonObject().get("type").getAsString()).toList();
        assertTrue(types.indexOf("routePatch")<types.indexOf("text"));
        assertFalse(types.contains("card"));
        assertFalse(rows.get(types.indexOf("routePatch")).contains("payAmount"));
    }

    @Test
    void asyncUsesOneInvocationPerStepAndPollsAreReadOnly() throws Exception {
        when(model.available(Feature.PLUS)).thenReturn(true);
        when(model.complete(eq(false), anyList(), anySet(), anyLong()))
                .thenReturn(new Step("", List.of(new Call("a", "searchShops", Map.of()))))
                .thenReturn(new Step("[1]\n试试这家面馆。", List.of()));
        var sid = open(true).sessionId();
        Reply reply = sessions.turn(sid, ask("西安吃什么"));
        assertEquals("RUNNING", reply.status());
        for (int i = 0; i < 100 && "RUNNING".equals(reply.status()); i++) {
            Thread.sleep(10);
            reply = sessions.progress(sid, "t1");
        }
        assertEquals("COMPLETED", reply.status());
        assertEquals("AI", reply.mode());
        assertEquals("面馆", reply.cards().getFirst().title());
        assertEquals(reply, sessions.progress(sid, "t1"));
        assertEquals(reply, sessions.turn(sid, ask("西安吃什么")));
        verify(model, times(2)).complete(anyBoolean(), anyList(), anySet(), anyLong());
        verify(tools, times(1)).shops(any());
    }

    private Reply awaitResult(String sid,String id) throws InterruptedException {
        for(int i=0;i<300;i++){
            var result=sessions.progress(sid,id);
            if ("COMPLETED".equals(result.status()) || "FAILED".equals(result.status())) return result;
            Thread.sleep(10);
        }
        throw new AssertionError("unfinished turn");
    }

    @Test void naturalProposalReturnsThroughAgentScope() throws Exception {
        ReflectionTestUtils.setField(sessions,"assistantV2",true);
        when(model.available(Feature.PLUS)).thenReturn(true);
        when(model.mayRenew()).thenReturn(true);
        when(model.complete(eq(false),anyList(),anySet(),anyLong())).thenAnswer(call -> {
            Set<String> allowed=call.getArgument(2);
            assertTrue(allowed.contains("previewPurchase"));
            return new Step("",List.of(new Call("native","previewPurchase",Map.of())));
        });
        String sid=sessions.open(new VoiceSessions.Open(null,"610100",null,null,"PRODUCT","5",
                List.of("turnEventsV1","interruptV1","turnEventsV2"))).sessionId();
        when(lease.publish(7,sid,1,ACTIVE.stamp())).thenReturn(true);
        when(tools.trade(any())).thenReturn(List.of(new Card("ORDER_PREVIEW","5","1","套餐","",9600L,"key",null)));
        sessions.turn(sid,ask("就这款，给我安排两份"));
        var result=awaitResult(sid,"t1");
        assertTrue(result.canTrade(),result.caption());
        verify(tools).trade(argThat(q -> "5".equals(q.targetId()) && q.quantity()==2));
        verify(model,times(1)).complete(anyBoolean(),anyList(),anySet(),anyLong());
    }

    @Test void negativeDecisionIsNotABusinessTool() {
        var no=new Call("decline","declinePreview",Map.of());
        var yes=new Call("yes","previewPurchase",Map.of());
        var scope=Set.of("previewPurchase");
        String body=IntentModel.payload(List.of(Message.text("user","这款怎么买")),scope,ACTIVE.config().inference());
        assertTrue(body.contains("declinePreview"));
        assertTrue(IntentModel.normalizeDecision(new Step("",List.of(no)),scope).calls().isEmpty());
        assertEquals(2,IntentModel.normalizeDecision(new Step("",List.of(no,yes)),scope).calls().size());
        assertFalse(IntentModel.payload(List.of(Message.text("user","推荐套餐")),Set.of("listProducts"),
                ACTIVE.config().inference()).contains("declinePreview"));
    }

    @Test void mixedOrInjectedToolArgumentsCannotPreview() throws Exception {
        ReflectionTestUtils.setField(sessions,"assistantV2",true);
        when(model.available(Feature.PLUS)).thenReturn(true);
        when(model.complete(eq(false),anyList(),anySet(),anyLong()))
                .thenReturn(new Step("",List.of(new Call("native","previewPurchase",Map.of("productId","70")))));
        String sid=sessions.open(new VoiceSessions.Open(null,"610100",null,null,"PRODUCT","5",
                List.of("turnEventsV1","interruptV1","turnEventsV2"))).sessionId();
        sessions.turn(sid,ask("买一份"));
        assertFalse(awaitResult(sid,"t1").canTrade());
        verify(tools,never()).trade(any());
        verify(lease,never()).offline();
    }

    @Test void acceptedBeforeModelThenQuantityUsesSameProduct() throws Exception {
        ReflectionTestUtils.setField(sessions,"assistantV2",true);
        when(model.available(Feature.PLUS)).thenReturn(true);
        when(model.mayRenew()).thenReturn(true);
        when(model.complete(eq(false),anyList(),anySet(),anyLong()))
                .thenReturn(new Step("",List.of(new Call("buy","previewPurchase",Map.of()))));
        var opened=sessions.open(new VoiceSessions.Open(null,"610100",null,null,"PRODUCT","5",
                List.of("turnEventsV1","interruptV1","turnEventsV2")));
        String sid=opened.sessionId();
        when(lease.publish(7,sid,2,ACTIVE.stamp())).thenReturn(true);
        when(tools.trade(any())).thenReturn(List.of(new Card("ORDER_PREVIEW","5","1","双人餐","",9600L,"secret-action",null)));
        assertNotNull(sessions.turn(sid,ask("帮我下个订单")).generation());
        var question=awaitResult(sid,"t1");
        assertTrue(question.caption().contains("几份"),question.caption());
        verify(tools,never()).trade(any());
        sessions.turn(sid,new VoiceSessions.Input("t2","2",1L,null,null,null,null));
        var result=awaitResult(sid,"t2");
        assertTrue(result.canTrade(),result.caption());
        verify(tools).trade(argThat(q -> "BUY".equals(q.op()) && "5".equals(q.targetId()) && q.quantity()==2));
        verify(model,times(1)).complete(anyBoolean(),anyList(),anySet(),anyLong());
        assertFalse(streams.toString().contains("secret-action"));
        verify(lease,never()).offline();
    }

    @Test
    void transactionRequiresBothRealDecisionAndActiveLease() {
        when(model.available(Feature.PLUS)).thenReturn(true);
        when(model.mayRenew()).thenReturn(true);
        when(model.complete(eq(false), anyList(), anySet(), anyLong()))
                .thenReturn(new Step("", List.of(new Call("1", "previewPurchase", Map.of()))));
        var sid =
                sessions.open(
                                new VoiceSessions.Open(
                                        null, "610100", null, null, "PRODUCT", "5", null))
                        .sessionId();
        when(lease.publish(7, sid, 1, ACTIVE.stamp())).thenReturn(false);
        var denied = sessions.turn(sid, ask("买一份"));
        assertFalse(denied.canTrade());
        verify(tools, never()).trade(any());
        when(lease.publish(7, sid, 2, ACTIVE.stamp())).thenReturn(true);
        when(tools.trade(any()))
                .thenReturn(
                        List.of(new Card("ORDER_PREVIEW", "5", "1", "双人餐", "", 9600L, "a", null)));
        var preview =
                sessions.turn(
                        sid, new VoiceSessions.Input("t2", "买一份", 1L, null, null, null, null));
        assertTrue(preview.canTrade());
        assertEquals("a", preview.activeActionId());
        when(model.available(Feature.PLUS)).thenReturn(false);
        assertFalse(sessions.progress(sid, "t2").canTrade());
        verify(lease, atLeastOnce()).revoke(7, sid);
    }

    @Test
    void greetingCanUsePlusWhenFlashUnavailable() {
        when(model.available(Feature.PLUS)).thenReturn(true);
        when(model.complete(eq(false), anyList(), anySet(), anyLong()))
                .thenReturn(new Step("你好呀", List.of()));
        var r = sessions.turn(open(false).sessionId(), ask("你好"));
        assertEquals("AI", r.mode());
        assertEquals("你好呀", r.caption());
        verify(model).complete(eq(false), anyList(), eq(Set.of()), anyLong());
        verify(model, never()).complete(eq(true), anyList(), anySet(), anyLong());
    }

    @Test
    void legacyAllowanceOnlyAppliesToIndependentCapabilities() {
        var budget = mock(StringRedisTemplate.class);
        when(budget.execute(any(RedisScript.class), anyList())).thenReturn(1L, 2L);
        var bean = new IntentModel(budget);
        ReflectionTestUtils.setField(bean, "enabled", true);
        ReflectionTestUtils.setField(bean, "key", "test");
        ReflectionTestUtils.setField(bean, "limit", 1);
        ReflectionTestUtils.setField(bean, "validUntil", "2099-01-01T00:00:00Z");
        var runtime = mock(VoiceRuntime.class);
        when(runtime.policy()).thenReturn(ACTIVE);
        ReflectionTestUtils.setField(bean, "runtime", runtime);
        ReflectionTestUtils.setField(bean, "verified", "ASR,TTS,PLUS,FLASH");
        bean.reserve(Feature.ASR);
        assertThrows(IllegalStateException.class, () -> bean.reserve(Feature.ASR));
        assertFalse(bean.available(Feature.ASR));
        assertTrue(bean.available(Feature.TTS));
        assertFalse(bean.available(Feature.PLUS));
        assertFalse(bean.available(Feature.FLASH));
    }
}
