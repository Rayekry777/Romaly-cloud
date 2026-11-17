package com.roamly.product.service;

import com.roamly.product.event.ProductAuditPublisher;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** 以有限批次投递product审计Outbox，避免单次调度无限占用线程。 */
@Service
@ConditionalOnProperty(name = "ray.audit.transport", havingValue = "rocketmq")
public class ProductAuditDeliveryService {
    static final int MAX_BATCH_SIZE = 20;
    private final ProductAuditPublisher publisher;

    public ProductAuditDeliveryService(ProductAuditPublisher publisher) {
        this.publisher = publisher;
    }

    /** 最多处理20条，失败事件保留后继续处理同批其他事件。 */
    public DeliveryResult dispatchBatch() {
        int processed = 0;
        int confirmed = 0;
        int retained = 0;
        while (processed < MAX_BATCH_SIZE) {
            ProductAuditPublisher.PublishResult result = publisher.publishNext();
            if (result == ProductAuditPublisher.PublishResult.EMPTY) break;
            processed++;
            if (result == ProductAuditPublisher.PublishResult.CONFIRMED) confirmed++;
            else retained++;
        }
        return new DeliveryResult(processed, confirmed, retained);
    }

    /** 一轮有限投递统计，不含消息载荷和凭据。 */
    public record DeliveryResult(int processed, int confirmed, int retained) {}
}
