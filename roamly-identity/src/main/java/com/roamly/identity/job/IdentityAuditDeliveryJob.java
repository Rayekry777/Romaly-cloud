package com.roamly.identity.job;

import com.roamly.identity.service.IdentityAuditDeliveryService;

import com.roamly.infrastructure.observability.XxlJobTrace;
import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.handler.annotation.XxlJob;
import io.opentelemetry.api.OpenTelemetry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

/** 由XXL-JOB统一唤醒identity审计与会话失效Outbox投递。 */
@Component
@ConditionalOnExpression("${ray.audit.delivery-enabled:true} and ${ray.job.enabled:false}")
public class IdentityAuditDeliveryJob {
    private final IdentityAuditDeliveryService deliveryService;
    private final XxlJobTrace trace;

    public IdentityAuditDeliveryJob(IdentityAuditDeliveryService deliveryService, OpenTelemetry telemetry) {
        this.deliveryService = deliveryService;
        this.trace = new XxlJobTrace(telemetry);
    }

    /** 投递一个有限批次，并让调度中心感知保留待重试的事件。 */
    @XxlJob("identityAuditDelivery")
    public void execute() {
        trace.run("identityAuditDelivery", () -> {
            IdentityAuditDeliveryService.DeliveryResult result = deliveryService.dispatchBatch();
            String summary = "processed=%d,confirmed=%d,retained=%d"
                    .formatted(result.processed(), result.confirmed(), result.retained());
            XxlJobHelper.log(summary);
            if (result.retained() > 0) XxlJobHelper.handleFail(summary);
            else XxlJobHelper.handleSuccess(summary);
            return result.retained() == 0;
        });
    }
}
