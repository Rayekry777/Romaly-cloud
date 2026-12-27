package com.roamly.identity.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.roamly.identity.dto.AgentMemory.*;
import com.roamly.identity.exception.BusinessException;
import com.roamly.identity.repository.AgentMemoryRepository;

import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** 真实事务与内存 SQL 验证用户隔离、去重、显式优先和防回填。 */
class AgentMemoryServiceTest {
    private final AgentLearningFacts facts = mock(AgentLearningFacts.class);
    private final String category = MemoryPolicy.categoryKey("面食");
    private AgentMemoryService memory;
    private JdbcTemplate db;
    private long at;

    @BeforeEach
    void setup() throws Exception {
        var source =
                new DriverManagerDataSource(
                        "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        db = new JdbcTemplate(source);
        String sql =
                Files.readString(
                                Path.of(
                                        "src/main/resources/db/migration/V4__private_agent_memory.sql"),
                                StandardCharsets.UTF_8)
                        .replace(" CHARACTER SET ascii COLLATE ascii_bin", "")
                        .replaceAll("ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='[^']*'", "");
        for (String statement : sql.split(";")) if (!statement.isBlank()) db.execute(statement);
        var store =
                new AgentMemoryRepository(
                        db, new TransactionTemplate(new DataSourceTransactionManager(source)));
        memory = new AgentMemoryService(store, facts);
        at = System.currentTimeMillis() - 5000;
        when(facts.target(anyString(), anyLong())).thenReturn(category);
    }

    @Test
    void retentionAppliesToEvidenceWithoutDeletingHistory() {
        var prior = new MemoryPolicy.Evidence("USED", category, at - java.time.Duration.ofDays(2).toMillis());
        when(facts.used(1)).thenReturn(List.of(prior, prior, prior));
        assertTrue(memory.read(1, 1).isEmpty());
        assertFalse(memory.read(1, 3).isEmpty());
        assertThrows(BusinessException.class, () -> memory.read(1, 366));
    }

    @Test
    void independentEvidenceAndReversalAreComputedFromCurrentFacts() {
        var used = new MemoryPolicy.Evidence("USED", category, at);
        var two = List.of(used, used);
        when(facts.used(1)).thenReturn(two);
        assertTrue(memory.read(1).isEmpty());
        when(facts.used(1)).thenReturn(List.of(used, used, used));
        assertEquals("多推荐", memory.read(1).get("面食"));
        assertTrue(memory.read(2).isEmpty());
        when(facts.used(1)).thenReturn(two);
        assertTrue(memory.read(1).isEmpty());
    }

    @Test
    void duplicateFavoriteAndBrowseNeverCountTwice() {
        assertEquals(List.of("5"), memory.favorite(7, 5, true).shopIds());
        memory.favorite(7, 5, true);
        assertTrue(memory.favorites(8).shopIds().isEmpty());
        Signal signal = new Signal("view_1", "PRODUCT", "77");
        assertTrue(memory.browse(7, signal).accepted());
        assertFalse(memory.browse(7, signal).accepted());
        assertTrue(memory.read(7).isEmpty());
        memory.browse(7, new Signal("view_2", "SHOP", "45"));
        assertEquals("多推荐", memory.read(7).get("面食"));
        memory.favorite(7, 5, false);
        memory.favorite(7, 5, false);
        assertTrue(memory.read(7).isEmpty());
    }

    @Test
    void editWinsAndForgetRejectsReplayIncludingHistoricalConsumption() {
        var used = new MemoryPolicy.Evidence("USED", category, at);
        when(facts.used(9)).thenReturn(List.of(used, used, used));
        var before = memory.view(9);
        var updated = memory.change(9, category, "少推荐", before.version());
        assertEquals("少推荐", memory.read(9).get("面食"));
        assertEquals(
                409,
                assertThrows(
                                BusinessException.class,
                                () -> memory.change(9, category, null, before.version()))
                        .status());
        memory.express(9, "s:2", "我喜欢面食", System.currentTimeMillis());
        assertEquals("少推荐", memory.read(9).get("面食"));
        memory.change(9, category, null, updated.version());
        memory.express(9, "s:3", "我喜欢面食", at);
        assertTrue(memory.read(9).isEmpty());
        assertNull(
                db.queryForObject(
                        "SELECT preference_value FROM user_agent_preference WHERE user_id=9",
                        String.class));
    }

    @Test
    void onlyExplicitWhitelistAndNoPausedBackfill() {
        for (String s : List.of("朋友说我喜欢辣", "我喜欢辣，今天陪朋友", "今天我不吃辣", "如果我喜欢辣", "我喜欢辣吗"))
            assertNull(MemoryPolicy.explicit(s));
        memory.express(2, "s:1", "我不吃辣", at);
        memory.express(2, "s:1", "我喜欢甜品", at + 1);
        assertEquals(Map.of("口味", "不吃辣"), memory.read(2));
        var paused = memory.configure(2, false, memory.view(2).version());
        assertEquals(Map.of("__disabled", "true"), memory.read(2));
        assertFalse(memory.browse(2, new Signal("paused", "SHOP", "4")).accepted());
        memory.favorite(2, 5, true);
        memory.express(2, "s:4", "我喜欢甜品", System.currentTimeMillis());
        var enabled = memory.configure(2, true, memory.view(2).version());
        assertTrue(enabled.version() > paused.version());
        assertEquals(Map.of("口味", "不吃辣"), memory.read(2));
        memory.configure(2, null, enabled.version());
        memory.express(2, "s:4", "我喜欢甜品", at + 1);
        assertTrue(memory.read(2).isEmpty());
        assertEquals(List.of("5"), memory.favorites(2).shopIds());
    }

    @Test
    void invalidOptionsAndForeignEditsAreRejected() {
        memory.express(1, "s:1", "我喜欢咖啡", at);
        String id = memory.view(1).items().getFirst().id();
        assertThrows(BusinessException.class, () -> memory.change(1, id, "任意文本", 1));
        assertThrows(BusinessException.class, () -> memory.change(2, id, "少推荐", 0));
        assertEquals("多推荐", memory.read(1).get("咖啡"));
    }
}
