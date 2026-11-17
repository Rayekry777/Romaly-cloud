package com.roamly.merchant.job;

import com.roamly.merchant.service.MerchantDiscoveryDeliveryService;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/** 未启用XXL-JOB时的开发兼容调度；业务事务只负责持久化事件。 */
@Slf4j
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnExpression("${ray.discovery.events.enabled:false} and !${ray.job.enabled:false}")
public class MerchantDiscoverySchedule {
    private final MerchantDiscoveryDeliveryService delivery;

    public MerchantDiscoverySchedule(MerchantDiscoveryDeliveryService delivery) {
        this.delivery = delivery;
    }

    /** 定时投递有限批次，Broker故障不回滚已提交业务。 */
    @Scheduled(fixedDelayString = "${ray.discovery.events.delivery-delay-ms:1000}")
    public void dispatch() {
        try {
            delivery.dispatchBatch();
        } catch (RuntimeException exception) {
            log.warn("[门店发现事件] 调度暂不可用，failureType={}", exception.getClass().getSimpleName());
        }
    }
}
