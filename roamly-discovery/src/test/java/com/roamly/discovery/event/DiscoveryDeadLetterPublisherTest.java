package com.roamly.discovery.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.common.message.Message;
import org.apache.rocketmq.common.message.MessageExt;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import static org.mockito.Mockito.verify;

class DiscoveryDeadLetterPublisherTest {
    private final DefaultMQProducer producer = mock(DefaultMQProducer.class);
    private final DiscoveryDeadLetterPublisher publisher = new DiscoveryDeadLetterPublisher(producer);

    @Test
    void preservesBodyKeyAndOriginalRoutingAfterBrokerConfirmation() throws Exception {
        SendResult accepted = mock(SendResult.class);
        when(accepted.getSendStatus()).thenReturn(SendStatus.SEND_OK);
        when(producer.send(org.mockito.ArgumentMatchers.any(Message.class))).thenReturn(accepted);
        MessageExt original = original();

        publisher.publish(original, "roamly-discovery-shop", new IllegalArgumentException());

        ArgumentCaptor<Message> sent = ArgumentCaptor.forClass(Message.class);
        verify(producer).send(sent.capture());
        assertEquals(DiscoveryDeadLetterPublisher.TOPIC, sent.getValue().getTopic());
        assertEquals(DiscoveryDeadLetterPublisher.TAG, sent.getValue().getTags());
        assertEquals("event-41", sent.getValue().getKeys());
        assertEquals("roamly-domain-event",
                sent.getValue().getProperty("ROAMLY_ORIGINAL_TOPIC"));
        assertEquals("ShopDiscoveryChanged",
                sent.getValue().getProperty("ROAMLY_ORIGINAL_TAGS"));
        assertEquals("roamly-discovery-shop",
                sent.getValue().getProperty("ROAMLY_CONSUMER"));
        assertEquals("IllegalArgumentException",
                sent.getValue().getProperty("ROAMLY_FAILURE_TYPE"));
        assertEquals("payload", new String(sent.getValue().getBody(), java.nio.charset.StandardCharsets.UTF_8));
    }

    @Test
    void rejectsMissingBrokerAcknowledgement() throws Exception {
        SendResult rejected = mock(SendResult.class);
        when(rejected.getSendStatus()).thenReturn(SendStatus.FLUSH_DISK_TIMEOUT);
        when(producer.send(org.mockito.ArgumentMatchers.any(Message.class))).thenReturn(rejected);

        assertThrows(IllegalStateException.class, () -> publisher.publish(
                original(), "roamly-discovery-product", new IllegalStateException()));
    }

    private MessageExt original() {
        MessageExt value = new MessageExt();
        value.setTopic("roamly-domain-event");
        value.setTags("ShopDiscoveryChanged");
        value.setKeys("event-41");
        value.setBody("payload".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return value;
    }
}
