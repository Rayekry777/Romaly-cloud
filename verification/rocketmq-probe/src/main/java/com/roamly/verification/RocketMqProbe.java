package com.roamly.verification;

import com.roamly.api.event.DomainEvent;
import com.roamly.infrastructure.event.JdbcOutbox;
import com.roamly.infrastructure.event.RocketMqEventTransport;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.rocketmq.acl.common.AclClientRPCHook;
import org.apache.rocketmq.acl.common.SessionCredentials;
import org.apache.rocketmq.client.ClientConfig;
import org.apache.rocketmq.client.consumer.DefaultMQPullConsumer;
import org.apache.rocketmq.client.consumer.PullStatus;
import org.apache.rocketmq.client.exception.MQBrokerException;
import org.apache.rocketmq.client.exception.MQClientException;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.common.TopicConfig;
import org.apache.rocketmq.common.attribute.TopicMessageType;
import org.apache.rocketmq.common.message.Message;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.common.message.MessageQueue;
import org.apache.rocketmq.remoting.RPCHook;
import org.apache.rocketmq.remoting.protocol.body.AclInfo;
import org.apache.rocketmq.remoting.protocol.body.UserInfo;
import org.apache.rocketmq.remoting.protocol.subscription.SubscriptionGroupConfig;
import org.apache.rocketmq.tools.admin.DefaultMQAdminExt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Finite VM-only protocol and ACL checks; never connects to business databases or consumes business Outbox. */
public final class RocketMqProbe {
    private static final Logger log = LoggerFactory.getLogger(RocketMqProbe.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String TOPIC = "roamly-domain-event";
    private static final String GROUP = "roamly-verification-consumer";
    private static final String BROKER = "rocketmq-broker:10911";
    private static final String WRITER = "roamly-verification-producer";
    private static final String READER = "roamly-verification-consumer";
    private static final String AUDIT_WRITER = "roamly-identity-audit";
    private static final String PLATFORM_AUDIT_CONSUMER = "roamly-platform-audit";
    private static final String PLATFORM_REALTIME_CONSUMER = "roamly-platform-realtime";
    private static final String MERCHANT_REALTIME_WRITER = "roamly-merchant-realtime";
    private static final String PRODUCT_AUDIT_WRITER = "roamly-product-audit";
    private static final String TRADE_AUDIT_WRITER = "roamly-trade-audit";
    private static final String ORDER_DELAY_TOPIC = "roamly-order-delay";
    private static final String ORDER_DELAY_WRITER = "roamly-trade-order-delay-producer";
    private static final String ORDER_DELAY_CONSUMER = "roamly-trade-order-delay-consumer";
    private static final String PLATFORM_DEAD_LETTER_WRITER = "roamly-platform-dead-letter";
    private static final String DEAD_LETTER_REPLAYER = "roamly-dead-letter-replayer";
    private static final String DEAD_LETTER_REPLAY_GROUP = "roamly-dead-letter-replay";
    private static final String DISCOVERY_DEAD_LETTER_TAG = "DiscoveryProjectionFailed";
    private static final String SHOP_DISCOVERY_EVENT = "ShopDiscoveryChanged";
    private static final String SHOP_DISCOVERY_CONSUMER = "roamly-discovery-shop";
    private static final String REFUND_EXECUTION_TOPIC = "roamly-refund-execution";
    private static final String FINANCE_EVENT_WRITER = "roamly-finance-event-producer";
    private static final String FINANCE_REFUND_CONSUMER = "roamly-finance-refund-consumer";
    private static final String FINANCE_DEAD_LETTER_WRITER = "roamly-finance-dead-letter-producer";

    private RocketMqProbe() { }

    /** Reads only the mounted role-specific file; emits no credentials, payloads or exception messages. */
    public static void main(String[] args) {
        String mode = args.length > 0 ? args[0] : "";
        JsonNode credentials = null;
        try {
            credentials = JSON.readTree(Files.readString(Path.of("/run/roamly/credentials.json")));
            String eventId = args.length > 1 ? UUID.fromString(args[1]).toString() : UUID.randomUUID().toString();
            List<String> checks = switch (mode) {
                case "bootstrap" -> bootstrap(credentials);
                case "send" -> send(credentials, eventId);
                case "consume" -> consume(credentials, eventId);
                case "merchant-realtime" -> merchantRealtime(credentials, eventId);
                case "product-audit" -> productAudit(credentials, eventId);
                case "trade-audit" -> tradeAudit(credentials, eventId);
                case "order-delay-producer-acl" -> orderDelayProducerAcl(credentials);
                case "order-delay-consumer-acl" -> orderDelayConsumerAcl(credentials);
                case "finance-producer-acl" -> financeProducerAcl(credentials);
                case "finance-consumer-acl" -> financeConsumerAcl(credentials);
                case "finance-dead-letter-acl" -> financeDeadLetterAcl(credentials);
                case "seed-dead-letter" -> seedDeadLetter(credentials, eventId,
                        args.length > 2 ? args[2] : "1");
                case "replay-dead-letter" -> replayDeadLetter(credentials, eventId);
                case "send-discovery-shop-poison" -> sendDiscoveryShop(credentials, eventId,
                        args.length > 2 ? args[2] : "8000000000000000000", true, false);
                case "seed-discovery-shop-dead-letter" -> sendDiscoveryShop(credentials, eventId,
                        args.length > 2 ? args[2] : "8000000000000000001", false, true);
                case "validate-discovery-dead-letter" -> validateDiscoveryDeadLetter(credentials, eventId);
                case "replay-discovery-dead-letter" -> replayDiscoveryDeadLetter(credentials, eventId);
                default -> throw new IllegalArgumentException("Unknown probe mode");
            };
            log.info("ROAMLY_PROBE_RESULT {}", JSON.writeValueAsString(Map.of(
                    "mode", mode, "eventId", eventId, "checks", checks)));
        } catch (Exception exception) {
            // SDK exception messages can contain request signatures. Retain diagnostic type/code only.
            String reason = String.valueOf(exception.getMessage());
            if (credentials != null) {
                for (JsonNode value : credentials) reason = reason.replace(value.asText(), "[REDACTED]");
            }
            reason = reason.replaceAll("(?i)(signature|accessKey|secretKey|password)[=:\\s]+[^,}\\s]+", "$1=[REDACTED]")
                    .replaceAll("[\\r\\n]", " ");
            log.error("[MQ验收] 检查失败，mode={}, type={}, brokerCode={}, reason={}", mode,
                    exception.getClass().getSimpleName(), responseCode(exception), reason.substring(0, Math.min(400, reason.length())));
            System.exit(1);
        }
    }

    private static RPCHook hook(JsonNode credentials) {
        return new AclClientRPCHook(new SessionCredentials(
                credentials.required("username").asText(), credentials.required("password").asText()));
    }

    private static void configure(ClientConfig client) {
        client.setNamesrvAddr("rocketmq-nameserver:9876");
        client.setInstanceName("verification-" + UUID.randomUUID());
        client.setVipChannelEnabled(false);
        client.setClientCallbackExecutorThreads(2);
    }

    private static DefaultMQProducer producer(RPCHook hook) throws Exception {
        DefaultMQProducer producer = new DefaultMQProducer("roamly-verification-producer", hook);
        configure(producer);
        producer.setRetryTimesWhenSendFailed(0);
        producer.setSendMsgTimeout(5000);
        producer.start();
        return producer;
    }

    private static DefaultMQPullConsumer consumer(RPCHook hook, String group) throws Exception {
        DefaultMQPullConsumer consumer = new DefaultMQPullConsumer(group, hook);
        configure(consumer);
        consumer.start();
        return consumer;
    }

    private static List<String> bootstrap(JsonNode credentials) throws Exception {
        DefaultMQAdminExt admin = new DefaultMQAdminExt(hook(credentials), 5000);
        configure(admin);
        admin.start();
        try {
            for (String topic : List.of(TOPIC, "roamly-verification", "roamly-realtime-event",
                    "roamly-dead-letter", REFUND_EXECUTION_TOPIC)) {
                admin.createAndUpdateTopicConfig(BROKER, new TopicConfig(topic, 2, 2, 6));
            }
            TopicConfig delayed = new TopicConfig(ORDER_DELAY_TOPIC, 2, 2, 6);
            delayed.getAttributes().put("+message.type", TopicMessageType.DELAY.getValue());
            admin.createAndUpdateTopicConfig(BROKER, delayed);
            if (admin.examineTopicConfig(BROKER, ORDER_DELAY_TOPIC).getTopicMessageType()
                    != TopicMessageType.DELAY) {
                throw new IllegalStateException("Order-delay topic is not configured as DELAY");
            }
            ensureSubscriptionGroup(admin, GROUP);
            ensureSubscriptionGroup(admin, PLATFORM_AUDIT_CONSUMER);
            ensureSubscriptionGroup(admin, PLATFORM_REALTIME_CONSUMER);
            ensureSubscriptionGroup(admin, DEAD_LETTER_REPLAY_GROUP);
            ensureSubscriptionGroup(admin, ORDER_DELAY_CONSUMER);
            ensureSubscriptionGroup(admin, FINANCE_REFUND_CONSUMER);
            ensureUser(admin, WRITER, credentials.required("producerPassword").asText());
            ensureUser(admin, READER, credentials.required("consumerPassword").asText());
            ensureUser(admin, AUDIT_WRITER, credentials.required("auditProducerPassword").asText());
            ensureUser(admin, PLATFORM_AUDIT_CONSUMER, credentials.required("platformAuditPassword").asText());
            ensureUser(admin, PLATFORM_REALTIME_CONSUMER,
                    credentials.required("platformRealtimePassword").asText());
            ensureUser(admin, MERCHANT_REALTIME_WRITER,
                    credentials.required("merchantRealtimePassword").asText());
            ensureUser(admin, PRODUCT_AUDIT_WRITER,
                    credentials.required("productAuditPassword").asText());
            ensureUser(admin, TRADE_AUDIT_WRITER,
                    credentials.required("tradeAuditPassword").asText());
            ensureUser(admin, ORDER_DELAY_WRITER,
                    credentials.required("tradeOrderDelayProducerPassword").asText());
            ensureUser(admin, ORDER_DELAY_CONSUMER,
                    credentials.required("tradeOrderDelayConsumerPassword").asText());
            ensureUser(admin, PLATFORM_DEAD_LETTER_WRITER,
                    credentials.required("platformDeadLetterPassword").asText());
            ensureUser(admin, DEAD_LETTER_REPLAYER,
                    credentials.required("deadLetterReplayPassword").asText());
            ensureUser(admin, FINANCE_EVENT_WRITER,
                    credentials.required("financeEventProducerPassword").asText());
            ensureUser(admin, FINANCE_REFUND_CONSUMER,
                    credentials.required("financeRefundConsumerPassword").asText());
            ensureUser(admin, FINANCE_DEAD_LETTER_WRITER,
                    credentials.required("financeDeadLetterProducerPassword").asText());
            ensureAcl(admin, WRITER, List.of("Topic:" + TOPIC), "Pub");
            ensureAcl(admin, READER, List.of("Topic:" + TOPIC, "Group:" + GROUP), "Sub");
            ensureAcl(admin, AUDIT_WRITER, List.of("Topic:" + TOPIC), "Pub");
            ensureAcl(admin, PLATFORM_AUDIT_CONSUMER, List.of("Topic:" + TOPIC, "Group:roamly-platform-audit"), "Sub");
            ensureAcl(admin, PLATFORM_REALTIME_CONSUMER,
                    List.of("Topic:roamly-realtime-event", "Group:" + PLATFORM_REALTIME_CONSUMER), "Sub");
            ensureAcl(admin, MERCHANT_REALTIME_WRITER, List.of("Topic:roamly-realtime-event"), "Pub");
            ensureAcl(admin, PRODUCT_AUDIT_WRITER, List.of("Topic:" + TOPIC), "Pub");
            ensureAcl(admin, TRADE_AUDIT_WRITER, List.of("Topic:" + TOPIC), "Pub");
            ensureAcl(admin, ORDER_DELAY_WRITER, List.of("Topic:" + ORDER_DELAY_TOPIC), "Pub");
            ensureAcl(admin, ORDER_DELAY_CONSUMER,
                    List.of("Topic:" + ORDER_DELAY_TOPIC, "Group:" + ORDER_DELAY_CONSUMER), "Sub");
            ensureAcl(admin, PLATFORM_DEAD_LETTER_WRITER, List.of("Topic:roamly-dead-letter"), "Pub");
            ensureAcl(admin, DEAD_LETTER_REPLAYER, Map.of(
                    "Topic:roamly-dead-letter", "Sub",
                    "Group:" + DEAD_LETTER_REPLAY_GROUP, "Sub",
                    "Topic:" + TOPIC, "Pub"));
            ensureAcl(admin, FINANCE_EVENT_WRITER, Map.of(
                    "Topic:" + TOPIC, "Pub",
                    "Topic:" + REFUND_EXECUTION_TOPIC, "Pub",
                    "Topic:roamly-realtime-event", "Pub"));
            ensureAcl(admin, FINANCE_REFUND_CONSUMER, List.of(
                    "Topic:" + REFUND_EXECUTION_TOPIC,
                    "Group:" + FINANCE_REFUND_CONSUMER), "Sub");
            ensureAcl(admin, FINANCE_DEAD_LETTER_WRITER,
                    List.of("Topic:roamly-dead-letter"), "Pub");
            return List.of("authenticated management", "normal scoped users", "explicit subscription groups",
                    "explicit topic and group policies", "order-delay topic uses DELAY message type");
        } finally {
            admin.shutdown();
        }
    }

    private static void ensureSubscriptionGroup(DefaultMQAdminExt admin, String name) throws Exception {
        SubscriptionGroupConfig group = new SubscriptionGroupConfig();
        group.setGroupName(name);
        admin.createAndUpdateSubscriptionGroupConfig(BROKER, group);
    }

    private static void ensureUser(DefaultMQAdminExt admin, String name, String password) throws Exception {
        UserInfo existing = admin.getUser(BROKER, name);
        if (existing == null) {
            admin.createUser(BROKER, UserInfo.of(name, password, "Normal", "Enable"));
        } else if (!"Normal".equalsIgnoreCase(existing.getUserType())
                || !"Enable".equalsIgnoreCase(existing.getUserStatus())
                || !password.equals(existing.getPassword())) {
            throw new IllegalStateException("Existing verification account differs; credentials not overwritten");
        }
    }

    private static void ensureAcl(DefaultMQAdminExt admin, String name, List<String> resources, String action) throws Exception {
        java.util.LinkedHashMap<String, String> entries = new java.util.LinkedHashMap<>();
        for (String resource : resources) entries.put(resource, action);
        ensureAcl(admin, name, entries);
    }

    private static void ensureAcl(DefaultMQAdminExt admin, String name, Map<String, String> resources) throws Exception {
        AclInfo desired = new AclInfo();
        desired.setSubject("User:" + name);
        AclInfo.PolicyInfo desiredPolicy = new AclInfo.PolicyInfo();
        desiredPolicy.setPolicyType("Custom");
        List<AclInfo.PolicyEntryInfo> entries = new ArrayList<>();
        for (var resource : resources.entrySet()) {
            // AclInfo.of shares action/source lists across entries. Avoid Fastjson reference encoding on the wire.
            AclInfo.PolicyEntryInfo entry = new AclInfo.PolicyEntryInfo();
            entry.setResource(resource.getKey());
            entry.setActions(new ArrayList<>(List.of(resource.getValue())));
            entry.setDecision("Allow");
            entries.add(entry);
        }
        desiredPolicy.setEntries(entries);
        desired.setPolicies(List.of(desiredPolicy));
        AclInfo existing = admin.getAcl(BROKER, desired.getSubject());
        if (existing == null) {
            admin.createAcl(BROKER, desired);
        } else {
            // Compare semantic entries; the broker can normalize enum names and list order.
            List<String> expected = resources.entrySet().stream()
                    .map(entry -> entry.getKey() + ":" + entry.getValue().toLowerCase() + ":allow").sorted().toList();
            List<String> actual = new ArrayList<>();
            for (var policy : existing.getPolicies()) {
                for (var entry : policy.getEntries()) {
                    if (entry.getSourceIps() != null && !entry.getSourceIps().isEmpty()) {
                        throw new IllegalStateException("Unexpected verification source IP policy");
                    }
                    actual.add(entry.getResource() + ":" + String.join(",", entry.getActions()).toLowerCase()
                            + ":" + entry.getDecision().toLowerCase());
                }
            }
            if (!expected.equals(actual.stream().sorted().toList())) throw new IllegalStateException("ACL drift detected");
        }
    }

    private static List<String> seedDeadLetter(JsonNode credentials, String eventId, String objectId) throws Exception {
        DomainEvent event = new DomainEvent(eventId, "AdminAuditRecorded", "AUDIT_COMMAND", eventId, 0,
                Instant.now(), eventId, "roamly-identity", JSON.createObjectNode()
                    .put("actorType", "ADMIN").put("actorId", objectId).put("action", "ADMIN_LOGIN")
                    .put("objectType", "ADMIN_USER").put("objectId", objectId).put("result", "SUCCEEDED")
                    .put("traceId", eventId));
        DefaultMQProducer writer = producer(hook(credentials));
        try {
            Message message = new Message("roamly-dead-letter", "PlatformAuditFailed",
                    JSON.writeValueAsBytes(event));
            message.setKeys(eventId);
            message.putUserProperty("ROAMLY_ORIGINAL_TOPIC", TOPIC);
            message.putUserProperty("ROAMLY_ORIGINAL_TAGS", "AdminAuditRecorded");
            message.putUserProperty("ROAMLY_CONSUMER", PLATFORM_AUDIT_CONSUMER);
            message.putUserProperty("ROAMLY_FAILURE_TYPE", "VerificationFixture");
            var result = writer.send(message);
            if (result == null || result.getSendStatus() != org.apache.rocketmq.client.producer.SendStatus.SEND_OK)
                throw new IllegalStateException("Dead-letter fixture was not accepted");
        } finally {
            writer.shutdown();
        }
        return List.of("valid dead-letter fixture accepted", "original eventId preserved");
    }

    private static List<String> replayDeadLetter(JsonNode credentials, String eventId) throws Exception {
        DefaultMQPullConsumer reader = consumer(hook(credentials), DEAD_LETTER_REPLAY_GROUP);
        MessageExt found = null;
        try {
            var queues = reader.fetchSubscribeMessageQueues("roamly-dead-letter").stream()
                    .sorted(java.util.Comparator.comparing(MessageQueue::getBrokerName)
                            .thenComparingInt(MessageQueue::getQueueId))
                    .toList();
            if (queues.isEmpty()) {
                throw new IllegalStateException("Dead-letter topic has no readable queue");
            }
            for (MessageQueue queue : queues) {
                long offset = 0;
                for (int page = 0; page < 100; page++) {
                    var result = reader.pull(queue, "*", offset, 32, 5000);
                    if (result.getPullStatus() == PullStatus.FOUND) {
                        for (var candidate : result.getMsgFoundList()) {
                            if (eventId.equals(candidate.getKeys())) {
                                if (found != null) throw new IllegalStateException("Dead-letter key is not unique");
                                found = candidate;
                            }
                        }
                    }
                    if (result.getPullStatus() == PullStatus.NO_NEW_MSG || result.getNextBeginOffset() <= offset) break;
                    offset = result.getNextBeginOffset();
                }
            }
        } finally {
            reader.shutdown();
        }
        if (found == null) throw new IllegalStateException("Dead-letter event not found");
        if (!TOPIC.equals(found.getProperty("ROAMLY_ORIGINAL_TOPIC"))
                || !"AdminAuditRecorded".equals(found.getProperty("ROAMLY_ORIGINAL_TAGS")))
            throw new IllegalStateException("Dead-letter routing metadata is not replayable");
        DomainEvent event = JSON.readValue(found.getBody(), DomainEvent.class);
        if (!eventId.equals(event.eventId()) || !"AdminAuditRecorded".equals(event.eventType())
                || !"roamly-identity".equals(event.producerService()))
            throw new IllegalStateException("Dead-letter event envelope is not replayable");
        DefaultMQProducer writer = producer(hook(credentials));
        try {
            Message replay = new Message(TOPIC, "AdminAuditRecorded", found.getBody());
            replay.setKeys(eventId);
            replay.putUserProperty("ROAMLY_EVENT_ID", eventId);
            replay.putUserProperty("ROAMLY_EVENT_TYPE", event.eventType());
            replay.putUserProperty("ROAMLY_PRODUCER", event.producerService());
            var result = writer.send(replay);
            if (result == null || result.getSendStatus() != org.apache.rocketmq.client.producer.SendStatus.SEND_OK)
                throw new IllegalStateException("Replayed event was not accepted");
        } finally {
            writer.shutdown();
        }
        return List.of("dead-letter envelope validated", "original eventId replayed", "broker accepted replay");
    }

    private static List<String> sendDiscoveryShop(JsonNode credentials, String eventId,
            String shopId, boolean poison, boolean deadLetter) throws Exception {
        DomainEvent event = discoveryShopEvent(eventId, shopId, poison);
        DefaultMQProducer writer = producer(hook(credentials));
        try {
            Message message = new Message(deadLetter ? "roamly-dead-letter" : TOPIC,
                    deadLetter ? DISCOVERY_DEAD_LETTER_TAG : SHOP_DISCOVERY_EVENT,
                    JSON.writeValueAsBytes(event));
            message.setKeys(eventId);
            if (deadLetter) {
                message.putUserProperty("ROAMLY_ORIGINAL_TOPIC", TOPIC);
                message.putUserProperty("ROAMLY_ORIGINAL_TAGS", SHOP_DISCOVERY_EVENT);
                message.putUserProperty("ROAMLY_CONSUMER", SHOP_DISCOVERY_CONSUMER);
                message.putUserProperty("ROAMLY_FAILURE_TYPE", "VerificationFixture");
            } else {
                message.putUserProperty("ROAMLY_EVENT_ID", eventId);
                message.putUserProperty("ROAMLY_EVENT_TYPE", event.eventType());
                message.putUserProperty("ROAMLY_PRODUCER", event.producerService());
            }
            var result = writer.send(message);
            if (result == null || result.getSendStatus() != org.apache.rocketmq.client.producer.SendStatus.SEND_OK) {
                throw new IllegalStateException("Discovery verification message was not accepted");
            }
        } finally {
            writer.shutdown();
        }
        return deadLetter
                ? List.of("valid discovery dead-letter fixture accepted", "original eventId preserved")
                : List.of("valid poison envelope accepted", "original eventId preserved");
    }

    static DomainEvent discoveryShopEvent(String eventId, String shopId, boolean poison) {
        long parsedShopId = Long.parseLong(shopId);
        String name = poison ? "失".repeat(129) : "Discovery replay fixture";
        Instant occurredAt = Instant.now();
        JsonNode payload = JSON.createObjectNode()
                .put("shopId", parsedShopId).put("name", name)
                .put("typeId", 1).put("categoryId", 1)
                .put("categoryName", "Verification").put("typeName", "Verification")
                .put("cityCode", "110100").put("districtCode", "110101")
                .put("images", "[]").put("area", "Verification")
                .put("address", "Verification only").put("longitude", 116.4)
                .put("latitude", 39.9).put("avgPrice", 100)
                .put("sold", 0).put("comments", 0).put("score", 0)
                .put("openHours", "00:00-23:59").put("status", "ACTIVE")
                .put("aggregateVersion", 1).put("occurredAt", "2026-11-16T00:00:00");
        return new DomainEvent(eventId, SHOP_DISCOVERY_EVENT, "Shop", shopId, 1,
                occurredAt, eventId, "roamly-merchant", payload);
    }

    private static List<String> validateDiscoveryDeadLetter(JsonNode credentials, String eventId) throws Exception {
        validateDiscoveryDeadLetter(findDeadLetter(credentials, eventId), eventId);
        return List.of("discovery dead-letter found", "routing metadata validated",
                "event envelope and original eventId validated");
    }

    private static List<String> replayDiscoveryDeadLetter(JsonNode credentials, String eventId) throws Exception {
        MessageExt found = findDeadLetter(credentials, eventId);
        DomainEvent event = validateDiscoveryDeadLetter(found, eventId);
        DefaultMQProducer writer = producer(hook(credentials));
        try {
            Message replay = new Message(TOPIC, event.eventType(), found.getBody());
            replay.setKeys(eventId);
            replay.putUserProperty("ROAMLY_EVENT_ID", eventId);
            replay.putUserProperty("ROAMLY_EVENT_TYPE", event.eventType());
            replay.putUserProperty("ROAMLY_PRODUCER", event.producerService());
            var result = writer.send(replay);
            if (result == null || result.getSendStatus() != org.apache.rocketmq.client.producer.SendStatus.SEND_OK) {
                throw new IllegalStateException("Discovery replay was not accepted");
            }
        } finally {
            writer.shutdown();
        }
        return List.of("discovery dead-letter envelope validated", "original eventId replayed",
                "broker accepted replay");
    }

    private static MessageExt findDeadLetter(JsonNode credentials, String eventId) throws Exception {
        DefaultMQPullConsumer reader = consumer(hook(credentials), DEAD_LETTER_REPLAY_GROUP);
        MessageExt found = null;
        try {
            var queues = reader.fetchSubscribeMessageQueues("roamly-dead-letter").stream()
                    .sorted(java.util.Comparator.comparing(MessageQueue::getBrokerName)
                            .thenComparingInt(MessageQueue::getQueueId))
                    .toList();
            if (queues.isEmpty()) {
                throw new IllegalStateException("Dead-letter topic has no readable queue");
            }
            for (MessageQueue queue : queues) {
                long offset = 0;
                for (int page = 0; page < 100; page++) {
                    var result = reader.pull(queue, "*", offset, 32, 5000);
                    if (result.getPullStatus() == PullStatus.FOUND) {
                        for (var candidate : result.getMsgFoundList()) {
                            if (eventId.equals(candidate.getKeys())) {
                                if (found != null) {
                                    throw new IllegalStateException("Dead-letter key is not unique");
                                }
                                found = candidate;
                            }
                        }
                    }
                    if (result.getPullStatus() == PullStatus.NO_NEW_MSG
                            || result.getNextBeginOffset() <= offset) {
                        break;
                    }
                    offset = result.getNextBeginOffset();
                }
            }
        } finally {
            reader.shutdown();
        }
        if (found == null) {
            throw new IllegalStateException("Dead-letter event not found");
        }
        return found;
    }

    static DomainEvent validateDiscoveryDeadLetter(MessageExt found, String eventId) throws Exception {
        if (!DISCOVERY_DEAD_LETTER_TAG.equals(found.getTags())
                || !TOPIC.equals(found.getProperty("ROAMLY_ORIGINAL_TOPIC"))
                || !SHOP_DISCOVERY_EVENT.equals(found.getProperty("ROAMLY_ORIGINAL_TAGS"))
                || !SHOP_DISCOVERY_CONSUMER.equals(found.getProperty("ROAMLY_CONSUMER"))
                || found.getProperty("ROAMLY_FAILURE_TYPE") == null
                || found.getProperty("ROAMLY_FAILURE_TYPE").isBlank()) {
            throw new IllegalStateException("Discovery dead-letter routing metadata is not replayable");
        }
        DomainEvent event = JSON.readValue(found.getBody(), DomainEvent.class);
        if (!eventId.equals(found.getKeys()) || !eventId.equals(event.eventId())
                || !SHOP_DISCOVERY_EVENT.equals(event.eventType())
                || !"Shop".equals(event.aggregateType())
                || !"roamly-merchant".equals(event.producerService())
                || event.aggregateVersion() < 1
                || !event.aggregateId().equals(event.payload().required("shopId").asText())) {
            throw new IllegalStateException("Discovery dead-letter event envelope is not replayable");
        }
        return event;
    }

    private static List<String> send(JsonNode credentials, String eventId) throws Exception {
        DefaultMQProducer writer = producer(hook(credentials));
        try {
            DomainEvent event = new DomainEvent(eventId, "InfrastructureVerification", "VERIFICATION", eventId, 1,
                    Instant.parse("2026-09-26T00:00:00Z"), eventId, "roamly-verification",
                    JSON.createObjectNode().put("purpose", "acl-and-envelope"));
            new RocketMqEventTransport(writer).send(new JdbcOutbox.Delivery(event, "roamly.domain-event", "probe-only"));
            denied("writer other topic", () -> writer.send(new Message("roamly-verification", "denied".getBytes(StandardCharsets.UTF_8))));
        } finally {
            writer.shutdown();
        }
        DefaultMQPullConsumer reader = consumer(hook(credentials), GROUP);
        try {
            denied("writer cannot consume", () -> reader.pull(new MessageQueue(TOPIC, "roamly-broker", 0), "*", 0, 1));
        } finally {
            reader.shutdown();
        }
        rejectAdministration(credentials);
        DefaultMQProducer anonymous = producer(null);
        try {
            denied("anonymous send", () -> anonymous.send(new Message(TOPIC, "denied".getBytes(StandardCharsets.UTF_8))));
        } finally {
            anonymous.shutdown();
        }
        RPCHook wrongKey = new AclClientRPCHook(new SessionCredentials(credentials.required("username").asText(), "invalid-" + UUID.randomUUID()));
        DefaultMQProducer invalid = producer(wrongKey);
        try {
            denied("wrong signature", () -> invalid.send(new Message(TOPIC, "denied".getBytes(StandardCharsets.UTF_8))));
        } finally {
            invalid.shutdown();
        }
        return List.of("real mapped transport SEND_OK", "writer other topic denied", "writer consume denied",
                "writer management denied", "anonymous denied", "wrong signature denied");
    }

    private static List<String> merchantRealtime(JsonNode credentials, String eventId) throws Exception {
        DefaultMQProducer writer = producer(hook(credentials));
        try {
            DomainEvent event = new DomainEvent(eventId, "MERCHANT_REVIEWED", "Shop", "30", 3,
                    Instant.parse("2026-10-15T00:00:00Z"), eventId, "roamly-merchant",
                    JSON.createObjectNode().put("shopId", "30"));
            new RocketMqEventTransport(writer).send(
                    new JdbcOutbox.Delivery(event, "roamly.realtime-event", "probe-only"));
            denied("merchant realtime writer other topic", () ->
                    writer.send(new Message(TOPIC, "denied".getBytes(StandardCharsets.UTF_8))));
        } finally {
            writer.shutdown();
        }
        DefaultMQPullConsumer reader = consumer(hook(credentials), "roamly-merchant-realtime-denied");
        try {
            denied("merchant realtime writer cannot consume", () -> reader.pull(
                    new MessageQueue("roamly-realtime-event", "roamly-broker", 0), "*", 0, 1));
        } finally {
            reader.shutdown();
        }
        rejectAdministration(credentials);
        return List.of("merchant realtime publish accepted", "other topic denied",
                "consume denied", "management denied");
    }

    private static List<String> productAudit(JsonNode credentials, String eventId) throws Exception {
        DefaultMQProducer writer = producer(hook(credentials));
        try {
            DomainEvent event = new DomainEvent(eventId, "InfrastructureVerification", "VERIFICATION", eventId, 1,
                    Instant.parse("2026-10-22T00:00:00Z"), eventId, "roamly-product",
                    JSON.createObjectNode().put("purpose", "product-audit-acl"));
            new RocketMqEventTransport(writer).send(
                    new JdbcOutbox.Delivery(event, "roamly.domain-event", "probe-only"));
            denied("product audit writer other topic", () ->
                    writer.send(new Message("roamly-realtime-event", "denied".getBytes(StandardCharsets.UTF_8))));
        } finally {
            writer.shutdown();
        }
        DefaultMQPullConsumer reader = consumer(hook(credentials), "roamly-product-audit-denied");
        try {
            denied("product audit writer cannot consume", () -> reader.pull(
                    new MessageQueue(TOPIC, "roamly-broker", 0), "*", 0, 1));
        } finally {
            reader.shutdown();
        }
        rejectAdministration(credentials);
        return List.of("product audit publish accepted", "other topic denied",
                "consume denied", "management denied");
    }

    private static List<String> tradeAudit(JsonNode credentials, String eventId) throws Exception {
        DefaultMQProducer writer = producer(hook(credentials));
        try {
            DomainEvent event = new DomainEvent(eventId, "InfrastructureVerification", "VERIFICATION", eventId, 1,
                    Instant.parse("2026-11-05T00:00:00Z"), eventId, "roamly-trade",
                    JSON.createObjectNode().put("purpose", "trade-audit-acl"));
            new RocketMqEventTransport(writer).send(
                    new JdbcOutbox.Delivery(event, "roamly.domain-event", "probe-only"));
            denied("trade audit writer other topic", () ->
                    writer.send(new Message("roamly-realtime-event", "denied".getBytes(StandardCharsets.UTF_8))));
        } finally {
            writer.shutdown();
        }
        DefaultMQPullConsumer reader = consumer(hook(credentials), "roamly-trade-audit-denied");
        try {
            denied("trade audit writer cannot consume", () -> reader.pull(
                    new MessageQueue(TOPIC, "roamly-broker", 0), "*", 0, 1));
        } finally {
            reader.shutdown();
        }
        rejectAdministration(credentials);
        return List.of("trade audit publish accepted", "other topic denied",
                "consume denied", "management denied");
    }

    private static List<String> orderDelayProducerAcl(JsonNode credentials) throws Exception {
        DefaultMQProducer writer = producer(hook(credentials));
        try {
            denied("order-delay writer other topic", () -> writer.send(
                    new Message(TOPIC, "denied".getBytes(StandardCharsets.UTF_8))));
        } finally {
            writer.shutdown();
        }
        DefaultMQPullConsumer reader = consumer(hook(credentials), ORDER_DELAY_CONSUMER);
        try {
            denied("order-delay writer cannot consume", () -> reader.pull(
                    new MessageQueue(ORDER_DELAY_TOPIC, "roamly-broker", 0), "*", 0, 1));
        } finally {
            reader.shutdown();
        }
        rejectAdministration(credentials);
        return List.of("other topic denied", "consume denied", "management denied");
    }

    private static List<String> orderDelayConsumerAcl(JsonNode credentials) throws Exception {
        DefaultMQPullConsumer reader = consumer(hook(credentials), ORDER_DELAY_CONSUMER);
        try {
            reader.pull(new MessageQueue(ORDER_DELAY_TOPIC, "roamly-broker", 0), "*", 0, 1);
        } finally {
            reader.shutdown();
        }
        DefaultMQPullConsumer wrongGroup = consumer(hook(credentials), "roamly-order-delay-denied");
        try {
            denied("order-delay reader other group", () -> wrongGroup.pull(
                    new MessageQueue(ORDER_DELAY_TOPIC, "roamly-broker", 0), "*", 0, 1));
        } finally {
            wrongGroup.shutdown();
        }
        DefaultMQProducer writer = producer(hook(credentials));
        try {
            denied("order-delay reader cannot publish", () -> writer.send(
                    new Message(ORDER_DELAY_TOPIC, "denied".getBytes(StandardCharsets.UTF_8))));
        } finally {
            writer.shutdown();
        }
        rejectAdministration(credentials);
        return List.of("authorized delay topic pull", "other group denied", "publish denied",
                "management denied");
    }

    private static List<String> financeProducerAcl(JsonNode credentials) throws Exception {
        DefaultMQProducer writer = producer(hook(credentials));
        try {
            // Use an ignored tag on the dedicated topic; shared domain/realtime topics have live consumers.
            writer.send(new Message(REFUND_EXECUTION_TOPIC, "FinanceAclVerification",
                    UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8)));
            denied("finance writer dead letter", () -> writer.send(
                    new Message("roamly-dead-letter", "denied".getBytes(StandardCharsets.UTF_8))));
        } finally {
            writer.shutdown();
        }
        rejectAdministration(credentials);
        return List.of("refund execution publish accepted", "dead letter denied", "management denied");
    }

