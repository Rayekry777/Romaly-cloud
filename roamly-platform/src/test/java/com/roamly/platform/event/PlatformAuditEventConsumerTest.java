package com.roamly.platform.event;

import com.roamly.platform.realtime.AdminSessionInvalidationFanout;
import com.roamly.platform.service.AuditAppendService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.roamly.api.event.DomainEvent;
import com.roamly.infrastructure.event.JdbcInbox;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.common.message.MessageExt;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class PlatformAuditEventConsumerTest {
    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void validIdentityAuditIsGivenToInboxAndAcknowledged() throws Exception {
        JdbcInbox inbox = mock(JdbcInbox.class);
        when(inbox.consume(anyString(), any(), any())).thenAnswer(invocation -> {
            invocation.<Runnable>getArgument(2).run();
            return true;
        });
        AuditAppendService append = mock(AuditAppendService.class);
        PlatformAuditEventConsumer consumer = new PlatformAuditEventConsumer(inbox, append,
            mock(PlatformAuditDeadLetterPublisher.class), mock(AdminSessionInvalidationFanout.class));
        DomainEvent event = new DomainEvent("event-1234", "AdminAuditRecorded", "AUDIT_COMMAND", "audit-1234", 0,
            Instant.now(), "trace-1234", "roamly-identity",
            json.createObjectNode().put("actorType", "ADMIN").put("actorId", "1")
                .put("action", "ADMIN_LOGIN").put("objectType", "ADMIN_USER").put("objectId", "1")
                .put("result", "SUCCEEDED"));
        MessageExt message = new MessageExt();
        message.setTags("AdminAuditRecorded");
        message.setBody(json.writeValueAsString(event).getBytes(StandardCharsets.UTF_8));

        assertEquals(ConsumeConcurrentlyStatus.CONSUME_SUCCESS,
            consumer.consumeMessage(List.of(message), null));
        verify(inbox).consume(eq("roamly-platform-audit"), any(DomainEvent.class), any(Runnable.class));
        verify(append).append(eq("roamly-identity"), eq("event-1234"), any());
    }

    @Test
    void validProductMerchantAuditUsesProductCaller() throws Exception {
        JdbcInbox inbox = mock(JdbcInbox.class);
        when(inbox.consume(anyString(), any(), any())).thenAnswer(invocation -> {
            invocation.<Runnable>getArgument(2).run();
            return true;
        });
        AuditAppendService append = mock(AuditAppendService.class);
        PlatformAuditEventConsumer consumer = new PlatformAuditEventConsumer(inbox, append,
                mock(PlatformAuditDeadLetterPublisher.class), mock(AdminSessionInvalidationFanout.class));
        DomainEvent event = new DomainEvent("event-product", "OperationAuditRecorded", "VoucherProduct", "41", 0,
                Instant.now(), "trace-product", "roamly-product",
                json.createObjectNode().put("actorType", "MERCHANT").put("actorId", "7")
                        .put("action", "MERCHANT_VOUCHER_DRAFT_CREATED")
                        .put("objectType", "VOUCHER_PRODUCT").put("objectId", "41")
                        .put("result", "SUCCEEDED"));
        MessageExt message = new MessageExt();
        message.setTags("OperationAuditRecorded");
        message.setBody(json.writeValueAsString(event).getBytes(StandardCharsets.UTF_8));

        assertEquals(ConsumeConcurrentlyStatus.CONSUME_SUCCESS,
                consumer.consumeMessage(List.of(message), null));
        verify(append).append(eq("roamly-product"), eq("event-product"), any());
    }

    @Test
    void validTradeRedemptionNoteAuditUsesTradeCaller() throws Exception {
        JdbcInbox inbox = mock(JdbcInbox.class);
        when(inbox.consume(anyString(), any(), any())).thenAnswer(invocation -> {
            invocation.<Runnable>getArgument(2).run();
            return true;
        });
        AuditAppendService append = mock(AuditAppendService.class);
        PlatformAuditEventConsumer consumer = new PlatformAuditEventConsumer(inbox, append,
                mock(PlatformAuditDeadLetterPublisher.class), mock(AdminSessionInvalidationFanout.class));
        DomainEvent event = new DomainEvent("event-trade", "OperationAuditRecorded", "VoucherRedemption", "91", 0,
                Instant.now(), "trace-trade", "roamly-trade",
                json.createObjectNode().put("actorType", "MERCHANT").put("actorId", "7")
                        .put("action", "REDEMPTION_NOTE_UPDATED")
                        .put("objectType", "VOUCHER_REDEMPTION").put("objectId", "91")
                        .put("result", "SUCCEEDED"));
        MessageExt message = new MessageExt();
        message.setTags("OperationAuditRecorded");
        message.setBody(json.writeValueAsString(event).getBytes(StandardCharsets.UTF_8));

        assertEquals(ConsumeConcurrentlyStatus.CONSUME_SUCCESS,
                consumer.consumeMessage(List.of(message), null));
        verify(append).append(eq("roamly-trade"), eq("event-trade"), any());
    }

    @Test
    void invalidProducerIsRetried() throws Exception {
        PlatformAuditEventConsumer consumer = new PlatformAuditEventConsumer(mock(JdbcInbox.class), mock(AuditAppendService.class),
            mock(PlatformAuditDeadLetterPublisher.class), mock(AdminSessionInvalidationFanout.class));
        DomainEvent event = new DomainEvent("event-5678", "AdminAuditRecorded", "AUDIT_COMMAND", "audit-5678", 0,
            Instant.now(), "trace-5678", "other-service", json.createObjectNode());
        MessageExt message = new MessageExt();
        message.setTags("AdminAuditRecorded");
        message.setBody(json.writeValueAsString(event).getBytes(StandardCharsets.UTF_8));

        assertEquals(ConsumeConcurrentlyStatus.RECONSUME_LATER,
            consumer.consumeMessage(List.of(message), null));
    }

    @Test
    void unrelatedSharedTopicEventIsIgnoredAndAcknowledged() {
        JdbcInbox inbox = mock(JdbcInbox.class);
        AuditAppendService append = mock(AuditAppendService.class);
        PlatformAuditEventConsumer consumer = new PlatformAuditEventConsumer(inbox, append,
            mock(PlatformAuditDeadLetterPublisher.class), mock(AdminSessionInvalidationFanout.class));
        MessageExt message = new MessageExt();
        message.setTags("InfrastructureVerification");
        message.setBody("not-an-audit-envelope".getBytes(StandardCharsets.UTF_8));

        assertEquals(ConsumeConcurrentlyStatus.CONSUME_SUCCESS,
            consumer.consumeMessage(List.of(message), null));
        verifyNoInteractions(inbox, append);
    }

    @Test
    void exhaustedTargetEventIsDeadLetteredAndAcknowledged() throws Exception {
        PlatformAuditDeadLetterPublisher deadLetters = mock(PlatformAuditDeadLetterPublisher.class);
        PlatformAuditEventConsumer consumer = new PlatformAuditEventConsumer(mock(JdbcInbox.class),
            mock(AuditAppendService.class), deadLetters, mock(AdminSessionInvalidationFanout.class));
        MessageExt message = new MessageExt();
        message.setTags("AdminAuditRecorded");
        message.setKeys("event-dead-letter");
        message.setReconsumeTimes(PlatformAuditEventConsumer.MAX_RECONSUME_TIMES);
        message.setBody("invalid-envelope".getBytes(StandardCharsets.UTF_8));

        assertEquals(ConsumeConcurrentlyStatus.CONSUME_SUCCESS,
            consumer.consumeMessage(List.of(message), null));
        verify(deadLetters).publish(eq(message), any(Exception.class));
    }

    @Test
    void failedDeadLetterPublishKeepsOriginalMessageRetrying() throws Exception {
        PlatformAuditDeadLetterPublisher deadLetters = mock(PlatformAuditDeadLetterPublisher.class);
        doThrow(new IllegalStateException("broker unavailable")).when(deadLetters).publish(any(), any());
        PlatformAuditEventConsumer consumer = new PlatformAuditEventConsumer(mock(JdbcInbox.class),
            mock(AuditAppendService.class), deadLetters, mock(AdminSessionInvalidationFanout.class));
        MessageExt message = new MessageExt();
        message.setTags("AdminAuditRecorded");
        message.setReconsumeTimes(PlatformAuditEventConsumer.MAX_RECONSUME_TIMES);
        message.setBody("invalid-envelope".getBytes(StandardCharsets.UTF_8));

        assertEquals(ConsumeConcurrentlyStatus.RECONSUME_LATER,
            consumer.consumeMessage(List.of(message), null));
    }

    @Test
    void committedSessionInvalidationDisconnectsEvenWhenInboxReportsDuplicate() throws Exception {
        JdbcInbox inbox = mock(JdbcInbox.class);
        when(inbox.consume(anyString(), any(), any())).thenReturn(false);
        AdminSessionInvalidationFanout fanout = mock(AdminSessionInvalidationFanout.class);
        PlatformAuditEventConsumer consumer = new PlatformAuditEventConsumer(inbox,
            mock(AuditAppendService.class), mock(PlatformAuditDeadLetterPublisher.class), fanout);
        DomainEvent event = new DomainEvent("event-session", "AdminSessionInvalidated", "AdminSession", "7", 1,
            Instant.now(), "trace-session", "roamly-identity",
            json.createObjectNode().put("adminId", "7").put("reason", "ACCOUNT_DISABLED"));
        MessageExt message = new MessageExt();
        message.setTags("AdminSessionInvalidated");
        message.setBody(json.writeValueAsString(event).getBytes(StandardCharsets.UTF_8));

        assertEquals(ConsumeConcurrentlyStatus.CONSUME_SUCCESS,
            consumer.consumeMessage(List.of(message), null));
        verify(inbox).consume(eq("roamly-platform-audit"), any(DomainEvent.class), any(Runnable.class));
        verify(fanout).publish("event-session", "7", "ACCOUNT_DISABLED");
    }
}
