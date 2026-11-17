package com.roamly.trade.job;

import com.roamly.trade.service.ProductGlobalCommitDeliveryService;

import com.roamly.infrastructure.observability.XxlJobTrace;
import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.handler.annotation.XxlJob;
import io.opentelemetry.api.OpenTelemetry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Wakes durable product global-commit callbacks without a local polling thread. */
@Component
@ConditionalOnProperty(name = "ray.job.enabled", havingValue = "true")
public class ProductGlobalCommitDeliveryJob {
    private final ProductGlobalCommitDeliveryService delivery;
    private final XxlJobTrace trace;

    public ProductGlobalCommitDeliveryJob(ProductGlobalCommitDeliveryService delivery,
            OpenTelemetry telemetry) {
        this.delivery = delivery;
        this.trace = new XxlJobTrace(telemetry);
    }

    /** Processes one bounded batch and reports retained callbacks as a scheduler failure. */
    @XxlJob("tradeProductGlobalCommitDelivery")
    public void execute() {
        trace.run("tradeProductGlobalCommitDelivery", () -> {
            ProductGlobalCommitDeliveryService.DeliveryResult result = delivery.dispatchBatch();
            String summary = "discovered=%d,processed=%d,confirmed=%d,retained=%d".formatted(
                    result.discovered(), result.processed(), result.confirmed(), result.retained());
            XxlJobHelper.log(summary);
            if (result.retained() > 0) XxlJobHelper.handleFail(summary);
            else XxlJobHelper.handleSuccess(summary);
            return result.retained() == 0;
        });
    }
}
