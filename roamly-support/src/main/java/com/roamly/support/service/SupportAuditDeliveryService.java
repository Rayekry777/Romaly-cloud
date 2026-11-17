package com.roamly.support.service;

import com.roamly.support.event.SupportAuditPublisher;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** 以有限批次投递support审计事件，避免单轮无限占用线程。 */
@Service
@ConditionalOnProperty(name = "ray.audit.transport", havingValue = "http-outbox")
public class SupportAuditDeliveryService {
    static final int MAX_BATCH_SIZE = 20;
    private final SupportAuditPublisher publisher;

    public SupportAuditDeliveryService(SupportAuditPublisher publisher) {
        this.publisher = publisher;
    }

    /** 最多处理20条，失败事件保留后结束本轮，避免重复领取同一条。 */
    public DeliveryResult dispatchBatch() {
        int processed = 0;
        int confirmed = 0;
        int retained = 0;
        while (processed < MAX_BATCH_SIZE) {
            SupportAuditPublisher.PublishResult result = publisher.publishNext();
            if (result == SupportAuditPublisher.PublishResult.EMPTY) break;
            processed++;
            if (result == SupportAuditPublisher.PublishResult.CONFIRMED) confirmed++;
            else {
                retained++;
                break;
            }
        }
        return new DeliveryResult(processed, confirmed, retained);
    }

    public record DeliveryResult(int processed, int confirmed, int retained) {}
}
