package com.roamly.product.job;

import com.roamly.infrastructure.event.SeataOutboxOutcomeRecovery;
import java.time.Duration;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/** 对回调失败、进程中断留下的UNKNOWN商品事件执行有限Seata终态恢复。 */
@Slf4j
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnExpression("${seata.enabled:false} and !${ray.job.enabled:false}")
public class ProductOutboxGlobalOutcomeSchedule {
    private final SeataOutboxOutcomeRecovery recovery;

    public ProductOutboxGlobalOutcomeSchedule(SeataOutboxOutcomeRecovery recovery) {
        this.recovery = recovery;
    }

    /** 只接受TC明确Committed/Rollbacked/TimeoutRollbacked，其余状态继续保留。 */
    @Scheduled(initialDelayString = "${ray.outbox.global-outcome.initial-delay-ms:5000}",
            fixedDelayString = "${ray.outbox.global-outcome.recovery-delay-ms:5000}")
    public void recoverUnknown() {
        try {
            var batch = recovery.recover(Duration.ofSeconds(1), 20);
            if (batch.scanned() > 0) {
                log.info("[商品Outbox] 全局终态恢复完成，scanned={}，committed={}，rolledBack={}，held={}",
                        batch.scanned(), batch.committed(), batch.rolledBack(), batch.held());
            }
        } catch (RuntimeException exception) {
            log.warn("[商品Outbox] 全局终态恢复暂不可用，failureType={}",
                    exception.getClass().getSimpleName());
        }
    }
}
