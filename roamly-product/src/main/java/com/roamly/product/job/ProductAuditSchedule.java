package com.roamly.product.job;

import com.roamly.product.service.ProductAuditDeliveryService;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/** 阶段20统一调度接入前的有限兼容轮询。 */
@Slf4j
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnExpression("'${ray.audit.transport:disabled}' == 'rocketmq' "
        + "and !${ray.job.enabled:false}")
public class ProductAuditSchedule {
    private final ProductAuditDeliveryService delivery;

    public ProductAuditSchedule(ProductAuditDeliveryService delivery) {
        this.delivery = delivery;
    }

    /** 周期投递已提交事件；调度失败不改变商品事实。 */
    @Scheduled(fixedDelayString = "${ray.audit.delivery-delay-ms:1000}")
    public void dispatch() {
        try {
            delivery.dispatchBatch();
        } catch (RuntimeException exception) {
            log.warn("[商品审计] 调度暂不可用，failureType={}", exception.getClass().getSimpleName());
        }
    }
}
