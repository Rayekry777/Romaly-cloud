package com.roamly.merchant.job;

import com.roamly.merchant.service.MerchantApplicationSubmissionRecoveryService;

import com.roamly.infrastructure.observability.XxlJobTrace;
import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.handler.annotation.XxlJob;
import io.opentelemetry.api.OpenTelemetry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** 由XXL-JOB唤醒入驻提交窗口恢复。 */
@Component
@ConditionalOnProperty(prefix = "ray.job", name = "enabled", havingValue = "true")
public class MerchantApplicationSubmissionRecoveryJob {
    private final MerchantApplicationSubmissionRecoveryService recovery;
    private final XxlJobTrace trace;

    public MerchantApplicationSubmissionRecoveryJob(
            MerchantApplicationSubmissionRecoveryService recovery, OpenTelemetry telemetry) {
        this.recovery = recovery;
        this.trace = new XxlJobTrace(telemetry);
    }

    @XxlJob("merchantApplicationSubmissionRecovery")
    public void execute() {
        trace.run("merchantApplicationSubmissionRecovery", () -> {
            var result = recovery.recoverBatch();
            String summary = "processed=%d,recovered=%d,cancelled=%d,retained=%d".formatted(
                    result.processed(), result.recovered(), result.cancelled(), result.retained());
            XxlJobHelper.log(summary);
            if (result.retained() > 0) XxlJobHelper.handleFail(summary);
            else XxlJobHelper.handleSuccess(summary);
            return result.retained() == 0;
        });
    }
}
