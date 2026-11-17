package com.roamly.merchant.job;

import com.roamly.merchant.service.MerchantReviewMediaRecoveryService;

import com.roamly.infrastructure.observability.XxlJobTrace;
import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.handler.annotation.XxlJob;
import io.opentelemetry.api.OpenTelemetry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** 由XXL-JOB统一唤醒点评媒体提交窗口恢复。 */
@Component
@ConditionalOnProperty(prefix = "ray.job", name = "enabled", havingValue = "true")
public class MerchantReviewMediaRecoveryJob {
    private final MerchantReviewMediaRecoveryService recoveryService;
    private final XxlJobTrace trace;

    public MerchantReviewMediaRecoveryJob(
            MerchantReviewMediaRecoveryService recoveryService, OpenTelemetry telemetry) {
        this.recoveryService = recoveryService;
        this.trace = new XxlJobTrace(telemetry);
    }

    /** 恢复一个有限批次，并让调度中心感知仍需重试的变更。 */
    @XxlJob("merchantReviewMediaRecovery")
    public void execute() {
        trace.run("merchantReviewMediaRecovery", () -> {
            MerchantReviewMediaRecoveryService.RecoveryResult result = recoveryService.recoverBatch();
            String summary = "processed=%d,recovered=%d,retained=%d"
                    .formatted(result.processed(), result.recovered(), result.retained());
            XxlJobHelper.log(summary);
            if (result.retained() > 0) XxlJobHelper.handleFail(summary);
            else XxlJobHelper.handleSuccess(summary);
            return result.retained() == 0;
        });
    }
}
