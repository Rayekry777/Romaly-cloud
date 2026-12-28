package com.roamly.identity.service;

import com.roamly.api.identity.AgentHistory.*;
import com.roamly.identity.exception.BusinessException;
import com.roamly.identity.repository.AgentHistoryRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 用实际迁移和独立的 H2/MySQL 兼容数据库验证跨设备会话，不依赖外部服务。 */
class AgentHistoryServiceTest {
    private AgentHistoryService service;
    private JdbcTemplate db;
    private StringRedisTemplate redis;
    private String id;
    private final EpisodeRedis episodes = mock(EpisodeRedis.class, RETURNS_DEEP_STUBS);

    @BeforeEach
    void open() throws Exception {
        db = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", ""));
        String ddl = Files.readString(Path.of("src/main/resources/db/migration/V5__agent_conversation_history.sql"))
                .replaceAll(" CHARACTER SET ascii COLLATE ascii_bin", "")
                .replaceAll(" ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='[^']*'", "");
        for (String statement : ddl.split(";")) if (!statement.isBlank()) db.execute(statement);
        redis = mock(StringRedisTemplate.class, RETURNS_DEEP_STUBS);
        service = new AgentHistoryService(new AgentHistoryRepository(db), redis, episodes, 30);
        id = service.create(11, new Create("initial", "610100")).conversationId();
    }

    private Progress output(String turn, long generation, int seq, String status, String text) {
        var cards = List.of(new DisplayCard("SHOP", "2", "2", "贾三", "人均", 3200L),
                new DisplayCard("ORDER", "99", null, "私有订单", "券码", null));
        return new Progress(id, turn, generation, seq, status, new Content(text, cards,
                new Filters(2, 100, false, true, 1, "2", null)));
    }

    @Test
    void ownerIdempotencyAndRestorableContextAreIndependentOfSession() {
        assertEquals(id, service.create(11, new Create("initial", "610100")).conversationId());
        assertNotEquals(id, service.create(22, new Create("initial", "610100")).conversationId());
        assertTrue(service.list(11, null, 20).items().isEmpty());
        var question = new Start(id, 0, "t1", "手机号13811112222，吃什么", null);
        assertTrue(service.begin(11, question).accepted());
        assertFalse(service.begin(11, question).accepted());
        assertEquals(404, assertThrows(BusinessException.class, () -> service.messages(22,id,null,20)).status());
        assertEquals(409, assertThrows(BusinessException.class,
                () -> service.begin(11,new Start(id,0,"t2","重复",null))).status());
        service.save(11, output("t1",1,3,"GENERATING","热汤"));
        service.save(11, output("t1",1,2,"GENERATING","过时片段"));
        assertEquals("热汤", service.messages(11,id,null,1).items().get(0).text());
        var done = output("t1",1,4,"DONE","看第二家");
        service.save(11,done);
        service.save(11,done);
        var page = service.messages(11,id,null,1);
        assertEquals(2L, page.nextBefore());
        assertEquals(1, page.items().get(0).cards().size());
        assertEquals("贾三", page.items().get(0).cards().get(0).title());
        assertFalse(service.messages(11,id,page.nextBefore(),1).items().get(0).text().contains("138"));
        assertFalse(service.list(11,null,20).items().get(0).title().contains("138"));
        var restored = service.lookup(11,new Lookup(id,1,true));
        assertEquals("2", restored.shops().get(0).id());
        assertEquals(100, restored.latest().filters().budget());
        assertEquals(2L,service.rename(11,id,new Rename("西安晚餐",1L)).revision());
        assertEquals(409,assertThrows(BusinessException.class, () -> service.delete(11,id,1)).status());
    }

    @Test
    void replacementKeepsPrefixAndDeletedConversationCannotBeResurrected() {
        service.begin(11,new Start(id,0,"t1","西安吃什么",null));
        service.save(11,output("t1",1,1,"GENERATING","推荐"));
        assertThrows(BusinessException.class, () -> service.begin(11,new Start(id,1,"t2","换一家",null)));
        service.begin(11,new Start(id,1,"t2","换一家","t1"));
        assertThrows(BusinessException.class, () -> service.save(11,output("t1",1,2,"DONE","迟到")));
        var old = service.messages(11,id,null,30).items().get(1);
        assertEquals("STOPPED",old.status());
        assertEquals("推荐",old.text());
        String session = UUID.randomUUID().toString();
        when(redis.opsForSet().members("roamly-cloud:voice:history:11:" + id)).thenReturn(Set.of(session));
        service.delete(11,id,2);
        String episode = UUID.nameUUIDFromBytes(("episode:" + id).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        verify(episodes.template()).execute(any(org.springframework.data.redis.core.script.RedisScript.class),
                eq(List.of("ai:cloud:eval:{episodes}:recent","ai:cloud:eval:{episodes}:deleted:"+episode)),eq(episode));
        verify(redis).delete("roamly-cloud:voice:{assistant-lease}:11:" + session);
        verify(redis).delete("roamly-cloud:voice:{" + session + "}:state");
        assertThrows(BusinessException.class,() -> service.save(11,output("t2",2,5,"DONE","迟到")));
        assertThrows(BusinessException.class,() -> service.create(11,new Create("initial","610100")));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM agent_conversation_message",Integer.class));
        assertEquals("",db.queryForObject("SELECT title FROM agent_conversation",String.class));
    }

    @Test
    void paginationAndExpiryAreScopedToTheCurrentUser() {
        service.begin(11,new Start(id,0,"t1","西安吃什么",null));
        String next = service.create(11,new Create("next","610100")).conversationId();
        service.begin(11,new Start(next,0,"t2","吃什么",null));
        var first = service.list(11,null,1);
        var second = service.list(11,first.nextCursor(),1);
        assertNotEquals(first.items().get(0).conversationId(),second.items().get(0).conversationId());
        assertNull(second.nextCursor());
        db.update("UPDATE agent_conversation SET expires_at=1");
        assertThrows(BusinessException.class, () -> service.lookup(11,new Lookup(id,1,true)));
        service.cleanExpired();
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM agent_conversation_message",Integer.class));
        db.update("UPDATE agent_conversation SET expires_at=1");
        service.cleanExpired();
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM agent_conversation",Integer.class));
    }
}
