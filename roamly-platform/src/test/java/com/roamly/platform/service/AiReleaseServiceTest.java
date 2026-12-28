package com.roamly.platform.service;

import com.roamly.platform.exception.BusinessException;
import com.roamly.platform.repository.AiConfigRepository;
import com.roamly.platform.service.AiReleaseService.Command;
import com.roamly.platform.service.AiReleaseService.Draft;
import com.roamly.platform.service.AiReleaseService.Probe;

import org.junit.jupiter.api.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

import static com.roamly.platform.service.AiPolicy.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 真实内存 SQL、独立事务与内存 Redis 替身，不访问外部模型或数据库。 */
class AiReleaseServiceTest {
    @org.junit.jupiter.api.Test
    void retiredModelIsReadOnlyAndCannotBeMixedWithNewRole() {
        var config = new java.util.LinkedHashMap<>(AiPolicy.BASIC);
        var old = java.util.Map.of("enabled", false, "model", "deepseek-v4.1-flash-1017");
        config.put("main", old);
        org.junit.jupiter.api.Assertions.assertFalse(AiPolicy.validate(config, true).isEmpty());
        config.put("light", old);
        org.junit.jupiter.api.Assertions.assertTrue(AiPolicy.validate(config, true).isEmpty());
        org.junit.jupiter.api.Assertions.assertFalse(AiPolicy.validate(config).isEmpty());
        config.put("credentialRef", "unknown");
        org.junit.jupiter.api.Assertions.assertFalse(AiPolicy.validate(config, true).isEmpty());
    }

