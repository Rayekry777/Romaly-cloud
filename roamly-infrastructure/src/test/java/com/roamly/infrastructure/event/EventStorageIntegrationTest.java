package com.roamly.infrastructure.event;

import com.roamly.api.event.DomainEvent;

import static org.junit.jupiter.api.Assertions.*;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Real InnoDB tests for atomicity, concurrency and fencing; no broker or Seata runtime is mocked into success. */
@EnabledIfEnvironmentVariable(named="RUN_EVENT_STORAGE_INTEGRATION",matches="true")
class EventStorageIntegrationTest {
    final JsonMapper json=JsonMapper.builder().build();
    final Set<String> ownedEvents=ConcurrentHashMap.newKeySet();
    JdbcTemplate jdbc;
    TransactionTemplate tx;
    JdbcOutbox outbox;
    JdbcInbox inbox;
    JdbcCommandDeduplication commands;
    @BeforeEach void connect() {
        var dataSource=new DriverManagerDataSource("jdbc:mysql://127.0.0.1:"+System.getenv("VERIFY_DB_PORT")+
                "/roamly_platform?allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=Asia/Shanghai",
                "roamly_platform",System.getenv("PLATFORM_DB_PASSWORD"));
        jdbc=new JdbcTemplate(dataSource);
        var manager=new DataSourceTransactionManager(dataSource);
        tx=new TransactionTemplate(manager); outbox=new JdbcOutbox(jdbc,manager);
        inbox=new JdbcInbox(jdbc,manager); commands=new JdbcCommandDeduplication(jdbc,manager);
    }
    @AfterEach void retainButQuarantineOnlyThisTestsEvents() {
        ownedEvents.forEach(id->jdbc.update("UPDATE event_outbox SET available_at='2099-01-01 00:00:00' WHERE event_id=?",id));
    }
    DomainEvent event() {
        String id=UUID.randomUUID().toString(); ownedEvents.add(id);
        return new DomainEvent(id,"StorageVerification","Test",id,1,Instant.now(),"test-trace","platform",json.readTree("{\"test\":true}"));
    }
    void append(DomainEvent event,String xid) { tx.executeWithoutResult(status->outbox.append(event,"roamly.domain-event",xid)); }

