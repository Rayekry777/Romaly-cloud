package com.roamly.merchant.job;

import com.roamly.merchant.service.MerchantRealtimeDeliveryService;

import com.roamly.infrastructure.observability.XxlJobTrace;
import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.handler.annotation.XxlJob;
import io.opentelemetry.api.OpenTelemetry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

/** 由XXL-JOB统一唤醒merchant实时Outbox投递。 */
@Component
@ConditionalOnExpression("'${ray.realtime.transport:disabled}' == 'rocketmq' and ${ray.job.enabled:false}")
public class MerchantRealtimeDeliveryJob {
    private final MerchantRealtimeDeliveryService deliveryService;
    private final XxlJobTrace trace;

    public MerchantRealtimeDeliveryJob(MerchantRealtimeDeliveryService deliveryService, OpenTelemetry telemetry) {
        this.deliveryService = deliveryService;
        this.trace = new XxlJobTrace(telemetry);
    }

    /** 投递一个有限批次，并让调度中心感知保留待重试的事件。 */
    @XxlJob("merchantRealtimeDelivery")
    public void execute() {
        trace.run("merchantRealtimeDelivery", () -> {
            MerchantRealtimeDeliveryService.DeliveryResult result = deliveryService.dispatchBatch();
            String summary = "processed=%d,confirmed=%d,retained=%d"
                    .formatted(result.processed(), result.confirmed(), result.retained());
            XxlJobHelper.log(summary);
            if (result.retained() > 0) XxlJobHelper.handleFail(summary);
            else XxlJobHelper.handleSuccess(summary);
            return result.retained() == 0;
        });
    }
}