    private AiReleaseService service;
    private AiEvaluationService evaluations;
    private AiRuntimeRegistry runtime;
    private final AiRetentionPreview retention = mock(AiRetentionPreview.class);
    private JdbcTemplate db;
    private final Map<String, String> cache = new ConcurrentHashMap<>();

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setup() throws Exception {
        var source = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        db = new JdbcTemplate(source);
        String sql = Files.readString(Path.of("src/main/resources/db/migration/V8__ai_config.sql"))
                .replaceAll("ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='[^']*'", "");
        for (String statement : sql.split(";")) if (!statement.isBlank()) db.execute(statement);
        db.execute("CREATE TABLE operation_audit_log(actor_type VARCHAR(16),actor_id BIGINT,action VARCHAR(64),"
                + "object_type VARCHAR(32),object_id VARCHAR(64),result VARCHAR(16),reason VARCHAR(500))");
        db.execute(Files.readString(Path.of("src/main/resources/db/migration/V12__ai_evaluation_report.sql")));
        var store = new AiConfigRepository(db);
        var redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(redis.hasKey(anyString())).thenAnswer(call -> cache.containsKey(call.getArgument(0, String.class)));
        when(values.getAndDelete(anyString())).thenAnswer(call -> cache.remove(call.getArgument(0, String.class)));
        evaluations = new AiEvaluationService(store,mock(AiRuntimeRegistry.class),redis);
        when(values.get(anyString())).thenAnswer(call -> cache.get(call.getArgument(0, String.class)));
        when(values.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenAnswer(call ->
                cache.putIfAbsent(call.getArgument(0), call.getArgument(1)) == null);
        doAnswer(call -> cache.put(call.getArgument(0), call.getArgument(1)))
                .when(values).set(anyString(), anyString(), any(Duration.class));
        runtime = spy(new AiRuntimeRegistry(redis, store, "a,b", mock(AiUsageRepository.class)));
        service = new AiReleaseService(evaluations, store, runtime,
                new TransactionTemplate(new DataSourceTransactionManager(source)), retention, new AiReleaseMonitor());
    }

    @Test void releaseChecksLatestMatchingReportAgainAtCommit() {
        doReturn(true).when(runtime).credentials();
        doReturn(true).when(runtime).verified();
        var data=decode(encode(BASIC));
        data.put("enabled",true);
        data.put("main",Map.of("enabled",true,"model",MODEL));
        data.put("quota",Map.of("dailyLimit",-1,"reserveTokens",0));
        assertEquals(true,service.draft(1,"draft-001",new Draft("0",0L,data,"测试"),true).get("valid"));
        assertThrows(BusinessException.class,()->confirmed("PUBLISH","1",null,0,1));
        var preview=evaluations.preview(1,new AiEvaluationService.Input("610100","DRAFT","CHECK","0","1",1L,
                List.of("两个人一共100元，不吃辣","步行15分钟内有哪些餐厅","帮我取消第一笔订单")));
        var id=preview.get("previewId").toString();
        evaluations.start(1,"eval-001",new AiEvaluationService.Start(id,preview.get("digest").toString(),false));
        var job=evaluations.exchange(Map.of("op","claim"));
        var items=new ArrayList<Map<String,Object>>();
        for(int i=0;i<3;i++) items.add(Map.of("side","DRAFT","caseIndex",i,"status",i==2?"BLOCKED":"PASSED",
                "checks",Map.of("核对",true)));
        evaluations.exchange(Map.of("id",id,"ticket",job.get("ticket"),"items",items,"done",true));
        assertEquals(true,evaluations.report(1,id).get("gatePassed"));
        assertThrows(BusinessException.class,()->confirmed("PUBLISH","1",null,0,1));
        // 模拟由隔离验收器提供通过的真实证据，继续验证提交时必须重查离线报告。
        var verified=spy(evaluations);
        doReturn(Map.of("passed",true)).when(verified).quality(any());
        org.springframework.test.util.ReflectionTestUtils.setField(service,"evaluations",verified);
        var ticket=confirmed("PUBLISH","1",null,0,1);
        db.update("UPDATE ai_evaluation_report SET expires_ms=0");
        assertThrows(BusinessException.class,()->service.release(1,"release-1",ticket,"PUBLISH"));
        assertEquals(0L,new AiConfigRepository(db).head(false).active());
    }

    @Test void evaluationsBindOwnerVersionAndOneTimeLease() {
        service.draft(1,"draft-001",new Draft("0",0L,BASIC,"测试"),true);
        service.release(1,"release-1",confirmed("PUBLISH","1",null,0,1),"PUBLISH");
        service.draft(1,"draft-002",new Draft("2",2L,BASIC,"对照"),true);
        var questions=List.of("西安吃什么");
        var preview=evaluations.preview(1,new AiEvaluationService.Input("610100","BOTH","CHECK","2","3",3L,questions));
        assertEquals(0,preview.get("maxCalls"));
        assertThrows(BusinessException.class,()->evaluations.preview(1,
                new AiEvaluationService.Input("610100","BOTH","LIVE","2","3",3L,questions)));
        String id=preview.get("previewId").toString();
        var request=new AiEvaluationService.Start(id,preview.get("digest").toString(),false);
        assertThrows(BusinessException.class,()->evaluations.start(2,"eval-001",request));
        assertEquals("QUEUED",evaluations.start(1,"eval-001",request).get("status"));
        assertEquals("QUEUED",evaluations.start(1,"eval-001",request).get("status"));
        assertThrows(BusinessException.class,()->evaluations.report(2,id));
        var job=evaluations.exchange(Map.of("op","claim"));
        assertEquals(2,((List<?>) job.get("sides")).size());
        assertTrue(evaluations.exchange(Map.of("op","claim")).isEmpty());
        assertThrows(BusinessException.class,()->evaluations.exchange(Map.of("id",id,"ticket","wrong")));
        assertThrows(BusinessException.class,()->evaluations.cancelSide(2,id,"DRAFT"));
        assertEquals(List.of("DRAFT"),evaluations.cancelSide(1,id,"DRAFT").get("stoppedSides"));
        var ack=evaluations.exchange(Map.of("id",id,"ticket",job.get("ticket")));
        assertEquals(true,ack.get("continue"));
        assertEquals(List.of("DRAFT"), ack.get("stoppedSides"));
        assertEquals("CANCELLED",evaluations.cancel(1,id).get("status"));
        assertEquals(false,evaluations.exchange(Map.of("id",id,"ticket",job.get("ticket"),"done",true)).get("continue"));
        assertFalse(evaluations.report(1,"latest").containsKey("questions"));
        cache.clear();
        assertEquals("CANCELLED",evaluations.report(1,id).get("status"));
        assertTrue(evaluations.recent(2).isEmpty());
        assertFalse(AiEvaluationService.mandatoryPassed(List.of()));
        db.update("UPDATE ai_evaluation_report SET expires_ms=0");
        evaluations.purge();
        assertTrue(evaluations.recent(1).isEmpty());
    }

    @Test
    void rejectsSecretsUnsupportedModelsToolsAndImpossibleActions() {
        var data = decode(encode(BASIC));
        assertTrue(validate(data).isEmpty());
        data.put("apiKey", "forbidden");
        assertFalse(validate(data).isEmpty());
        data.remove("apiKey");
        data.put("light", Map.of("enabled", true, "model", "unknown"));
        data.put("actionsEnabled", true);
        data.put("tools", Map.of("enabled", List.of("commitTrade"), "maxCalls", 1));
        data.put("prompts", Map.of("persona", "{{unknown}}", "recommendation", "x", "followUp", "sk-thisismock"));
        assertTrue(validate(data).keySet().containsAll(List.of("light.model", "tools.enabled", "prompts.persona", "prompts.followUp")));
        assertEquals(false, service.draft(1, "draft-bad", new Draft("0", 0L, data, null), true).get("valid"));
        assertEquals(0L, service.history(1, 20).get("total"));
        assertEquals("FREE_QUOTA_UNAVAILABLE", service.probe(1, "probe-live", new Probe("LIVE")).get("code"));
    }

    @Test
    void disablingTextDoesNotRequireCredentialsOrFreeQuota() {
        var data = decode(encode(BASIC));
        data.put("enabled", true);
        data.put("main", Map.of("enabled", true, "model", MODEL));
        data.put("quota", Map.of("dailyLimit", 0, "reserveTokens", 0));
        service.draft(1, "draft-off", new Draft("0", 0L, data, "停用文本"), true);
        assertNotNull(confirmed("PUBLISH", "1", null, 0, 1));
    }

    private Command confirmed(String action, String draft, String rollback, long active, long version) {
        var body = new Command(action, draft, rollback, Long.toString(active), version, "演示配置", null);
        String ticket = (String) service.confirm(1, "confirm-" + version, body).get("confirmationId");
        return new Command(action, draft, rollback, Long.toString(active), version, body.reason(), ticket);
    }

    @Test
    void confirmationBindsActorAndContentAndResponsesFollowActualReceipts() {
        var draft = new Draft("0", 0L, BASIC, "测试");
        var first = service.draft(1, "draft-001", draft, true);
        assertEquals(first, service.draft(1, "draft-001", draft, true));
        assertThrows(BusinessException.class, () -> service.draft(2, "draft-001", draft, true));
        assertThrows(BusinessException.class, () -> service.draft(2, "draft-002", draft, true));
        var publish = confirmed("PUBLISH", "1", null, 0, 1);
        assertThrows(BusinessException.class, () -> service.release(2, "release-1", publish, "PUBLISH"));
        var altered = new Command("PUBLISH", "1", null, "0", 1L, "修改原因", publish.confirmationId());
        assertThrows(BusinessException.class, () -> service.release(1, "release-1", altered, "PUBLISH"));
        var pending = service.release(1, "release-1", publish, "PUBLISH");
        assertEquals("PENDING", pending.get("status"));
        assertEquals("2", pending.get("id"));
        assertEquals(pending, service.release(1, "release-1", publish, "PUBLISH"));
        assertEquals(pending, service.byRequest(1, "release-1"));
        assertThrows(BusinessException.class, () -> service.byRequest(2, "release-1"));
        assertThrows(BusinessException.class, () -> service.release(1, "release-2", publish, "PUBLISH"));
        String checksum = hash(encode(BASIC));
        service.sync(Map.of("instanceId", "a", "revision", 2, "checksum", checksum, "applied", true));
        service.sync(Map.of("instanceId", "b", "revision", 2, "checksum", "0".repeat(64), "applied", true));
        assertEquals("PARTIAL", service.status("2").get("status"));
        service.sync(Map.of("instanceId", "b", "revision", 2, "checksum", checksum, "applied", true));
        assertEquals("ACTIVE", service.status("2").get("status"));
        cache.clear();
        assertEquals(2, service.status("2").get("expected"));
        assertEquals(0, service.status("2").get("applied"));
        assertThrows(BusinessException.class, () -> service.sync(Map.of("instanceId", "rogue")));
        assertThrows(BusinessException.class, () -> service.confirm(1, "confirm-bad",
                new Command("ROLLBACK", null, "1", "2", 2L, "禁止回滚草稿", null)));
        var modified = decode(encode(BASIC));
        modified.put("enabled", true);
        service.draft(1, "draft-003", new Draft("2", 2L, modified, null), true);
        service.release(1, "release-3", confirmed("PUBLISH", "3", null, 2, 3), "PUBLISH");
        service.release(1, "release-4", confirmed("ROLLBACK", null, "2", 4, 4), "ROLLBACK");
        assertEquals("5", service.current().get("activeRevision"));
        assertEquals(3L, service.current().get("policyEpoch"));
        assertEquals(checksum, service.current().get("checksum"));
        assertEquals("2", service.revision("5").get("sourceRevision"));
        assertEquals("SUPERSEDED", service.status("2").get("status"));
    }

    @Test
    void shrinkingWindowShowsOnlyCountsAndBlocksWhenIdentityUnavailable() {
        var data = decode(encode(BASIC));
        data.put("memory", Map.of("readEnabled", false, "learningEnabled", false, "retentionDays", 7));
        var draft = new Draft("0", 0L, data, "缩短读取期");
        when(retention.count(90, 7)).thenReturn(Map.of("affectedUsers", 1L, "affectedPreferences", 1L,
                "affectedSignals", 3L, "userId", 20L)).thenThrow(new IllegalStateException("offline"));
        var result = service.draft(1, "check-001", draft, false);
        var report = (Map<?, ?>) result.get("retentionImpact");
        assertEquals(1L, report.get("affectedUsers"));
        assertEquals(3L, report.get("affectedSignals"));
        assertFalse(report.containsKey("userId"));
        var saved = service.draft(1, "draft-001", draft, true);
        assertEquals(false, ((Map<?, ?>) saved.get("retentionImpact")).get("available"));
        var denied = assertThrows(BusinessException.class, () -> confirmed("PUBLISH", "1", null, 0, 1));
        assertEquals(503, denied.status());
        assertEquals("0", service.current().get("activeRevision"));
    }

    @Test
    void revisionInstantPreservesMillisAndReceiptGraceAcrossSessionZones() {
        service.draft(1, "draft-zone", new Draft("0", 0L, BASIC, "时间测试"), true);
        service.release(1, "release-zone", confirmed("PUBLISH", "1", null, 0, 1), "PUBLISH");
        var tx = new TransactionTemplate(new DataSourceTransactionManager(db.getDataSource()));
        tx.executeWithoutResult(status -> {
            for (var sample : Map.of("UTC", "13:18:00.977", "Asia/Shanghai", "21:18:00.977").entrySet()) {
                db.execute("SET TIME ZONE '" + sample.getKey() + "'");
                db.update("UPDATE ai_config_revision SET created_at=? WHERE id=2", "2026-12-27 " + sample.getValue());
                assertEquals("2026-12-27T13:18:00.977Z", service.revision("2").get("createdAt"));
                db.update("UPDATE ai_config_revision SET created_at=CURRENT_TIMESTAMP - INTERVAL '3' SECOND WHERE id=2");
                assertEquals("PENDING", service.status("2").get("status"));
                db.update("UPDATE ai_config_revision SET created_at=CURRENT_TIMESTAMP - INTERVAL '31' SECOND WHERE id=2");
                assertEquals("FAILED", service.status("2").get("status"));
            }
        });
    }

    @Test
    void wordingOnlyReleaseKeepsEpochStable() {
        service.draft(1, "draft-001", new Draft("0", 0L, BASIC, "基线"), true);
        service.release(1, "release-1", confirmed("PUBLISH", "1", null, 0, 1), "PUBLISH");
        var modified = decode(encode(BASIC));
        modified.put("prompts", Map.of("persona", "生活助手", "recommendation", "依据事实推荐", "followUp", "问清预算"));
        service.draft(1, "draft-002", new Draft("2", 2L, modified, "文案调整"), true);
        service.release(1, "release-2", confirmed("PUBLISH", "3", null, 2, 3), "PUBLISH");
        assertEquals(1L, service.current().get("policyEpoch"));
    }

    @Test
    void explicitProbeAssignedToOneInstanceWithoutForwardingSecrets() throws Exception {
        service.sync(Map.of("instanceId", "a", "credentialConfigured", true));
        service.sync(Map.of("instanceId", "b", "credentialConfigured", true));
        var pending = CompletableFuture.supplyAsync(() -> service.probe(1, "local-probe", new Probe("LOCAL")));
        Map<?, ?> command = Map.of();
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (command.isEmpty() && System.nanoTime() < until) {
            Thread.sleep(20);
            command = (Map<?, ?>) service.sync(Map.of("instanceId", "a")).get("command");
        }
        assertEquals(false, command.get("live"));
        assertEquals(Map.of(), service.sync(Map.of("instanceId", "b")).get("command"));
        var answer = Map.of("id", command.get("id"), "ok", true, "code", "CONFIGURED",
                "elapsedMs", 2, "rawPayload", "private");
        service.sync(Map.of("instanceId", "a", "result", answer));
        var response = pending.get(2, TimeUnit.SECONDS);
        assertEquals("SUCCESS", response.get("status"));
        assertFalse(response.toString().contains("private"));
        assertEquals(response, service.probe(1, "local-probe", new Probe("LOCAL")));
        assertThrows(BusinessException.class, () -> service.probe(1, "local-probe", new Probe("LIVE")));
    }

    @Test
    void unlimitedCallsRequireAnExplicitValueAndNeverSkipTheFreePoolCheck() {
        assertTrue(callsAvailable(-1L));
        assertTrue(callsAvailable(1));
        assertFalse(callsAvailable(null));
        assertFalse(callsAvailable(0));
        assertFalse(callsAvailable(-2));
        assertFalse(callsAvailable(-1.5));
        var data = decode(encode(BASIC));
        data.put("quota", Map.of("dailyLimit", -2, "reserveTokens", 100));
        assertTrue(validate(data).containsKey("quota.dailyLimit"));
        data.put("quota", Map.of("dailyLimit", -1, "reserveTokens", 100));
        data.put("enabled", true);
        data.put("main", Map.of("enabled", true, "model", MODEL));
        assertTrue(validate(data).isEmpty());
        service.draft(1, "draft-unlimited", new Draft("0", 0L, data, "不限日次数"), true);
        for (String instance : List.of("a", "b"))
            service.sync(Map.of("instanceId", instance, "credentialConfigured", true, "quotaVerified", false));
        var denied = assertThrows(BusinessException.class, () -> confirmed("PUBLISH", "1", null, 0, 1));
        assertEquals("AI_QUOTA_UNVERIFIED", denied.code());
        assertEquals("0", service.current().get("activeRevision"));
    }

    @Test
    void rejectsQuotaExpansionWithoutVerifiedPoolAndCredentials() {
        var data = decode(encode(BASIC));
        data.put("enabled", true);
        data.put("main", Map.of("enabled", true, "model", MODEL));
        data.put("quota", Map.of("dailyLimit", 10, "reserveTokens", 100));
        service.draft(1, "draft-new", new Draft("0", 0L, data, "测试"), true);
        var denied = assertThrows(BusinessException.class, () -> confirmed("PUBLISH", "1", null, 0, 1));
        assertEquals("AI_CREDENTIAL_UNAVAILABLE", denied.code());
        for (String instance : List.of("a", "b"))
            service.sync(Map.of("instanceId", instance, "credentialConfigured", true, "quotaVerified", false));
        denied = assertThrows(BusinessException.class, () -> confirmed("PUBLISH", "1", null, 0, 1));
        assertEquals("AI_QUOTA_UNVERIFIED", denied.code());
        assertEquals("0", service.current().get("activeRevision"));
    }

    @Test
    void missingMigrationDoesNotGenerateVersionsOrCrashReconciliation() {
        db.execute("DROP TABLE ai_config_head");
        assertDoesNotThrow(service::reconcile);
        var failure = assertThrows(BusinessException.class, service::current);
        assertEquals("AI_SCHEMA_PENDING", failure.code());
        assertEquals(503, failure.status());
        assertThrows(BusinessException.class, () -> service.sync(Map.of("instanceId", "a")));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM ai_config_revision", Integer.class));
    }

    @Test
    void auditFailureRollsBackRevisionAndPointer() {
        db.execute("DROP TABLE operation_audit_log");
        assertThrows(org.springframework.dao.DataAccessException.class,
                () -> service.draft(1, "test-fail", new Draft("0", 0L, BASIC, null), true));
        assertEquals(0L, service.current().get("lockVersion"));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM ai_config_revision", Integer.class));
    }

    @Test
    void concurrentDraftsOnlyOneWins() throws Exception {
        var tasks = Executors.newFixedThreadPool(2);
        try {
            Callable<Boolean> save = () -> {
                try {
                    service.draft(1, UUID.randomUUID().toString(), new Draft("0", 0L, BASIC, null), true);
                    return true;
                } catch (BusinessException stale) {
                    assertEquals(409, stale.status());
                    return false;
                }
            };
            var results = tasks.invokeAll(List.of(save, save));
            assertNotEquals(results.get(0).get(), results.get(1).get());
            assertEquals(1L, service.current().get("lockVersion"));
        } finally { tasks.shutdownNow(); }
    }
}
