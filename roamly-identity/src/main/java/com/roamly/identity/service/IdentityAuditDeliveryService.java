package com.roamly.identity.service;

import com.roamly.identity.event.IdentityAuditPublisher;

import org.springframework.stereotype.Service;

/** 以有限批次投递identity已提交Outbox，供兼容调度和XXL-JOB共同调用。 */
@Service
public class IdentityAuditDeliveryService {
    static final int MAX_BATCH_SIZE = 20;
    private final IdentityAuditPublisher publisher;

    public IdentityAuditDeliveryService(IdentityAuditPublisher publisher) {
        this.publisher = publisher;
    }

    /** 最多领取20条；失败事件保留原租约与重试语义，并继续处理本批其他事件。 */
    public DeliveryResult dispatchBatch() {
        int processed = 0;
        int confirmed = 0;
        int retained = 0;
        while (processed < MAX_BATCH_SIZE) {
            IdentityAuditPublisher.PublishResult result = publisher.publishNextResult();
            if (result == IdentityAuditPublisher.PublishResult.EMPTY) break;
            processed++;
            if (result == IdentityAuditPublisher.PublishResult.CONFIRMED) confirmed++;
            else retained++;
        }
        return new DeliveryResult(processed, confirmed, retained);
    }

    /** 一轮有限投递统计，不包含事件ID、载荷或任何凭据。 */
    public record DeliveryResult(int processed, int confirmed, int retained) {}
}
