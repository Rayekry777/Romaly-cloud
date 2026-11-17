package com.roamly.discovery.service;

import com.roamly.discovery.repository.DiscoveryBootstrapRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.roamly.api.discovery.DiscoveryShopSnapshot;
import java.time.LocalDateTime;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Real MySQL/Flyway check for V3/V4 upsert fencing, old-version rejection and safe calibration cleanup. */
@EnabledIfEnvironmentVariable(named = "RUN_DISCOVERY_SQL_INTEGRATION", matches = "true")
class DiscoveryProjectionMysqlIntegrationTest {
    private static final long CURRENT_ID = 8_900_000_000_001L;
    private static final long STALE_ID = 8_900_000_000_002L;
    private static final long CONCURRENT_ID = 8_900_000_000_003L;
    private JdbcTemplate jdbc;
    private DiscoveryBootstrapRepository repository;

    @BeforeEach
    void connectAndMigrate() {
        String url = required("DISCOVERY_VERIFY_DB_URL");
        String user = required("DISCOVERY_VERIFY_DB_USER");
        String password = required("DISCOVERY_VERIFY_DB_PASSWORD");
        Flyway.configure().dataSource(url, user, password).cleanDisabled(true).load().migrate();
        var source = new DriverManagerDataSource(url, user, password);
        jdbc = new JdbcTemplate(source);
        repository = new DiscoveryBootstrapRepository(jdbc);
        deleteFixtures();
    }

    @AfterEach
    void cleanFixtureRows() {
        if (jdbc != null) deleteFixtures();
    }

    @Test
    void realInnoDbRejectsOldVersionAndCleanupDoesNotDeleteRowsProjectedAfterRunStarted() {
        jdbc.update("""
                INSERT INTO shop_discovery_projection
                  (shop_id,name,type_id,category_id,category_name,type_name,city_code,images,address,
                   longitude,latitude,sold,comments,score,status,aggregate_version,occurred_at,projected_at)
                VALUES (?, 'stale',11,1,'美食','咖啡','330100','','地址',120,30,0,0,0,'ACTIVE',1,
                        '2000-01-01 00:00:00','2000-01-01 00:00:00')
                """, STALE_ID);
        jdbc.update("""
                INSERT INTO shop_discovery_projection
                  (shop_id,name,type_id,category_id,category_name,type_name,city_code,images,address,
                   longitude,latitude,sold,comments,score,status,aggregate_version,occurred_at,projected_at)
                VALUES (?, 'new',11,1,'美食','咖啡','330100','','地址',120,30,0,0,0,'ACTIVE',5,
                        '2026-11-05 16:00:00','2000-01-01 00:00:00')
                """, CURRENT_ID);
        DiscoveryBootstrapRepository.Run run = repository.open(
                DiscoveryBootstrapRepository.SHOP_PROJECTION, DiscoveryBootstrapRepository.MERCHANT);
        repository.applyShops(run, List.of(shop(CURRENT_ID, "old", 4)), CURRENT_ID);
        DiscoveryBootstrapRepository.Run finalRun = run.advance(CURRENT_ID);
        jdbc.update("""
                INSERT INTO shop_discovery_projection
                  (shop_id,name,type_id,category_id,category_name,type_name,city_code,images,address,
                   longitude,latitude,sold,comments,score,status,aggregate_version,occurred_at,projected_at)
                VALUES (?, 'concurrent',11,1,'美食','咖啡','330100','','地址',120,30,0,0,0,'ACTIVE',1,
                        CURRENT_TIMESTAMP(6),CURRENT_TIMESTAMP(6))
                """, CONCURRENT_ID);

        int removed = repository.completeShops(finalRun);

        assertEquals("new", jdbc.queryForObject(
                "SELECT name FROM shop_discovery_projection WHERE shop_id=?", String.class, CURRENT_ID));
        assertEquals(5L, jdbc.queryForObject(
                "SELECT aggregate_version FROM shop_discovery_projection WHERE shop_id=?", Long.class, CURRENT_ID));
        assertEquals(1, removed);
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM shop_discovery_projection WHERE shop_id=?", Integer.class, STALE_ID));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM shop_discovery_projection WHERE shop_id=?", Integer.class, CONCURRENT_ID));
    }

    private static DiscoveryShopSnapshot shop(long id, String name, long version) {
        return new DiscoveryShopSnapshot(id, name, 11, 1, "美食", "咖啡", "330100", null,
                "", null, "地址", 120, 30, null, 0, 0, 0, null, "ACTIVE", version,
                LocalDateTime.of(2026, 11, 5, 16, 0));
    }

    private void deleteFixtures() {
        jdbc.update("DELETE FROM shop_discovery_projection WHERE shop_id IN (?,?,?)",
                CURRENT_ID, STALE_ID, CONCURRENT_ID);
        jdbc.update("DELETE FROM discovery_projection_checkpoint WHERE projection_name=? AND source_service=?",
                DiscoveryBootstrapRepository.SHOP_PROJECTION, DiscoveryBootstrapRepository.MERCHANT);
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException(name + " is required");
        return value;
    }
}
