package com.roamly.verification;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.apache.seata.core.context.RootContext;
import org.apache.seata.core.model.GlobalStatus;
import org.apache.seata.rm.datasource.DataSourceProxy;
import org.apache.seata.tm.api.GlobalTransaction;
import org.apache.seata.tm.api.GlobalTransactionContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.UUID;

@SpringBootApplication(exclude = DataSourceAutoConfiguration.class)
public class SeataProbeApplication {
    public static void main(String[] args) {
        ConfigurableApplicationContext context = SpringApplication.run(SeataProbeApplication.class, args);
        int code = SpringApplication.exit(context);
        System.exit(code);
    }

    @Component
    static final class ProbeRunner implements CommandLineRunner {
        private final String jdbcA;
        private final String jdbcB;
        private final String passwordA;
        private final String passwordB;

        ProbeRunner(@Value("${ray.probe.jdbc-a}") String jdbcA,
                    @Value("${ray.probe.jdbc-b}") String jdbcB,
                    @Value("${ray.probe.password-a}") String passwordA,
                    @Value("${ray.probe.password-b}") String passwordB) {
            this.jdbcA = jdbcA;
            this.jdbcB = jdbcB;
            this.passwordA = passwordA;
            this.passwordB = passwordB;
        }

        @Override
        public void run(String... args) throws Exception {
            String runId = UUID.randomUUID().toString();
            long successId = positiveId();
            long rollbackId = positiveId();
            try (HikariDataSource rawA = raw(jdbcA, "roamly_seata_probe_a", passwordA);
                 HikariDataSource rawB = raw(jdbcB, "roamly_seata_probe_b", passwordB)) {
                JdbcTemplate directA = new JdbcTemplate(rawA);
                JdbcTemplate directB = new JdbcTemplate(rawB);
                JdbcTemplate branchA = new JdbcTemplate(new DataSourceProxy(rawA));
                JdbcTemplate branchB = new JdbcTemplate(new DataSourceProxy(rawB));
                seed(directA, successId, runId, "SUCCESS", 100);
                seed(directB, successId, runId, "SUCCESS", 100);
                seed(directA, rollbackId, runId, "ROLLBACK", 200);
                seed(directB, rollbackId, runId, "ROLLBACK", 200);

                Scenario success = commit(branchA, branchB, successId);
                require(value(directA, successId) == 101 && value(directB, successId) == 101,
                        "Committed values do not match");
                Scenario rollback = rollbackOnSecondResourceFailure(branchA, branchB, rollbackId);
                require(value(directA, rollbackId) == 200 && value(directB, rollbackId) == 200,
                        "Rollback values do not match");
                require(directA.queryForObject("SELECT COUNT(*) FROM undo_log", Integer.class) == 0,
                        "Probe A undo_log was not cleared");
                require(directB.queryForObject("SELECT COUNT(*) FROM undo_log", Integer.class) == 0,
                        "Probe B undo_log was not cleared");

                System.out.printf("SEATA_PROBE_RESULT={\"runId\":\"%s\",\"successId\":\"%d\",\"successXid\":\"%s\",\"successStatus\":\"%s\",\"successQueriedStatus\":\"%s\",\"rollbackId\":\"%d\",\"rollbackXid\":\"%s\",\"rollbackStatus\":\"%s\",\"rollbackQueriedStatus\":\"%s\",\"failureType\":\"%s\"}%n",
                        runId, successId, success.xid(), success.status(), success.queriedStatus(),
                        rollbackId, rollback.xid(), rollback.status(), rollback.queriedStatus(), rollback.failureType());
            }
        }

        private static Scenario commit(JdbcTemplate a, JdbcTemplate b, long id) throws Exception {
            GlobalTransaction transaction = GlobalTransactionContext.createNew();
            transaction.begin(30_000, "roamly-probe-success");
            String xid = transaction.getXid();
            require(xid != null && xid.equals(RootContext.getXID()), "Success XID was not bound");
            try {
                require(a.update("UPDATE probe_entry SET value=value+1 WHERE id=?", id) == 1, "Probe A update failed");
                require(b.update("UPDATE probe_entry SET value=value+1 WHERE id=?", id) == 1, "Probe B update failed");
                transaction.commit();
                GlobalStatus status = transaction.getLocalStatus();
                require(status == GlobalStatus.Committed, "Unexpected commit status: " + status);
                GlobalStatus queried = GlobalTransactionContext.reload(xid).getStatus();
                require(queried == GlobalStatus.Committed || queried == GlobalStatus.Finished,
                        "Unexpected queried commit status: " + queried);
                return new Scenario(xid, status.name(), queried.name(), null);
            } catch (Exception error) {
                if (transaction.getLocalStatus() == GlobalStatus.Begin) transaction.rollback();
                throw error;
            }
        }

        private static Scenario rollbackOnSecondResourceFailure(JdbcTemplate a, JdbcTemplate b, long id) throws Exception {
            GlobalTransaction transaction = GlobalTransactionContext.createNew();
            transaction.begin(30_000, "roamly-probe-rollback");
            String xid = transaction.getXid();
            require(xid != null && xid.equals(RootContext.getXID()), "Rollback XID was not bound");
            String failureType;
            try {
                require(a.update("UPDATE probe_entry SET value=value+1 WHERE id=?", id) == 1, "Probe A update failed");
                require(b.update("UPDATE probe_entry SET value=value+1 WHERE id=?", id) == 1, "Probe B update failed");
                b.update("UPDATE missing_probe_table SET value=value+1 WHERE id=?", id);
                throw new IllegalStateException("Expected SQL failure was not raised");
            } catch (Exception expected) {
                failureType = expected.getClass().getSimpleName();
                transaction.rollback();
            }
            GlobalStatus status = transaction.getLocalStatus();
            require(status == GlobalStatus.Rollbacked, "Unexpected rollback status: " + status);
            GlobalStatus queried = GlobalTransactionContext.reload(xid).getStatus();
            require(queried == GlobalStatus.Rollbacked || queried == GlobalStatus.Finished,
                    "Unexpected queried rollback status: " + queried);
            return new Scenario(xid, status.name(), queried.name(), failureType);
        }

        private static HikariDataSource raw(String url, String user, String password) {
            HikariConfig config = new HikariConfig();
            config.setJdbcUrl(url);
            config.setUsername(user);
            config.setPassword(password);
            config.setMaximumPoolSize(3);
            config.setMinimumIdle(0);
            config.setConnectionTimeout(5_000);
            config.setPoolName(user);
            return new HikariDataSource(config);
        }

        private static void seed(JdbcTemplate jdbc, long id, String runId, String scenario, int value) {
            jdbc.update("INSERT INTO probe_entry(id,run_id,scenario,value) VALUES (?,?,?,?)", id, runId, scenario, value);
        }

        private static int value(JdbcTemplate jdbc, long id) {
            return jdbc.queryForObject("SELECT value FROM probe_entry WHERE id=?", Integer.class, id);
        }

        private static long positiveId() {
            return UUID.randomUUID().getMostSignificantBits() & Long.MAX_VALUE;
        }

        private static void require(boolean condition, String message) {
            if (!condition) throw new IllegalStateException(message);
        }

        private record Scenario(String xid, String status, String queriedStatus, String failureType) {}
    }
}
