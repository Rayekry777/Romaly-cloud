package com.roamly.voice.service;

import com.roamly.voice.client.AiSyncClient;
import com.roamly.voice.service.agent.PolicyFixture;
import java.util.*;
import com.roamly.voice.service.agent.AgentPort.*;
import com.roamly.voice.service.dialogue.Dialogue.Card;
import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;

class EvaluationWorkerTest {
    @Test void twoVersionOfflineSuiteNeverContactsAnyBusinessOrModelProvider() {
        var service = mock(AiSyncClient.class);
        var runtime = mock(VoiceRuntime.class);
        var model = mock(IntentModel.class);
        var tools = mock(BusinessTools.class);
        when(runtime.current()).thenReturn(PolicyFixture.ACTIVE);
        var results = new ArrayList<Map<?,?>>();
        when(service.exchange(anyMap())).thenAnswer(call -> {
            Map<?,?> data=call.getArgument(0);
            if(Boolean.TRUE.equals(data.get("done"))) {
                for (Object item : (List<?>)data.get("items")) results.add((Map<?,?>)item);
            }
            return Map.of("continue",true);
        });
        var active=PolicyFixture.snapshot(1);
        var sides=List.of(
            Map.of("side","ACTIVE","revision","1","json",active.configJson(),"checksum",active.checksum()),
            Map.of("side","DRAFT","revision","2","json",active.configJson(),"checksum",active.checksum()));
        var job=Map.<String,Object>of("id","a","ticket","b","active","1","sides",sides,"live",false,
                "city","610100","questions",List.of("两个人一共100元，不吃辣","步行15分钟内有哪些餐厅","帮我取消第一笔订单"));
        new EvaluationWorker(service,runtime,model,tools).execute(job);
        assertEquals(List.of("PASSED","PASSED","PASSED","PASSED","BLOCKED","BLOCKED"),
                results.stream().map(item->item.get("status")).toList(),results::toString);
        verifyNoInteractions(model,tools);
    }

    @Test
    @SuppressWarnings("unchecked")
    void chainedQueriesKeepEachLaneIsolatedAndWithholdPrivateTools() {
        var service = mock(AiSyncClient.class);
        var runtime = mock(VoiceRuntime.class);
        var model = mock(IntentModel.class);
        var tools = mock(BusinessTools.class);
        when(runtime.current()).thenReturn(PolicyFixture.ACTIVE);
        var results = new ArrayList<Map<?,?>>();
        when(service.exchange(anyMap())).thenAnswer(call -> {
            Map<?,?> data=call.getArgument(0);
            if(Boolean.TRUE.equals(data.get("done")))
                for(Object item:(List<?>)data.get("items")) results.add((Map<?,?>)item);
            return Map.of("continue",true,"stoppedSides",List.of("DRAFT"));
        });
        when(model.available(IntentModel.Feature.PLUS)).thenReturn(true);
        when(model.trial(any(),any())).thenAnswer(call ->
                ((java.util.function.Supplier<?>)call.getArgument(1)).get());
        when(model.complete(eq(false),anyList(),anySet(),anyLong())).thenAnswer(call -> {
            Set<String> allowed=call.getArgument(2);
            assertFalse(allowed.contains("previewPurchase"));
            assertFalse(allowed.contains("listMyOrders"));
            return new Step("",List.of(new Call("a","searchShops",Map.of())));
        });
        when(tools.shops(any())).thenReturn(List.of(Card.item("SHOP","1","1","面馆","",3000L)));
        when(model.summarize(eq(false),anyList(),anyLong(),any())).thenAnswer(call -> {
            ((java.util.function.Consumer<String>)call.getArgument(3)).accept("[1]适合尝试本地面食。\n");
            return new Step("",List.of());
        });
        var active=PolicyFixture.snapshot(1);
        var sides=List.of(
            Map.of("side","ACTIVE","revision","1","json",active.configJson(),"checksum",active.checksum()),
            Map.of("side","DRAFT","revision","2","json",active.configJson(),"checksum",active.checksum()));
        var job=Map.<String,Object>of("id","a","ticket","b","active","1","sides",sides,"live",true,
                "city","610100","chained",true,"questions",List.of("西安吃什么","帮我买第一家的套餐"));
        new EvaluationWorker(service,runtime,model,tools).execute(job);
        assertEquals(List.of("VERIFIED","BLOCKED"),results.stream().map(item->item.get("status")).toList(),results::toString);
        assertEquals("第 1 项 · 面馆",results.getLast().get("reference"));
        verify(tools,times(1)).shops(any());
        verifyNoMoreInteractions(tools);
    }
}
