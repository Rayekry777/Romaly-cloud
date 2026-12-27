package com.roamly.voice.service;

import com.roamly.api.identity.AgentHistory.*;
import com.roamly.voice.client.ConversationClient;
import com.roamly.voice.exception.BusinessException;
import com.roamly.voice.service.dialogue.Dialogue.Card;
import com.roamly.voice.service.dialogue.Dialogue.State;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.mockito.ArgumentCaptor;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 仅用本地客户端替身验证换设备续聊的白名单与版本。 */
class ConversationHistoryTest {
    private final ConversationClient client = mock(ConversationClient.class);
    private final ConversationHistory history =
            new ConversationHistory(client, mock(StringRedisTemplate.class, RETURNS_DEEP_STUBS));

    @Test
    void rebindsTheOriginalShopsWithoutReplayingTransactionCredentials() {
        var s = new State();
        s.owner = "11";
        s.sessionId = UUID.randomUUID().toString();
        String id = UUID.randomUUID().toString();
        var shops = List.of(new DisplayCard("SHOP","51","51","同盛祥","",4800L),
                new DisplayCard("SHOP","52","52","贾三","",3200L));
        var filters = new Filters(2,100,false,true,1,"52",null);
        var result = new Snapshot("610100",1,1,new Content("西安晚餐", shops, filters), shops);
        when(client.lookup("Bearer owner",new Lookup(id,1,true))).thenReturn(result);
        history.restore(s,"Bearer owner",id,1L);
        assertEquals("52",s.shops.get(1).id());
        assertEquals("610100",s.cityCode);
        assertEquals(100,s.budget);
        assertEquals(2,s.people);
        assertNull(s.pending);
        assertNull(s.shops.get(1).actionId());
        when(client.begin(eq("Bearer owner"),any())).thenReturn(new Accepted(2,2,true));
        assertTrue(history.begin(s,"Bearer owner","new","第二家还有双人套餐吗",null));
        assertEquals(2,s.historyRevision);
        assertEquals(2,s.historyGeneration);
        when(client.save(eq("Bearer owner"),any())).thenReturn(true);
        var submitted = new Card("BUY","1","52","购买","确认",9900L,"private-action","expires");
        history.save(s,"Bearer owner","new",4,"请点击确认",List.of(submitted),"COMPLETED");
        var captured = ArgumentCaptor.forClass(Progress.class);
        verify(client).save(eq("Bearer owner"),captured.capture());
        var sent = captured.getValue();
        assertTrue(sent.content().cards().isEmpty());
        assertEquals("DONE",sent.status());
        assertEquals(2,sent.generation());
        when(client.lookup("Bearer owner",new Lookup(id,2,false))).thenReturn(result);
        assertEquals(409,assertThrows(BusinessException.class,()->history.check(s,"Bearer owner")).status());
    }

    @Test
    void temporarySessionNeverContactsHistory() {
        var s = new State();
        assertTrue(history.begin(s,"Bearer owner","t1","测试",null));
        history.save(s,"Bearer owner","t1",1,"餐厅",List.of(),"COMPLETED");
        history.check(s,"Bearer owner");
        verifyNoInteractions(client);
    }
}
