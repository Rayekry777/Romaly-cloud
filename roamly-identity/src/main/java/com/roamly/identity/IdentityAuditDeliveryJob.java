package com.roamly.identity;

import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.handler.annotation.XxlJob;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

/** 由XXL-JOB统一唤醒identity审计与会话失效Outbox投递。 */
@Component
@ConditionalOnExpression("${ray.audit.delivery-enabled:true} and ${ray.job.enabled:false}")
public class IdentityAuditDeliveryJob {
    private final IdentityAuditDeliveryService deliveryService;

    public IdentityAuditDeliveryJob(IdentityAuditDeliveryService deliveryService) {
        this.deliveryService = deliveryService;
    }

    /** 投递一个有限批次，并让调度中心感知保留待重试的事件。 */
    @XxlJob("identityAuditDelivery")
    public void execute() {
        IdentityAuditDeliveryService.DeliveryResult result = deliveryService.dispatchBatch();
        String summary = "processed=%d,confirmed=%d,retained=%d"
                .formatted(result.processed(), result.confirmed(), result.retained());
        XxlJobHelper.log(summary);
        if (result.retained() > 0) XxlJobHelper.handleFail(summary);
        else XxlJobHelper.handleSuccess(summary);
    }
}
