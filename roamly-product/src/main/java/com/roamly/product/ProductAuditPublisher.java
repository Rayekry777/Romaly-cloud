package com.roamly.product;

import com.roamly.infrastructure.event.JdbcOutbox;
import com.roamly.infrastructure.event.RocketMqEventTransport;
import io.opentelemetry.api.OpenTelemetry;
import java.time.Duration;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

/** 在事务外投递product已提交审计Outbox，Broker确认后再确认本地事件。 */
@Slf4j
@Service
@ConditionalOnProperty(name = "ray.audit.transport", havingValue = "rocketmq")
public class ProductAuditPublisher {
    private final JdbcOutbox outbox;
    private final RocketMqEventTransport transport;

    @org.springframework.beans.factory.annotation.Autowired
    public ProductAuditPublisher(JdbcTemplate jdbc, PlatformTransactionManager transactions,
            DefaultMQProducer productAuditProducer,
            org.springframework.beans.factory.ObjectProvider<OpenTelemetry> telemetry) {
        this(new JdbcOutbox(jdbc, transactions), new RocketMqEventTransport(productAuditProducer,
                JsonMapper.builder().build(), telemetry.getIfAvailable(OpenTelemetry::noop)));
    }

    ProductAuditPublisher(JdbcOutbox outbox, RocketMqEventTransport transport) {
        this.outbox = outbox;
        this.transport = transport;
    }

    /** 每次最多领取一条，并保留原eventId供失败重试。 */
    public PublishResult publishNext() {
        var delivery = outbox.claim(Duration.ofSeconds(30), "roamly-product",
                ProductAuditEventStore.EVENT_TYPE);
        if (delivery == null) return PublishResult.EMPTY;
        try {
            transport.send(delivery);
            if (!outbox.confirm(delivery)) {
                log.warn("[商品审计] Broker已接收但Outbox租约失效，eventId={}", delivery.event().eventId());
                return PublishResult.RETAINED;
            }
            return PublishResult.CONFIRMED;
        } catch (RuntimeException exception) {
            outbox.retry(delivery, Duration.ofSeconds(5));
            log.warn("[商品审计] 投递保留待重试，eventId={}，failureType={}",
                    delivery.event().eventId(), exception.getClass().getSimpleName());
            return PublishResult.RETAINED;
        }
    }

    /** 单条Outbox投递结果，不暴露事件载荷或凭据。 */
    public enum PublishResult { EMPTY, CONFIRMED, RETAINED }
}
