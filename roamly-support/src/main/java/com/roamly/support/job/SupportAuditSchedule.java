package com.roamly.support.job;

import com.roamly.support.service.SupportAuditDeliveryService;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/** 阶段20统一调度迁移前的有限客服审计投递轮询。 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnExpression("'${ray.audit.transport:disabled}' == 'http-outbox' "
        + "and !${ray.job.enabled:false}")
public class SupportAuditSchedule {
    private static final Logger log = LoggerFactory.getLogger(SupportAuditSchedule.class);
    private final SupportAuditDeliveryService delivery;

    public SupportAuditSchedule(SupportAuditDeliveryService delivery) {
        this.delivery = delivery;
    }

    /** 网络故障只保留Outbox，不回滚或重复客服事实。 */
    @Scheduled(fixedDelayString = "${ray.audit.delivery-delay-ms:1000}")
    public void dispatch() {
        try {
            delivery.dispatchBatch();
        } catch (RuntimeException exception) {
            log.warn("[客服审计] 调度暂不可用，failureType={}",
                    exception.getClass().getSimpleName());
        }
    }
}
