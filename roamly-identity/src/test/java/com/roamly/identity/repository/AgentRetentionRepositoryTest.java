package com.roamly.identity.repository;

import com.roamly.identity.job.AgentRetentionMaintenance;
import com.roamly.identity.repository.AgentRetentionRepository.Window;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.*;
import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** 在隔离 H2 库中验证精确边界、本人编辑、收藏和防回填约束。 */
class AgentRetentionRepositoryTest {
    @Test
    void previewDoesNotMutateAndExplicitCommandHonorsWindowAndRecentEdits() throws Exception {
        var source = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        var db = new JdbcTemplate(source);
        String sql = Files.readString(Path.of("src/main/resources/db/migration/V4__private_agent_memory.sql"))
                .replace(" CHARACTER SET ascii COLLATE ascii_bin", "")
                .replaceAll("ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='[^']*'", "");
        for (String statement : sql.split(";")) if (!statement.isBlank()) db.execute(statement);
        var memory = new AgentMemoryRepository(db, new TransactionTemplate(new DataSourceTransactionManager(source)));
        var retention = new AgentRetentionRepository(db, memory);
        long at = System.currentTimeMillis() - 5000;
        long old = at - Duration.ofDays(10).toMillis();
        memory.save(1, "automatic", "x", "SPEECH", 0, old);
        memory.save(1, "manual", "y", "USER", 0, old);
        memory.save(2, "older", "x", "SPEECH", 0, at - Duration.ofDays(100).toMillis());
        memory.save(2, "recent", "x", "SPEECH", 0, at);
        memory.record(1, "VIEW", "a", "food", old, 30);
        memory.record(1, "FAVORITE", "b", "food", old, 30);
        memory.record(2, "VIEW", "c", "food", old, 30);
        memory.favorite(1, 10, true, old);
        var window = new Window(90, 7, at);
        var counts = Map.of("affectedUsers", 2L, "affectedPreferences", 1L, "affectedSignals", 3L);
        assertEquals(counts, retention.preview(window));
        var task = new AgentRetentionMaintenance(retention);
        var date = "--memory-as-of=" + Instant.ofEpochMilli(at);
        task.run(new DefaultApplicationArguments(date, "--memory-from-days=90", "--memory-to-days=7"));
        assertEquals(counts, retention.preview(window));
        assertThrows(IllegalArgumentException.class, () -> task.run(new DefaultApplicationArguments(
                date, "--memory-from-days=90", "--memory-to-days=7", "--memory-confirm-count=2")));
        task.run(new DefaultApplicationArguments(date, "--memory-from-days=90", "--memory-to-days=7", "--memory-confirm-count=4"));
        assertEquals(0L, retention.preview(window).get("affectedUsers"));
        assertEquals(0, retention.clearBatch(window));
        assertEquals(1L, memory.state(1).version());
        assertTrue(memory.saved(1).stream().anyMatch(p -> p.key().equals("manual") && "y".equals(p.value())));
        assertTrue(memory.saved(1).stream().anyMatch(p -> p.key().equals("automatic") && p.value() == null));
        assertEquals(2, memory.saved(2).size());
        assertEquals(List.of("10"), memory.favorites(1));
        assertFalse(memory.record(1, "VIEW", "a", "food", old, 30));
    }
}
