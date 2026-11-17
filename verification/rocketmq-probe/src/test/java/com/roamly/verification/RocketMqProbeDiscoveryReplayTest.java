package com.roamly.verification;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.roamly.api.discovery.DiscoveryShopSnapshot;
import com.roamly.api.event.DomainEvent;
import java.time.Instant;
import org.apache.rocketmq.common.message.MessageExt;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class RocketMqProbeDiscoveryReplayTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void generatedShopFixtureMatchesTheProductionSnapshotContract() throws Exception {
        DomainEvent event = RocketMqProbe.discoveryShopEvent("event-41", "41", false);

        DiscoveryShopSnapshot snapshot = JSON.treeToValue(event.payload(), DiscoveryShopSnapshot.class);

        assertEquals(41, snapshot.shopId());
        assertEquals("Discovery replay fixture", snapshot.name());
        assertEquals(1, snapshot.aggregateVersion());
    }

    @Test
    void acceptsExactShopDiscoveryRoutingAndEnvelope() throws Exception {
        MessageExt message = validMessage();

        DomainEvent event = RocketMqProbe.validateDiscoveryDeadLetter(message, "event-41");

        assertEquals("ShopDiscoveryChanged", event.eventType());
        assertEquals("41", event.aggregateId());
    }

    @Test
    void rejectsMismatchedConsumer() throws Exception {
        MessageExt message = validMessage();
        message.putUserProperty("ROAMLY_CONSUMER", "roamly-discovery-product");

        assertThrows(IllegalStateException.class,
                () -> RocketMqProbe.validateDiscoveryDeadLetter(message, "event-41"));
    }

    @Test
    void rejectsUnapprovedProducer() throws Exception {
        MessageExt message = validMessage("roamly-identity");

        assertThrows(IllegalStateException.class,
                () -> RocketMqProbe.validateDiscoveryDeadLetter(message, "event-41"));
    }

    @Test
    void rejectsChangedEventId() throws Exception {
        MessageExt message = validMessage();

        assertThrows(IllegalStateException.class,
                () -> RocketMqProbe.validateDiscoveryDeadLetter(message, "event-42"));
    }

    private MessageExt validMessage() throws Exception {
        return validMessage("roamly-merchant");
    }

    private MessageExt validMessage(String producer) throws Exception {
        DomainEvent event = new DomainEvent("event-41", "ShopDiscoveryChanged", "Shop", "41", 1,
                Instant.parse("2026-11-16T00:00:00Z"), "trace-41", producer,
                JSON.createObjectNode().put("shopId", 41));
        MessageExt message = new MessageExt();
        message.setTopic("roamly-dead-letter");
        message.setTags("DiscoveryProjectionFailed");
        message.setKeys("event-41");
        message.setBody(JSON.writeValueAsBytes(event));
        message.putUserProperty("ROAMLY_ORIGINAL_TOPIC", "roamly-domain-event");
        message.putUserProperty("ROAMLY_ORIGINAL_TAGS", "ShopDiscoveryChanged");
        message.putUserProperty("ROAMLY_CONSUMER", "roamly-discovery-shop");
        message.putUserProperty("ROAMLY_FAILURE_TYPE", "VerificationFixture");
        return message;
    }
}
