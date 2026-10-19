package com.roamly.merchant;

import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.handler.annotation.XxlJob;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** 由XXL-JOB唤醒入驻提交窗口恢复。 */
@Component
@ConditionalOnProperty(prefix = "ray.job", name = "enabled", havingValue = "true")
public class MerchantApplicationSubmissionRecoveryJob {
    private final MerchantApplicationSubmissionRecoveryService recovery;

    public MerchantApplicationSubmissionRecoveryJob(MerchantApplicationSubmissionRecoveryService recovery) {
        this.recovery = recovery;
    }

    @XxlJob("merchantApplicationSubmissionRecovery")
    public void execute() {
        var result = recovery.recoverBatch();
        String summary = "processed=%d,recovered=%d,cancelled=%d,retained=%d".formatted(
                result.processed(), result.recovered(), result.cancelled(), result.retained());
        XxlJobHelper.log(summary);
        if (result.retained() > 0) XxlJobHelper.handleFail(summary);
        else XxlJobHelper.handleSuccess(summary);
    }
}
