package com.roamly.platform;

import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.handler.annotation.XxlJob;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** 暴露由XXL-JOB统一调度的平台媒体清理处理器。 */
@Component
@ConditionalOnProperty(prefix = "ray.job", name = "enabled", havingValue = "true")
public class PlatformMediaCleanupJob {
    private final PlatformMediaCleanupService cleanupService;

    public PlatformMediaCleanupJob(PlatformMediaCleanupService cleanupService) {
        this.cleanupService = cleanupService;
    }

    /** 清理一批过期或待重试媒体，并把失败统计返回调度中心。 */
    @XxlJob("platformMediaCleanup")
    public void execute() {
        PlatformMediaCleanupService.CleanupResult result = cleanupService.cleanupOnce();
        String summary = "businessMarked=%d,businessDeleted=%d,businessFailed=%d,consumerMarked=%d,consumerDeleted=%d,consumerFailed=%d"
                .formatted(result.markedBusiness(), result.deletedBusiness(), result.failedBusiness(),
                        result.markedConsumer(), result.deletedConsumer(), result.failedConsumer());
        XxlJobHelper.log(summary);
        if (result.failures() > 0) XxlJobHelper.handleFail(summary);
        else XxlJobHelper.handleSuccess(summary);
    }
}
