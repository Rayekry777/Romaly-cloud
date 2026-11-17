package com.roamly.merchant.service;

import com.roamly.merchant.event.MerchantDiscoveryPublisher;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** 以有限批次投递merchant已提交门店发现快照。 */
@Service
@ConditionalOnProperty(name = "ray.discovery.events.enabled", havingValue = "true")
public class MerchantDiscoveryDeliveryService {
    static final int MAX_BATCH_SIZE = 20;
    private final MerchantDiscoveryPublisher publisher;

    public MerchantDiscoveryDeliveryService(MerchantDiscoveryPublisher publisher) {
        this.publisher = publisher;
    }

    /** 最多领取20条，失败事件保留原eventId等待下轮重试。 */
    public DeliveryResult dispatchBatch() {
        int processed = 0;
        int confirmed = 0;
        int retained = 0;
        while (processed < MAX_BATCH_SIZE) {
            MerchantDiscoveryPublisher.PublishResult result = publisher.publishNext();
            if (result == MerchantDiscoveryPublisher.PublishResult.EMPTY) break;
            processed++;
            if (result == MerchantDiscoveryPublisher.PublishResult.CONFIRMED) confirmed++;
            else retained++;
        }
        return new DeliveryResult(processed, confirmed, retained);
    }

    /** 有限批次统计，不包含事件内容。 */
    public record DeliveryResult(int processed, int confirmed, int retained) {}
}