    @Test void rolledBackBusinessDataNeverLeavesAnOutboxRow() {
        var event=event();
        assertThrows(IllegalStateException.class,()->outbox.append(event,"roamly.domain-event",null));
        assertThrows(IllegalStateException.class,()->tx.executeWithoutResult(status->{
            outbox.append(event,"roamly.domain-event",null); throw new IllegalStateException("branch failed");
        }));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM event_outbox WHERE event_id=?",Integer.class,event.eventId()));
    }
    @Test void unknownGlobalOutcomeIsHeldAndRollbackIsNeverPublished() {
        var committed=event(); String xid=UUID.randomUUID().toString(); append(committed,xid);
        assertNull(outbox.claim(Duration.ofSeconds(5)));
        assertThrows(IllegalArgumentException.class,()->outbox.resolveGlobalOutcome(xid,null,"unknown"));
        assertNull(outbox.claim(Duration.ofSeconds(5)));
        assertEquals(1,outbox.resolveGlobalOutcome(xid,JdbcOutbox.GlobalOutcome.COMMITTED,"explicit-test-commit-evidence"));
        var delivery=outbox.claim(Duration.ofSeconds(5)); assertEquals(committed.eventId(),delivery.event().eventId());
        assertTrue(outbox.confirm(delivery)); assertFalse(outbox.confirm(delivery));
        assertEquals(0,outbox.resolveGlobalOutcome(xid,JdbcOutbox.GlobalOutcome.ROLLED_BACK,"late-conflicting-result"));
        var rollback=event(); String rollbackXid=UUID.randomUUID().toString(); append(rollback,rollbackXid);
        outbox.resolveGlobalOutcome(rollbackXid,JdbcOutbox.GlobalOutcome.ROLLED_BACK,"explicit-test-rollback-evidence");
        assertNull(outbox.claim(Duration.ofSeconds(5)));
        assertEquals("CANCELLED",jdbc.queryForObject("SELECT delivery_state FROM event_outbox WHERE event_id=?",String.class,rollback.eventId()));
    }
    @Test void seataCoordinatorPersistsExplicitEvidenceAndHoldsQueryFailure() {
        var committed=event(); String commitXid=UUID.randomUUID().toString(); append(committed,commitXid);
        var commitResult=new SeataOutboxOutcomeCoordinator(xid->"Committed",
                new SeataGlobalOutcomeResolver(outbox)).reconcile(commitXid);
        assertEquals(SeataGlobalOutcomeResolver.Resolution.COMMITTED,commitResult.resolution());
        Map<String,Object> commitRow=jdbc.queryForMap(
                "SELECT global_outcome,outcome_evidence FROM event_outbox WHERE event_id=?",committed.eventId());
        assertEquals("COMMITTED",commitRow.get("global_outcome"));
        assertTrue(commitRow.get("outcome_evidence").toString().startsWith("seata-tc-query;status=Committed;observedAt="));
        var delivery=outbox.claim(Duration.ofSeconds(5)); assertEquals(committed.eventId(),delivery.event().eventId());
        assertTrue(outbox.confirm(delivery));

        var rolledBack=event(); String rollbackXid=UUID.randomUUID().toString(); append(rolledBack,rollbackXid);
        var rollbackResult=new SeataOutboxOutcomeCoordinator(xid->"TimeoutRollbacked",
                new SeataGlobalOutcomeResolver(outbox)).reconcile(rollbackXid);
        assertEquals(SeataGlobalOutcomeResolver.Resolution.ROLLED_BACK,rollbackResult.resolution());
        assertEquals("CANCELLED",jdbc.queryForObject(
                "SELECT delivery_state FROM event_outbox WHERE event_id=?",String.class,rolledBack.eventId()));

        var held=event(); String heldXid=UUID.randomUUID().toString(); append(held,heldXid);
        var heldResult=new SeataOutboxOutcomeCoordinator(xid->{throw new TimeoutException("TC unavailable");},
                new SeataGlobalOutcomeResolver(outbox)).reconcile(heldXid);
        assertEquals(SeataGlobalOutcomeResolver.ObservedStatus.QUERY_FAILED,heldResult.observedStatus());
        assertEquals("UNKNOWN",jdbc.queryForObject(
                "SELECT global_outcome FROM event_outbox WHERE event_id=?",String.class,held.eventId()));
    }
    @Test void recoveryBatchResolvesEachDistinctXidAndCanBeRepeatedSafely() {
        String commitXid=UUID.randomUUID().toString(); var commitA=event(); var commitB=event();
        String rollbackXid=UUID.randomUUID().toString(); var rollback=event();
        String heldXid=UUID.randomUUID().toString(); var held=event();
        append(commitA,commitXid); append(commitB,commitXid); append(rollback,rollbackXid); append(held,heldXid);
        for(String eventId:List.of(commitA.eventId(),commitB.eventId(),rollback.eventId(),held.eventId()))
            jdbc.update("UPDATE event_outbox SET created_at='2000-01-01 00:00:00' WHERE event_id=?",eventId);
        Map<String,String> statuses=Map.of(commitXid,"Committed",rollbackXid,"TimeoutRollbacked",heldXid,"Begin");
        var coordinator=new SeataOutboxOutcomeCoordinator(
                xid->statuses.getOrDefault(xid,"UnKnown"),new SeataGlobalOutcomeResolver(outbox));
        var batch=new SeataOutboxOutcomeRecovery(outbox,coordinator).recover(Duration.ZERO,100);

        assertEquals(1,batch.committed()); assertEquals(1,batch.rolledBack()); assertTrue(batch.held()>=1);
        assertEquals(2,jdbc.queryForObject(
                "SELECT COUNT(*) FROM event_outbox WHERE global_xid=? AND global_outcome='COMMITTED'",Integer.class,commitXid));
        assertEquals("CANCELLED",jdbc.queryForObject(
                "SELECT delivery_state FROM event_outbox WHERE event_id=?",String.class,rollback.eventId()));
        assertEquals("UNKNOWN",jdbc.queryForObject(
                "SELECT global_outcome FROM event_outbox WHERE event_id=?",String.class,held.eventId()));
        assertEquals(SeataGlobalOutcomeResolver.Resolution.ALREADY_RESOLVED,coordinator.reconcile(commitXid).resolution());
        assertEquals(SeataGlobalOutcomeResolver.Resolution.HELD,coordinator.reconcile(heldXid).resolution());
    }
    @Test void expiredPublisherCannotConfirmOrRescheduleANewerLease() throws Exception {
        var event=event(); append(event,null);
        var stale=outbox.claim(Duration.ofMillis(100));
        Thread.sleep(160);
        var current=outbox.claim(Duration.ofSeconds(5));
        assertEquals(event.eventId(),current.event().eventId());
        assertNotEquals(stale.leaseToken(),current.leaseToken());
        assertFalse(outbox.confirm(stale)); assertFalse(outbox.retry(stale,Duration.ZERO));
        assertTrue(outbox.confirm(current));
        assertEquals(2,jdbc.queryForObject("SELECT attempts FROM event_outbox WHERE event_id=?",Integer.class,event.eventId()));
    }
    @Test void consumerFailureRollsBackDedupAndConcurrentReplayAppliesEffectOnce() throws Exception {
        var event=event(); var effectEvent=event(); String consumer="test-"+UUID.randomUUID();
        assertThrows(IllegalStateException.class,()->inbox.consume(consumer,event,()->{
            outbox.append(effectEvent,"roamly.domain-event",null); throw new IllegalStateException("effect failed");
        }));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM event_consumption WHERE consumer_name=?",Integer.class,consumer));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM event_outbox WHERE event_id=?",Integer.class,effectEvent.eventId()));
        var starts=new CountDownLatch(1); var effects=new AtomicInteger();
        try(var executor=Executors.newFixedThreadPool(6)) {
            List<Future<Boolean>> futures=new ArrayList<>();
            for(int i=0;i<6;i++) futures.add(executor.submit(()->{
                starts.await();return inbox.consume(consumer,event,()->{outbox.append(effectEvent,"roamly.domain-event",null);effects.incrementAndGet();});
            }));
            starts.countDown(); int accepted=0; for(var future:futures) if(future.get(15,TimeUnit.SECONDS)) accepted++;
            assertEquals(1,accepted);assertEquals(1,effects.get());
        }
    }
    @Test void commandConcurrencyPreservesOneResponseAndRejectsChangedFingerprint() throws Exception {
        var event=event();String key=UUID.randomUUID().toString();String fingerprint="a".repeat(64);
        var effects=new AtomicInteger(); var starts=new CountDownLatch(1);
        try(var executor=Executors.newFixedThreadPool(6)) {
            List<Future<String>> futures=new ArrayList<>();
            for(int i=0;i<6;i++) futures.add(executor.submit(()->{
                starts.await(); return commands.execute("trade","ReserveStock",key,fingerprint,()->{
                    effects.incrementAndGet();outbox.append(event,"roamly.domain-event",null);return json.readTree("{\"reserved\":1}");
                }).toString();
            }));
            starts.countDown();for(var future:futures) assertEquals("{\"reserved\":1}",future.get(15,TimeUnit.SECONDS));
        }
        assertEquals(1,effects.get());
        assertThrows(JdbcCommandDeduplication.FingerprintConflict.class,()->commands.execute("trade","ReserveStock",key,"b".repeat(64),()->json.nullNode()));
    }
}
