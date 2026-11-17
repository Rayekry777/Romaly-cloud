package com.roamly.product.job;

import com.roamly.product.service.ProductAuditDeliveryService;

import com.roamly.infrastructure.observability.XxlJobTrace;
import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.handler.annotation.XxlJob;
import io.opentelemetry.api.OpenTelemetry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

/** 由XXL-JOB统一唤醒product审计Outbox投递。 */
@Component
@ConditionalOnExpression("'${ray.audit.transport:disabled}' == 'rocketmq' "
        + "and ${ray.job.enabled:false}")
public class ProductAuditDeliveryJob {
    private final ProductAuditDeliveryService delivery;
    private final XxlJobTrace trace;

    public ProductAuditDeliveryJob(ProductAuditDeliveryService delivery,
            OpenTelemetry telemetry) {
        this.delivery = delivery;
        this.trace = new XxlJobTrace(telemetry);
    }

    /** 投递有限批次，并把任一保留事件报告为调度失败。 */
    @XxlJob("productAuditDelivery")
    public void execute() {
        trace.run("productAuditDelivery", () -> {
            ProductAuditDeliveryService.DeliveryResult result = delivery.dispatchBatch();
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
