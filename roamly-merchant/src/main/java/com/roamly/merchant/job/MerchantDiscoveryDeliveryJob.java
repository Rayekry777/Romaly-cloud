package com.roamly.merchant.job;

import com.roamly.merchant.service.MerchantDiscoveryDeliveryService;

import com.roamly.infrastructure.observability.XxlJobTrace;
import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.handler.annotation.XxlJob;
import io.opentelemetry.api.OpenTelemetry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

/** 由XXL-JOB唤醒门店发现Outbox有限批次投递。 */
@Component
@ConditionalOnExpression("${ray.discovery.events.enabled:false} and ${ray.job.enabled:false}")
public class MerchantDiscoveryDeliveryJob {
    private final MerchantDiscoveryDeliveryService delivery;
    private final XxlJobTrace trace;

    public MerchantDiscoveryDeliveryJob(MerchantDiscoveryDeliveryService delivery, OpenTelemetry telemetry) {
        this.delivery = delivery;
        this.trace = new XxlJobTrace(telemetry);
    }

    /** 投递一批并将保留重试状态反馈给调度中心。 */
    @XxlJob("merchantDiscoveryDelivery")
    public void execute() {
        trace.run("merchantDiscoveryDelivery", () -> {
            MerchantDiscoveryDeliveryService.DeliveryResult result = delivery.dispatchBatch();
            String summary = "processed=%d,confirmed=%d,retained=%d"
                    .formatted(result.processed(), result.confirmed(), result.retained());
            XxlJobHelper.log(summary);
            if (result.retained() > 0) XxlJobHelper.handleFail(summary);
            else XxlJobHelper.handleSuccess(summary);
            return result.retained() == 0;
        });
    }
}
