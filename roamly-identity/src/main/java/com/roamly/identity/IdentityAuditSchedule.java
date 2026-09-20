package com.roamly.identity;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.*;

/** 阶段20接入XXL-JOB前的显式临时调度，关闭调度不会停止业务审计持久化。 */
@Slf4j
@Configuration
@EnableScheduling
@ConditionalOnProperty(name="ray.audit.delivery-enabled",havingValue="true",matchIfMissing=true)
public class IdentityAuditSchedule {
    private final IdentityAuditPublisher publisher;
    public IdentityAuditSchedule(IdentityAuditPublisher publisher) { this.publisher=publisher; }
    /** 每轮最多20条，单条失败保留数据库重试时间；不记录异常内的请求凭据。 */
    @Scheduled(fixedDelayString="${ray.audit.delivery-delay-ms}")
    public void dispatch() {
        try { for(int i=0;i<20 && publisher.publishNext();i++) { } }
        catch(RuntimeException exception) { log.warn("[管理审计] 调度暂不可用，exceptionType={}",exception.getClass().getSimpleName()); }
    }
}
