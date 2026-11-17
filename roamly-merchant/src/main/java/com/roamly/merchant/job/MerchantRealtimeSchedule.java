package com.roamly.merchant.job;

import com.roamly.merchant.service.MerchantRealtimeDeliveryService;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/** 未启用XXL-JOB时的兼容调度，关闭调度不会停止业务事件持久化。 */
@Slf4j
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnExpression("'${ray.realtime.transport:disabled}' == 'rocketmq' and !${ray.job.enabled:false}")
public class MerchantRealtimeSchedule {
    private final MerchantRealtimeDeliveryService deliveryService;

    public MerchantRealtimeSchedule(MerchantRealtimeDeliveryService deliveryService) {
        this.deliveryService = deliveryService;
    }

    @Scheduled(fixedDelayString = "${ray.realtime.delivery-delay-ms:1000}")
    public void dispatch() {
        try {
            deliveryService.dispatchBatch();
        } catch (RuntimeException exception) {
            log.warn("[商户实时事件] 调度暂不可用，failureType={}", exception.getClass().getSimpleName());
        }
    }
}
