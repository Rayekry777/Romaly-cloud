package com.roamly.identity.event;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.roamly.api.event.DomainEvent;
import com.roamly.api.platform.AuditAppendCommand;
import com.roamly.api.platform.AuditReceipt;
import com.roamly.api.identity.AdminSessionInvalidatedEvent;
import com.roamly.clients.platform.PlatformAuditClient;
import com.roamly.infrastructure.event.JdbcOutbox;
import com.roamly.infrastructure.event.RocketMqEventTransport;
import java.time.*;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** 固定事件ID/载荷、错误不确认与租约过期回执处理的单元验证。 */
class IdentityAuditPublisherTest {
    final JdbcOutbox outbox=mock(JdbcOutbox.class);
    final PlatformAuditClient client=mock(PlatformAuditClient.class);
    final IdentityAuditPublisher publisher=new IdentityAuditPublisher(outbox,client);
    final AuditAppendCommand command=new AuditAppendCommand("ADMIN","1","ADMIN_LOGIN","ADMIN_USER","1","SUCCEEDED",null,null);
    JdbcOutbox.Delivery delivery() {
        String id=UUID.randomUUID().toString();
        return new JdbcOutbox.Delivery(new DomainEvent(id,"AdminAuditRecorded","AUDIT_COMMAND",id,0,Instant.now(),id,"roamly-identity",
            JsonMapper.builder().build().valueToTree(command)),"roamly.domain-event",UUID.randomUUID().toString());
    }
    @Test void failedTransportRetainsOriginalPayloadAndSuccessfulRetryConfirms() {
        var d=delivery();when(outbox.claim(Duration.ofSeconds(30),"roamly-identity","AdminAuditRecorded")).thenReturn(d);
        when(client.append(eq(d.event().eventId()),eq(command),eq(d.event().traceId()),anyString()))
            .thenThrow(new IllegalStateException("transport unavailable")).thenReturn(new AuditReceipt("99"));
        when(outbox.confirm(d)).thenReturn(true);
        assertTrue(publisher.publishNext());verify(outbox).retry(d,Duration.ofSeconds(5));verify(outbox,never()).confirm(any());
        assertTrue(publisher.publishNext());verify(client,times(2)).append(eq(d.event().eventId()),eq(command),eq(d.event().traceId()),anyString());verify(outbox).confirm(d);
    }
    @Test void malformedReceiptNeverConfirmsDelivery() {
        var d=delivery();when(outbox.claim(any(),eq("roamly-identity"),eq("AdminAuditRecorded"))).thenReturn(d);
        when(client.append(anyString(),any(),anyString(),anyString())).thenReturn(new AuditReceipt(null));
        assertEquals(IdentityAuditPublisher.PublishResult.RETAINED,publisher.publishNextResult());
        verify(outbox).retry(d,Duration.ofSeconds(5));verify(outbox,never()).confirm(any());
    }
    @Test void expiredLeaseIsNotReportedAsConfirmedOrRewritten() {
        var d=delivery();when(outbox.claim(any(),eq("roamly-identity"),eq("AdminAuditRecorded"))).thenReturn(d);
        when(client.append(anyString(),any(),anyString(),anyString())).thenReturn(new AuditReceipt("99"));
        when(outbox.confirm(d)).thenReturn(false);
        assertEquals(IdentityAuditPublisher.PublishResult.RETAINED,publisher.publishNextResult());
        verify(outbox).confirm(d);verify(outbox,never()).retry(any(),any());
    }
    @Test void missingEndpointDuringRollbackRetriesButConflictingPayloadNeedsReview() {
        var d=delivery();when(outbox.claim(any(),eq("roamly-identity"),eq("AdminAuditRecorded"))).thenReturn(d);
        var missing=mock(feign.FeignException.class);when(missing.status()).thenReturn(404);
        var conflict=mock(feign.FeignException.class);when(conflict.status()).thenReturn(409);
        when(client.append(anyString(),any(),anyString(),anyString())).thenThrow(missing).thenThrow(conflict);
        publisher.publishNext();verify(outbox).retry(d,Duration.ofSeconds(5));
        publisher.publishNext();verify(outbox).retry(d,Duration.ofHours(1));verify(outbox,never()).confirm(any());
    }

