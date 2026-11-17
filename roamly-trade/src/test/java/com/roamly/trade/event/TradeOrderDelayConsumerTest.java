package com.roamly.trade.event;

import com.roamly.trade.repository.TradeOrderEventConsumptionStore;
import com.roamly.trade.service.VoucherOrderExpiryService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.api.event.DomainEvent;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.common.message.MessageExt;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

class TradeOrderDelayConsumerTest {
    @Test
    void productionConstructorIsExplicitlySelectedForSpring() {
        long selected = java.util.Arrays.stream(TradeOrderDelayConsumer.class.getDeclaredConstructors())
                .filter(constructor -> constructor.isAnnotationPresent(Autowired.class))
                .count();
        assertEquals(1, selected);
        assertEquals(TradeOrderDelayConsumer.CONSUMER_GROUP,
                TradeOrderEventConsumptionStore.CONSUMER);
    }

    @Test
    void acknowledgesOnlyCommittedTerminalHandling() throws Exception {
        VoucherOrderExpiryService expiry = mock(VoucherOrderExpiryService.class);
        LocalDateTime deliverAt = LocalDateTime.of(2026, 10, 23, 16, 15);
        DomainEvent event = event(deliverAt);
        when(expiry.closeScheduled(event, 9001L, deliverAt))
                .thenReturn(VoucherOrderExpiryService.ScheduledResult.CLOSED);

        var result = new TradeOrderDelayConsumer(expiry).consumeMessage(
                List.of(message(event)), null);

        assertEquals(ConsumeConcurrentlyStatus.CONSUME_SUCCESS, result);
        verify(expiry).closeScheduled(event, 9001L, deliverAt);
    }

    @Test
    void earlyOrInvalidMessageRemainsUnacknowledged() throws Exception {
        VoucherOrderExpiryService expiry = mock(VoucherOrderExpiryService.class);
        LocalDateTime deliverAt = LocalDateTime.of(2026, 10, 23, 16, 15);
        DomainEvent event = event(deliverAt);
        when(expiry.closeScheduled(event, 9001L, deliverAt))
                .thenReturn(VoucherOrderExpiryService.ScheduledResult.NOT_DUE);
        TradeOrderDelayConsumer consumer = new TradeOrderDelayConsumer(expiry);

        assertEquals(ConsumeConcurrentlyStatus.RECONSUME_LATER,
                consumer.consumeMessage(List.of(message(event)), null));
        MessageExt invalid = message(event);
        invalid.setKeys("different");
        assertEquals(ConsumeConcurrentlyStatus.RECONSUME_LATER,
                consumer.consumeMessage(List.of(invalid), null));
    }

    private DomainEvent event(LocalDateTime deliverAt) {
        return new DomainEvent("delay-1", "OrderCloseScheduled", "VoucherOrder", "9001", 0,
                Instant.parse("2026-10-23T08:00:00Z"), "trace", "roamly-trade",
                JsonNodeFactory.instance.objectNode().put("orderId", "9001")
                        .put("deliverAt", deliverAt.toString()));
    }

    private MessageExt message(DomainEvent event) throws Exception {
        MessageExt message = new MessageExt();
        message.setTags(event.eventType());
        message.setKeys(event.eventId());
        message.setBody(JsonMapper.builder().build().writeValueAsBytes(event));
        return message;
    }
}
