package com.roamly.trade.event;

import com.roamly.infrastructure.event.JdbcOutbox;
import com.roamly.infrastructure.event.RocketMqEventTransport;
import io.opentelemetry.api.OpenTelemetry;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.exception.MQClientException;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

/** Publishes committed order-close schedules with the order authority's absolute expiry time. */
@Slf4j
@Service
@ConditionalOnProperty(name = "ray.rocketmq.order-delay-enabled", havingValue = "true")
public class TradeOrderDelayPublisher {
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");
    private final JdbcOutbox outbox;
    private final RocketMqEventTransport transport;

    @org.springframework.beans.factory.annotation.Autowired
    public TradeOrderDelayPublisher(JdbcTemplate jdbc, PlatformTransactionManager transactions,
            DefaultMQProducer tradeOrderDelayProducer,
            org.springframework.beans.factory.ObjectProvider<OpenTelemetry> telemetry) {
        this(new JdbcOutbox(jdbc, transactions), new RocketMqEventTransport(tradeOrderDelayProducer,
                JsonMapper.builder().build(), telemetry.getIfAvailable(OpenTelemetry::noop)));
    }

    TradeOrderDelayPublisher(JdbcOutbox outbox, RocketMqEventTransport transport) {
        this.outbox = outbox;
        this.transport = transport;
    }

    /** Publishes at most one schedule and retains the original event ID after any send failure. */
    public PublishResult publishNext() {
        JdbcOutbox.Delivery delivery = outbox.claim(Duration.ofSeconds(30), "roamly-trade",
                TradeOrderEventStore.CLOSE_SCHEDULED_EVENT_TYPE);
        if (delivery == null) return PublishResult.EMPTY;
        try {
            String value = delivery.event().payload().path("deliverAt").asString();
            LocalDateTime local = LocalDateTime.parse(value);
            var deliverAt = local.atZone(BUSINESS_ZONE).toInstant();
            Duration delay = Duration.between(delivery.event().occurredAt(), deliverAt);
            if (delay.compareTo(Duration.ofMinutes(14)) < 0
                    || delay.compareTo(Duration.ofMinutes(16)) > 0
                    || !delivery.event().aggregateId().equals(
                            delivery.event().payload().path("orderId").asString())) {
                throw new IllegalArgumentException("Invalid order-delay event schedule");
            }
            transport.send(delivery, deliverAt);
            if (!outbox.confirm(delivery)) {
                log.warn("[订单延迟关单] Broker已接收但Outbox租约失效，eventId={}",
                        delivery.event().eventId());
                return PublishResult.RETAINED;
            }
            return PublishResult.CONFIRMED;
        } catch (RuntimeException exception) {
            outbox.retry(delivery, Duration.ofSeconds(5));
            log.warn("[订单延迟关单] 投递保留待重试，eventId={}，failureCode={}",
                    delivery.event().eventId(), failureCode(exception));
            return PublishResult.RETAINED;
        }
    }

    /** 将消息异常收敛为不包含地址、凭据、签名或请求正文的稳定诊断码。 */
    static String failureCode(RuntimeException exception) {
        if ("RocketMQ broker did not accept event".equals(exception.getMessage())) {
            return "BROKER_NOT_ACCEPTED";
        }
        if ("RocketMQ event send interrupted".equals(exception.getMessage())) {
            return "SEND_INTERRUPTED";
        }
        if (exception.getMessage() != null
                && exception.getMessage().startsWith("The producer service state not OK")) {
            return "PRODUCER_NOT_RUNNING";
        }
        if ("RocketMQ event send failed".equals(exception.getMessage())) {
            Throwable cause = exception.getCause();
            if (cause instanceof MQClientException client) {
                return "CLIENT_" + client.getResponseCode();
            }
            return cause == null ? "SEND_FAILED"
                    : "SEND_FAILED_" + cause.getClass().getSimpleName();
        }
        return "PUBLISHER_" + exception.getClass().getSimpleName();
    }

    public enum PublishResult { EMPTY, CONFIRMED, RETAINED }
}
