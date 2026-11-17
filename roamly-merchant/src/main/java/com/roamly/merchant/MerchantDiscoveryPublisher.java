package com.roamly.merchant;

import com.ray.service.impl.MerchantDiscoveryEventStore;
import com.roamly.infrastructure.event.JdbcOutbox;
import com.roamly.infrastructure.event.RocketMqEventTransport;
import io.opentelemetry.api.OpenTelemetry;
import java.time.Duration;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

/** 在事务外只领取完整门店发现事件，避免误发送不完整的点评媒体事件。 */
@Slf4j
@Service
@ConditionalOnProperty(name = "ray.discovery.events.enabled", havingValue = "true")
public class MerchantDiscoveryPublisher {
    private final JdbcOutbox outbox;
    private final RocketMqEventTransport transport;

    @org.springframework.beans.factory.annotation.Autowired
    public MerchantDiscoveryPublisher(JdbcTemplate jdbc, PlatformTransactionManager transactions,
            @Qualifier("merchantDiscoveryProducer") DefaultMQProducer merchantDiscoveryProducer,
            org.springframework.beans.factory.ObjectProvider<OpenTelemetry> telemetry) {
        this(new JdbcOutbox(jdbc, transactions), new RocketMqEventTransport(merchantDiscoveryProducer,
                JsonMapper.builder().build(), telemetry.getIfAvailable(OpenTelemetry::noop)));
    }

    MerchantDiscoveryPublisher(JdbcOutbox outbox, RocketMqEventTransport transport) {
        this.outbox = outbox;
        this.transport = transport;
    }

    /** 最多领取一条ShopDiscoveryChanged，并在Broker接受后确认原Outbox。 */
    public PublishResult publishNext() {
        var delivery = outbox.claim(Duration.ofSeconds(30), "roamly-merchant",
                MerchantDiscoveryEventStore.EVENT_TYPE);
        if (delivery == null) return PublishResult.EMPTY;
        try {
            transport.send(delivery);
            if (!outbox.confirm(delivery)) {
                log.warn("[门店发现事件] Broker已接收但Outbox租约失效，eventId={}", delivery.event().eventId());
                return PublishResult.RETAINED;
            }
            return PublishResult.CONFIRMED;
        } catch (RuntimeException exception) {
            outbox.retry(delivery, Duration.ofSeconds(5));
            log.warn("[门店发现事件] 投递保留待重试，eventId={}，failureType={}",
                    delivery.event().eventId(), exception.getClass().getSimpleName());
            return PublishResult.RETAINED;
        }
    }

    /** 单条Outbox投递结果，不暴露载荷或凭据。 */
    public enum PublishResult { EMPTY, CONFIRMED, RETAINED }
}
