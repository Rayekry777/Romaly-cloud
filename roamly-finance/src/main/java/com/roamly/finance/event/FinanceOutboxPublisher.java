package com.roamly.finance.event;

import com.roamly.infrastructure.event.JdbcOutbox;
import com.roamly.infrastructure.event.RocketMqEventTransport;
import io.opentelemetry.api.OpenTelemetry;
import java.time.Duration;
import java.util.List;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

/** 将finance已提交Outbox按事件白名单投递到RocketMQ。 */
@Service
@ConditionalOnProperty(name = "ray.rocketmq.finance-producer-enabled", havingValue = "true")
public class FinanceOutboxPublisher {
    static final List<String> EVENT_TYPES = List.of(
            "RefundStatusChanged", "RefundExecutionRequested", "REFUND_UPDATED",
            "SettlementStatusChanged", "SETTLEMENT_UPDATED");
    private final JdbcOutbox outbox;
    private final RocketMqEventTransport transport;

    /** 创建只领取finance事件的Outbox发布器。 */
    @Autowired
    public FinanceOutboxPublisher(JdbcTemplate jdbc, PlatformTransactionManager transactions,
            @Qualifier("financeEventProducer") DefaultMQProducer financeEventProducer,
            org.springframework.beans.factory.ObjectProvider<OpenTelemetry> telemetry) {
        this(new JdbcOutbox(jdbc, transactions), new RocketMqEventTransport(financeEventProducer,
                JsonMapper.builder().build(), telemetry.getIfAvailable(OpenTelemetry::noop)));
    }

    FinanceOutboxPublisher(JdbcOutbox outbox, RocketMqEventTransport transport) {
        this.outbox = outbox; this.transport = transport;
    }

    /** 轮询白名单并最多投递一条；失败保留原eventId等待重试。 */
    public PublishResult publishNext() {
        for (String eventType : EVENT_TYPES) {
            JdbcOutbox.Delivery delivery = outbox.claim(
                    Duration.ofSeconds(30), "roamly-finance", eventType);
            if (delivery == null) continue;
            try {
                transport.send(delivery);
                return outbox.confirm(delivery) ? PublishResult.CONFIRMED : PublishResult.RETAINED;
            } catch (RuntimeException exception) {
                outbox.retry(delivery, Duration.ofSeconds(5));
                return PublishResult.RETAINED;
            }
        }
        return PublishResult.EMPTY;
    }

    /** 有限批次发布结果。 */
    public enum PublishResult { EMPTY, CONFIRMED, RETAINED }
}