    private static List<String> financeConsumerAcl(JsonNode credentials) throws Exception {
        DefaultMQPullConsumer reader = consumer(hook(credentials), FINANCE_REFUND_CONSUMER);
        try {
            reader.pull(new MessageQueue(REFUND_EXECUTION_TOPIC, "roamly-broker", 0), "*", 0, 1);
        } finally {
            reader.shutdown();
        }
        DefaultMQPullConsumer wrongGroup = consumer(hook(credentials), "roamly-finance-refund-denied");
        try {
            denied("finance consumer other group", () -> wrongGroup.pull(
                    new MessageQueue(REFUND_EXECUTION_TOPIC, "roamly-broker", 0), "*", 0, 1));
        } finally {
            wrongGroup.shutdown();
        }
        DefaultMQProducer writer = producer(hook(credentials));
        try {
            denied("finance consumer publish", () -> writer.send(
                    new Message(REFUND_EXECUTION_TOPIC, "denied".getBytes(StandardCharsets.UTF_8))));
        } finally {
            writer.shutdown();
        }
        rejectAdministration(credentials);
        return List.of("refund topic pull accepted", "other group denied", "publish denied",
                "management denied");
    }

    private static List<String> financeDeadLetterAcl(JsonNode credentials) throws Exception {
        DefaultMQProducer writer = producer(hook(credentials));
        try {
            writer.send(new Message("roamly-dead-letter", "FinanceAclVerification",
                    UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8)));
            denied("finance dead letter other topic", () -> writer.send(
                    new Message(TOPIC, "denied".getBytes(StandardCharsets.UTF_8))));
        } finally {
            writer.shutdown();
        }
        rejectAdministration(credentials);
        return List.of("dead letter accepted", "other topic denied", "management denied");
    }

    private static List<String> consume(JsonNode credentials, String eventId) throws Exception {
        DefaultMQPullConsumer reader = consumer(hook(credentials), GROUP);
        boolean found = false;
        try {
            long deadline = System.nanoTime() + java.time.Duration.ofSeconds(20).toNanos();
            while (!found && System.nanoTime() < deadline) {
                for (int queueId = 0; queueId < 2; queueId++) {
                    MessageQueue queue = new MessageQueue(TOPIC, "roamly-broker", queueId);
                    long offset = 0;
                    for (int page = 0; page < 100; page++) {
                        var result = reader.pull(queue, "*", offset, 32, 5000);
                        if (result.getPullStatus() == PullStatus.FOUND) {
                            for (var message : result.getMsgFoundList()) {
                                if (eventId.equals(message.getKeys())) {
                                    JsonNode body = JSON.readTree(message.getBody());
                                    if (!eventId.equals(body.required("eventId").asText())
                                            || !eventId.equals(body.required("aggregateId").asText())
                                            || body.required("aggregateVersion").asLong() != 1
                                            || !"InfrastructureVerification".equals(body.required("eventType").asText())
                                            || !"acl-and-envelope".equals(body.required("payload").required("purpose").asText())
                                            || !eventId.equals(message.getProperty("ROAMLY_EVENT_ID"))) {
                                        throw new IllegalStateException("Envelope differs from published event");
                                    }
                                    found = true;
                                }
                            }
                        }
                        if (result.getPullStatus() == PullStatus.NO_NEW_MSG || result.getNextBeginOffset() <= offset) break;
                        offset = result.getNextBeginOffset();
                    }
                }
                if (!found) Thread.sleep(500);
            }
            if (!found) throw new IllegalStateException("Published event not found before deadline");
            denied("reader other topic", () -> reader.pull(new MessageQueue("roamly-verification", "roamly-broker", 0), "*", 0, 1));
        } finally {
            reader.shutdown();
        }
        DefaultMQPullConsumer wrongGroup = consumer(hook(credentials), "roamly-denied-group");
        try {
            denied("reader other group", () -> wrongGroup.pull(new MessageQueue(TOPIC, "roamly-broker", 0), "*", 0, 1));
        } finally {
            wrongGroup.shutdown();
        }
        DefaultMQProducer writer = producer(hook(credentials));
        try {
            denied("reader cannot publish", () -> writer.send(new Message(TOPIC, "denied".getBytes(StandardCharsets.UTF_8))));
        } finally {
            writer.shutdown();
        }
        rejectAdministration(credentials);
        return List.of("authorized pull and exact envelope", "reader other topic denied", "reader other group denied",
                "reader publish denied", "reader management denied");
    }

    private static void rejectAdministration(JsonNode credentials) throws Exception {
        DefaultMQAdminExt admin = new DefaultMQAdminExt(hook(credentials), 5000);
        configure(admin);
        admin.start();
        try {
            // Read-only administration tests permission without creating a resource if authorization is broken.
            denied("normal user management", () -> admin.getUser(BROKER, "roamly-mq-admin"));
        } finally {
            admin.shutdown();
        }
    }

    private static void denied(String check, CheckedAction action) throws Exception {
        try {
            action.run();
        } catch (Exception exception) {
            if (responseCode(exception) == 16) return;
            throw exception;
        }
        throw new IllegalStateException("Expected NO_PERMISSION for " + check);
    }

    private static int responseCode(Throwable exception) {
        for (Throwable current = exception; current != null; current = current.getCause()) {
            if (current instanceof MQBrokerException broker) return broker.getResponseCode();
            if (current instanceof MQClientException client && client.getResponseCode() == 16) return 16;
        }
        return -1;
    }

    @FunctionalInterface
    private interface CheckedAction { void run() throws Exception; }
}
