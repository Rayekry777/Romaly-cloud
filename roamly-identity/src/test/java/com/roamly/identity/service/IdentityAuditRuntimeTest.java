package com.roamly.identity.service;

import com.roamly.identity.event.IdentityAuditWriter;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.roamly.api.event.DomainEvent;
import com.roamly.infrastructure.event.JdbcOutbox;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 在真实identity数据库验证事务完成、独立持久化和限定事件领取，不调用平台。 */
@EnabledIfEnvironmentVariable(named="RUN_IDENTITY_INTEGRATION",matches="true")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class IdentityAuditRuntimeTest {
    @Autowired IdentityAdminAuditService audit;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager manager;
    @MockitoSpyBean IdentityAuditWriter writer;
    JsonNode payload(String marker) {
        String value=jdbc.queryForObject("SELECT payload FROM event_outbox WHERE event_type='AdminAuditRecorded' AND payload->>'$.objectId'=?",String.class,marker);
        return JsonMapper.builder().build().readTree(value);
    }
    long count(String marker) { return jdbc.queryForObject("SELECT COUNT(*) FROM event_outbox WHERE payload->>'$.objectId'=?",Long.class,marker); }
    @Test void auditWaitsForCommitAndRollbackUsesOriginalReasonRules() {
        String success=UUID.randomUUID().toString(),rollback=UUID.randomUUID().toString(),failed=UUID.randomUUID().toString();
        var tx=new TransactionTemplate(manager);
        tx.executeWithoutResult(status->{audit.record(1L,"ADMIN_LOGIN","ADMIN_USER",success,"SUCCEEDED",null);assertEquals(0,count(success));});
        assertEquals("SUCCEEDED",payload(success).path("result").asString());
        tx.executeWithoutResult(status->{audit.record(1L,"ADMIN_PASSWORD_CHANGE","ADMIN_USER",rollback,"SUCCEEDED",null);assertEquals(0,count(rollback));status.setRollbackOnly();});
        assertEquals("FAILED",payload(rollback).path("result").asString());assertEquals("业务事务已回滚",payload(rollback).path("reason").asString());
        tx.executeWithoutResult(status->{audit.record(null,"ADMIN_LOGIN","ADMIN_USER",failed,"FAILED","x".repeat(700));status.setRollbackOnly();});
        assertEquals("x".repeat(500),payload(failed).path("reason").asString());assertTrue(payload(failed).path("actorId").isNull());
    }
    @Test void auditPersistenceFailureDoesNotRollbackBusinessCommit() {
        String marker="audit-fault-"+UUID.randomUUID().toString().substring(0,8);
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("injected audit failure")).when(writer).store(any());
        try {
            new TransactionTemplate(manager).executeWithoutResult(status->{
                jdbc.update("INSERT INTO admin_user(username,password_hash,display_name,role,status,force_password_change,version) VALUES (?,'fixture-unused','审计故障验收','PLATFORM_ADMIN','DISABLED',1,0)",marker);
                audit.record(1L,"ADMIN_USER_CREATE","ADMIN_USER",marker,"SUCCEEDED",null);
            });
        } finally { reset(writer); }
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM admin_user WHERE username=?",Long.class,marker));assertEquals(0,count(marker));
    }
    @Test void scopedOutboxClaimDoesNotTakeForeignEventsAndStaleLeaseCannotConfirm() {
        var outbox=new JdbcOutbox(jdbc,manager);var json=JsonMapper.builder().build();
        String type="AuditTest"+UUID.randomUUID().toString().replace("-","");
        String id=UUID.randomUUID().toString(),other=UUID.randomUUID().toString();
        new TransactionTemplate(manager).executeWithoutResult(status->{
            outbox.append(new DomainEvent(id,type,"TEST",id,0,Instant.now(),id,"roamly-test",json.createObjectNode()),"roamly.domain-event",null);
            outbox.append(new DomainEvent(other,type,"TEST",other,0,Instant.now(),other,"roamly-other",json.createObjectNode()),"roamly.domain-event",null);
        });
        var first=outbox.claim(Duration.ofSeconds(30),"roamly-test",type);assertEquals(id,first.event().eventId());
        assertNull(outbox.claim(Duration.ofSeconds(30),"roamly-test",type));
        jdbc.update("UPDATE event_outbox SET lease_until=CURRENT_TIMESTAMP(6)-INTERVAL 1 SECOND WHERE event_id=?",id);
        var next=outbox.claim(Duration.ofSeconds(30),"roamly-test",type);
        assertFalse(outbox.confirm(first));assertTrue(outbox.confirm(next));
        assertEquals("PENDING",jdbc.queryForObject("SELECT delivery_state FROM event_outbox WHERE event_id=?",String.class,other));
        jdbc.update("UPDATE event_outbox SET available_at='2099-01-01' WHERE event_id=?",other);
    }
}