    @Test void rocketMqModeConfirmsAfterBrokerAcceptsAndSkipsHttp() throws Exception {
        var producer=mock(org.apache.rocketmq.client.producer.DefaultMQProducer.class);
        var accepted=mock(org.apache.rocketmq.client.producer.SendResult.class);
        when(accepted.getSendStatus()).thenReturn(org.apache.rocketmq.client.producer.SendStatus.SEND_OK);
        when(producer.send(any(org.apache.rocketmq.common.message.Message.class))).thenReturn(accepted);
        var d=delivery();when(outbox.claim(any(),eq("roamly-identity"),eq("AdminAuditRecorded"))).thenReturn(d);
        when(outbox.confirm(d)).thenReturn(true);
        var rocketPublisher=new IdentityAuditPublisher(outbox,client,new RocketMqEventTransport(producer));
        assertEquals(IdentityAuditPublisher.PublishResult.CONFIRMED,rocketPublisher.publishNextResult());
        verify(producer).send(any(org.apache.rocketmq.common.message.Message.class));
        verify(outbox).confirm(d);verify(client,never()).append(anyString(),any(),anyString(),anyString());
    }

    @Test void rocketMqModePublishesSessionInvalidationWhenAuditQueueIsEmpty() throws Exception {
        var producer=mock(org.apache.rocketmq.client.producer.DefaultMQProducer.class);
        var accepted=mock(org.apache.rocketmq.client.producer.SendResult.class);
        when(accepted.getSendStatus()).thenReturn(org.apache.rocketmq.client.producer.SendStatus.SEND_OK);
        when(producer.send(any(org.apache.rocketmq.common.message.Message.class))).thenReturn(accepted);
        String id=UUID.randomUUID().toString();
        var payload=new AdminSessionInvalidatedEvent("7","ACCOUNT_DISABLED");
        var d=new JdbcOutbox.Delivery(new DomainEvent(id,"AdminSessionInvalidated","AdminSession","7",1,
            Instant.now(),id,"roamly-identity",JsonMapper.builder().build().valueToTree(payload)),
            "roamly.domain-event",UUID.randomUUID().toString());
        when(outbox.claim(any(),eq("roamly-identity"),eq("AdminAuditRecorded"))).thenReturn(null);
        when(outbox.claim(any(),eq("roamly-identity"),eq("AdminSessionInvalidated"))).thenReturn(d);
        when(outbox.confirm(d)).thenReturn(true);
        var rocketPublisher=new IdentityAuditPublisher(outbox,client,new RocketMqEventTransport(producer));

        assertEquals(IdentityAuditPublisher.PublishResult.CONFIRMED,rocketPublisher.publishNextResult());

        verify(producer).send(any(org.apache.rocketmq.common.message.Message.class));
        verify(outbox).confirm(d);
        verifyNoInteractions(client);
    }

