package com.roamly.verification;

import com.roamly.infrastructure.event.SeataGlobalOutcomeResolver;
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
        private static final SeataStatusSourceAdapter STATUS_SOURCE = new SeataStatusSourceAdapter();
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
            long timeoutId = positiveId();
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
                seed(directA, timeoutId, runId, "TIMEOUT", 300);
                seed(directB, timeoutId, runId, "TIMEOUT", 300);

                Scenario success = commit(branchA, branchB, successId);
                require(value(directA, successId) == 101 && value(directB, successId) == 101,
                        "Committed values do not match");
                Scenario rollback = rollbackOnSecondResourceFailure(branchA, branchB, rollbackId);
                require(value(directA, rollbackId) == 200 && value(directB, rollbackId) == 200,
                        "Rollback values do not match");
                Scenario timeout = timeoutRollback(branchA, branchB, directA, directB, timeoutId);
                require(value(directA, timeoutId) == 300 && value(directB, timeoutId) == 300,
                        "Timeout rollback values do not match");
                require(directA.queryForObject("SELECT COUNT(*) FROM undo_log", Integer.class) == 0,
                        "Probe A undo_log was not cleared");
                require(directB.queryForObject("SELECT COUNT(*) FROM undo_log", Integer.class) == 0,
                        "Probe B undo_log was not cleared");

                System.out.printf("SEATA_PROBE_RESULT={\"runId\":\"%s\",\"successId\":\"%d\",\"successXid\":\"%s\",\"successStatus\":\"%s\",\"successFirstQueriedStatus\":\"%s\",\"successQueriedStatus\":\"%s\",\"successQueryTerminal\":%s,\"rollbackId\":\"%d\",\"rollbackXid\":\"%s\",\"rollbackStatus\":\"%s\",\"rollbackFirstQueriedStatus\":\"%s\",\"rollbackQueriedStatus\":\"%s\",\"rollbackQueryTerminal\":%s,\"failureType\":\"%s\",\"timeoutId\":\"%d\",\"timeoutXid\":\"%s\",\"timeoutStatus\":\"%s\",\"timeoutFirstQueriedStatus\":\"%s\",\"timeoutQueriedStatus\":\"%s\",\"timeoutQueryTerminal\":%s}%n",
                        runId, successId, success.xid(), success.status(), success.firstQueriedStatus(), success.queriedStatus(), success.queryTerminal(),
                        rollbackId, rollback.xid(), rollback.status(), rollback.firstQueriedStatus(), rollback.queriedStatus(), rollback.queryTerminal(), rollback.failureType(),
                        timeoutId, timeout.xid(), timeout.status(), timeout.firstQueriedStatus(), timeout.queriedStatus(), timeout.queryTerminal());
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
                QueryOutcome queried = awaitQueriedStatus(xid, true);
                require(queried.terminal(), "Commit result query did not reach a terminal state");
                return new Scenario(xid, status.name(), queried.first().name(), queried.last().name(), true, null);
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
            QueryOutcome queried = awaitQueriedStatus(xid, false);
            return new Scenario(xid, status.name(), queried.first().name(), queried.last().name(), queried.terminal(), failureType);
        }

        private static Scenario timeoutRollback(JdbcTemplate a, JdbcTemplate b,
                                                JdbcTemplate directA, JdbcTemplate directB,
                                                long id) throws Exception {
            GlobalTransaction transaction = GlobalTransactionContext.createNew();
            transaction.begin(1_000, "roamly-probe-timeout");
            String xid = transaction.getXid();
            require(xid != null && xid.equals(RootContext.getXID()), "Timeout XID was not bound");
            GlobalStatus first = null;
            GlobalStatus last = GlobalStatus.Begin;
            try {
                require(a.update("UPDATE probe_entry SET value=value+1 WHERE id=?", id) == 1, "Probe A timeout update failed");
                require(b.update("UPDATE probe_entry SET value=value+1 WHERE id=?", id) == 1, "Probe B timeout update failed");
                for (int attempt = 0; attempt < 900; attempt++) {
                    last = queriedStatus(xid);
                    if (first == null) first = last;
                    boolean restored = value(directA, id) == 300 && value(directB, id) == 300;
                    boolean terminal = last == GlobalStatus.TimeoutRollbacked || last == GlobalStatus.Finished;
                    if (restored && terminal)
                        return new Scenario(xid, "TimeoutRollbacked", first.name(), last.name(), true, null);
                    require(last == GlobalStatus.Begin || last == GlobalStatus.TimeoutRollbacking
                                    || last == GlobalStatus.TimeoutRollbackRetrying || last == GlobalStatus.TimeoutRollbacked
                                    || last == GlobalStatus.Finished,
                            "Unexpected timeout status: " + last);
                    Thread.sleep(100);
                }
                throw new IllegalStateException("Timed out waiting for coordinator-driven rollback; last status=" + last);
            } finally {
                if (xid.equals(RootContext.getXID())) RootContext.unbind();
            }
        }

        private static QueryOutcome awaitQueriedStatus(String xid, boolean commit) throws Exception {
            GlobalStatus first = null;
            for (int attempt = 0; attempt < 100; attempt++) {
                GlobalStatus current = queriedStatus(xid);
                if (first == null) first = current;
                if (current == GlobalStatus.Finished
                        || commit && current == GlobalStatus.Committed
                        || !commit && current == GlobalStatus.Rollbacked) {
                    return new QueryOutcome(first, current, true);
                }
                boolean progressing = commit
                        ? current == GlobalStatus.AsyncCommitting || current == GlobalStatus.Committing
                            || current == GlobalStatus.CommitRetrying
                        : current == GlobalStatus.Rollbacking || current == GlobalStatus.RollbackRetrying;
                require(progressing, "Unexpected queried " + (commit ? "commit" : "rollback") + " status: " + current);
                Thread.sleep(100);
            }
            GlobalStatus last = queriedStatus(xid);
            return new QueryOutcome(first, last, false);
        }

        private static GlobalStatus queriedStatus(String xid) throws Exception {
            String rawStatus = STATUS_SOURCE.queryStatusName(xid);
            SeataGlobalOutcomeResolver.ObservedStatus mapped =
                    SeataGlobalOutcomeResolver.ObservedStatus.fromSeataName(rawStatus);
            require(mapped != SeataGlobalOutcomeResolver.ObservedStatus.UNKNOWN || "UnKnown".equals(rawStatus),
                    "Seata status mapper does not recognize: " + rawStatus);
            return GlobalStatus.valueOf(rawStatus);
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

        private record QueryOutcome(GlobalStatus first, GlobalStatus last, boolean terminal) {}
        private record Scenario(String xid, String status, String firstQueriedStatus,
                                String queriedStatus, boolean queryTerminal, String failureType) {}
    }
}
