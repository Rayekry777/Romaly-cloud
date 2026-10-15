package com.roamly.merchant;

import com.ray.service.impl.MerchantRealtimeEventStore;
import com.roamly.infrastructure.event.JdbcOutbox;
import com.roamly.infrastructure.event.RocketMqEventTransport;
import java.time.Duration;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;

/** 在业务事务外领取已提交的商户实时事件，Broker确认后再确认Outbox。 */
@Slf4j
@Service
@ConditionalOnProperty(name = "ray.realtime.transport", havingValue = "rocketmq")
public class MerchantRealtimePublisher {
    private final JdbcOutbox outbox;
    private final RocketMqEventTransport transport;

    @org.springframework.beans.factory.annotation.Autowired
    public MerchantRealtimePublisher(JdbcTemplate jdbc, PlatformTransactionManager transactions,
            DefaultMQProducer merchantRealtimeProducer) {
        this.outbox = new JdbcOutbox(jdbc, transactions);
        this.transport = new RocketMqEventTransport(merchantRealtimeProducer);
    }

    MerchantRealtimePublisher(JdbcOutbox outbox, RocketMqEventTransport transport) {
        this.outbox = outbox;
        this.transport = transport;
    }

    /** 每次最多领取一条；失败保留同一eventId并延迟重试。 */
    public boolean publishNext() {
        var delivery = outbox.claim(Duration.ofSeconds(30), "roamly-merchant",
            MerchantRealtimeEventStore.EVENT_TYPE);
        if (delivery == null) return false;
        try {
            transport.send(delivery);
            if (!outbox.confirm(delivery)) {
                log.warn("[商户实时事件] Broker已接收但Outbox租约失效，eventId={}", delivery.event().eventId());
            }
        } catch (RuntimeException exception) {
            outbox.retry(delivery, Duration.ofSeconds(5));
            log.warn("[商户实时事件] 投递保留待重试，eventId={}，failureType={}",
                delivery.event().eventId(), exception.getClass().getSimpleName());
        }
        return true;
    }
}
