package com.roamly.identity.job;

import com.roamly.identity.service.IdentityAuditDeliveryService;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.*;

/** 未启用XXL-JOB时的兼容调度，关闭调度不会停止业务审计持久化。 */
@Slf4j
@Configuration
@EnableScheduling
@ConditionalOnExpression("${ray.audit.delivery-enabled:true} and !${ray.job.enabled:false}")
public class IdentityAuditSchedule {
    private final IdentityAuditDeliveryService deliveryService;
    public IdentityAuditSchedule(IdentityAuditDeliveryService deliveryService) { this.deliveryService=deliveryService; }
    /** 每轮最多20条，单条失败保留数据库重试时间；不记录异常内的请求凭据。 */
    @Scheduled(fixedDelayString="${ray.audit.delivery-delay-ms}")
    public void dispatch() {
        try { deliveryService.dispatchBatch(); }
        catch(RuntimeException exception) { log.warn("[管理审计] 调度暂不可用，exceptionType={}",exception.getClass().getSimpleName()); }
    }
}
