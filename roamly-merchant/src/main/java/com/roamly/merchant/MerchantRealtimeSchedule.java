package com.roamly.merchant;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/** 阶段20切换XXL-JOB前的有界Outbox投递调度。 */
@Slf4j
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "ray.realtime.transport", havingValue = "rocketmq")
public class MerchantRealtimeSchedule {
    private final MerchantRealtimePublisher publisher;

    public MerchantRealtimeSchedule(MerchantRealtimePublisher publisher) {
        this.publisher = publisher;
    }

    @Scheduled(fixedDelayString = "${ray.realtime.delivery-delay-ms:1000}")
    public void dispatch() {
        try {
            for (int index = 0; index < 20 && publisher.publishNext(); index++) { }
        } catch (RuntimeException exception) {
            log.warn("[商户实时事件] 调度暂不可用，failureType={}", exception.getClass().getSimpleName());
        }
    }
}
