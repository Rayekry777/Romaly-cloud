package com.roamly.product.job;

import com.roamly.infrastructure.event.SeataOutboxOutcomeRecovery;
import com.roamly.infrastructure.observability.XxlJobTrace;
import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.handler.annotation.XxlJob;
import io.opentelemetry.api.OpenTelemetry;
import java.time.Duration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

/** 由XXL-JOB统一唤醒Product UNKNOWN Outbox的有限Seata终态恢复。 */
@Component
@ConditionalOnExpression("${seata.enabled:false} and ${ray.job.enabled:false}")
public class ProductGlobalOutcomeRecoveryJob {
    private final SeataOutboxOutcomeRecovery recovery;
    private final XxlJobTrace trace;

    public ProductGlobalOutcomeRecoveryJob(SeataOutboxOutcomeRecovery recovery,
            OpenTelemetry telemetry) {
        this.recovery = recovery;
        this.trace = new XxlJobTrace(telemetry);
    }

    /** 只接受TC明确终态；仍无终态的XID保留原记录并向调度中心报告失败。 */
    @XxlJob("productGlobalOutcomeRecovery")
    public void execute() {
        trace.run("productGlobalOutcomeRecovery", () -> {
            SeataOutboxOutcomeRecovery.Batch batch = recovery.recover(Duration.ofSeconds(1), 20);
            String summary = "scanned=%d,committed=%d,rolledBack=%d,held=%d,alreadyResolved=%d"
                    .formatted(batch.scanned(), batch.committed(), batch.rolledBack(),
                            batch.held(), batch.alreadyResolved());
            XxlJobHelper.log(summary);
            if (batch.held() > 0) {
                XxlJobHelper.handleFail(summary);
            } else {
                XxlJobHelper.handleSuccess(summary);
            }
            return batch.held() == 0;
        });
    }
}
