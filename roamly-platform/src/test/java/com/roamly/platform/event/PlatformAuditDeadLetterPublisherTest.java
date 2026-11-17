package com.roamly.platform.event;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.common.message.Message;
import org.apache.rocketmq.common.message.MessageExt;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class PlatformAuditDeadLetterPublisherTest {
    @Test
    void preservesBodyKeyAndOriginalRoutingMetadata() throws Exception {
        DefaultMQProducer producer = mock(DefaultMQProducer.class);
        SendResult accepted = new SendResult();
        accepted.setSendStatus(SendStatus.SEND_OK);
        when(producer.send(any(Message.class))).thenReturn(accepted);
        PlatformAuditDeadLetterPublisher publisher = new PlatformAuditDeadLetterPublisher(producer);
        MessageExt original = new MessageExt();
        original.setTopic("roamly-domain-event");
        original.setTags("AdminAuditRecorded");
        original.setKeys("event-1234");
        original.setBody("original-body".getBytes(StandardCharsets.UTF_8));

        publisher.publish(original, new IllegalArgumentException("invalid"));

        ArgumentCaptor<Message> sent = ArgumentCaptor.forClass(Message.class);
        verify(producer).send(sent.capture());
        assertEquals("roamly-dead-letter", sent.getValue().getTopic());
        assertEquals("event-1234", sent.getValue().getKeys());
        assertArrayEquals(original.getBody(), sent.getValue().getBody());
        assertEquals("roamly-domain-event", sent.getValue().getProperty("ROAMLY_ORIGINAL_TOPIC"));
        assertEquals("AdminAuditRecorded", sent.getValue().getProperty("ROAMLY_ORIGINAL_TAGS"));
    }
}