    @Test void rocketMqModePublishesRegistrationWhenEarlierQueuesAreEmpty() throws Exception {
        var producer=mock(org.apache.rocketmq.client.producer.DefaultMQProducer.class);
        var accepted=mock(org.apache.rocketmq.client.producer.SendResult.class);
        when(accepted.getSendStatus()).thenReturn(org.apache.rocketmq.client.producer.SendStatus.SEND_OK);
        when(producer.send(any(org.apache.rocketmq.common.message.Message.class))).thenReturn(accepted);
        String id=UUID.randomUUID().toString();
        var d=new JdbcOutbox.Delivery(new DomainEvent(id,"UserRegistered","User","7",1,
            Instant.now(),id,"roamly-identity",JsonMapper.builder().build().valueToTree(
                java.util.Map.of("userId","7"))),"roamly.domain-event",UUID.randomUUID().toString());
        when(outbox.claim(any(),eq("roamly-identity"),eq("AdminAuditRecorded"))).thenReturn(null);
        when(outbox.claim(any(),eq("roamly-identity"),eq("AdminSessionInvalidated"))).thenReturn(null);
        when(outbox.claim(any(),eq("roamly-identity"),eq("UserRegistered"))).thenReturn(d);
        when(outbox.confirm(d)).thenReturn(true);
        var rocketPublisher=new IdentityAuditPublisher(outbox,client,new RocketMqEventTransport(producer));

        assertEquals(IdentityAuditPublisher.PublishResult.CONFIRMED,rocketPublisher.publishNextResult());

        verify(producer).send(any(org.apache.rocketmq.common.message.Message.class));
        verify(outbox).confirm(d);
        verifyNoInteractions(client);
    }

    @Test void httpCompatibilityModeDoesNotClaimRegistrationEvents() {
        when(outbox.claim(any(),eq("roamly-identity"),eq("AdminAuditRecorded"))).thenReturn(null);

        assertEquals(IdentityAuditPublisher.PublishResult.EMPTY,publisher.publishNextResult());

        verify(outbox,never()).claim(any(),eq("roamly-identity"),eq("UserRegistered"));
    }

    @Test void rocketMqModeRotatesClaimStartAcrossAllIdentityEventTypes() throws Exception {
        var producer=mock(org.apache.rocketmq.client.producer.DefaultMQProducer.class);
        var accepted=mock(org.apache.rocketmq.client.producer.SendResult.class);
        when(accepted.getSendStatus()).thenReturn(org.apache.rocketmq.client.producer.SendStatus.SEND_OK);
        when(producer.send(any(org.apache.rocketmq.common.message.Message.class))).thenReturn(accepted);
        JdbcOutbox.Delivery audit=delivery();
        String sessionId=UUID.randomUUID().toString();
        var session=new JdbcOutbox.Delivery(new DomainEvent(sessionId,"AdminSessionInvalidated",
            "AdminSession","7",1,Instant.now(),sessionId,"roamly-identity",
            JsonMapper.builder().build().valueToTree(new AdminSessionInvalidatedEvent("7","LOGOUT"))),
            "roamly.domain-event",UUID.randomUUID().toString());
        String registrationId=UUID.randomUUID().toString();
        var registration=new JdbcOutbox.Delivery(new DomainEvent(registrationId,"UserRegistered","User","8",1,
            Instant.now(),registrationId,"roamly-identity",JsonMapper.builder().build().valueToTree(
                java.util.Map.of("userId","8"))),"roamly.domain-event",UUID.randomUUID().toString());
        when(outbox.claim(any(),eq("roamly-identity"),eq("AdminAuditRecorded"))).thenReturn(audit);
        when(outbox.claim(any(),eq("roamly-identity"),eq("AdminSessionInvalidated"))).thenReturn(session);
        when(outbox.claim(any(),eq("roamly-identity"),eq("UserRegistered"))).thenReturn(registration);
        when(outbox.confirm(any())).thenReturn(true);
        var rocketPublisher=new IdentityAuditPublisher(outbox,client,new RocketMqEventTransport(producer));

        assertEquals(IdentityAuditPublisher.PublishResult.CONFIRMED,rocketPublisher.publishNextResult());
        assertEquals(IdentityAuditPublisher.PublishResult.CONFIRMED,rocketPublisher.publishNextResult());
        assertEquals(IdentityAuditPublisher.PublishResult.CONFIRMED,rocketPublisher.publishNextResult());

        verify(outbox).confirm(audit);
        verify(outbox).confirm(session);
        verify(outbox).confirm(registration);
        verify(producer,times(3)).send(any(org.apache.rocketmq.common.message.Message.class));
    }
}
