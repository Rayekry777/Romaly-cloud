package com.roamly.support.job;

import com.roamly.support.service.SupportAuditDeliveryService;

import com.roamly.infrastructure.observability.XxlJobTrace;
import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.handler.annotation.XxlJob;
import io.opentelemetry.api.OpenTelemetry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

/** 由XXL-JOB统一唤醒support审计Outbox投递，避免与本地轮询并存。 */
@Component
@ConditionalOnExpression("'${ray.audit.transport:disabled}' == 'http-outbox' "
        + "and ${ray.job.enabled:false}")
public class SupportAuditDeliveryJob {
    private final SupportAuditDeliveryService delivery;
    private final XxlJobTrace trace;

    public SupportAuditDeliveryJob(SupportAuditDeliveryService delivery,
            OpenTelemetry telemetry) {
        this.delivery = delivery;
        this.trace = new XxlJobTrace(telemetry);
    }

    /** 投递有限批次，并让调度中心感知仍保留待重试的事件。 */
    @XxlJob("supportAuditDelivery")
    public void execute() {
        trace.run("supportAuditDelivery", () -> {
            SupportAuditDeliveryService.DeliveryResult result = delivery.dispatchBatch();
            String summary = "processed=%d,confirmed=%d,retained=%d"
                    .formatted(result.processed(), result.confirmed(), result.retained());
            XxlJobHelper.log(summary);
            if (result.retained() > 0) {
                XxlJobHelper.handleFail(summary);
            } else {
                XxlJobHelper.handleSuccess(summary);
            }
            return result.retained() == 0;
        });
    }
}
