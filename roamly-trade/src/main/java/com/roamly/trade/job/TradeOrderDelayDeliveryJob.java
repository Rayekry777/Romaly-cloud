package com.roamly.trade.job;

import com.roamly.trade.event.TradeOrderDelayPublisher;

import com.roamly.infrastructure.observability.XxlJobTrace;
import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.handler.annotation.XxlJob;
import io.opentelemetry.api.OpenTelemetry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

/** Uses XXL-JOB to wake the finite delayed-order Outbox publisher without a local polling thread. */
@Component
@ConditionalOnExpression("${ray.job.enabled:false} and ${ray.rocketmq.order-delay-enabled:false}")
public class TradeOrderDelayDeliveryJob {
    private static final int BATCH_SIZE = 20;
    private final TradeOrderDelayPublisher publisher;
    private final XxlJobTrace trace;

    public TradeOrderDelayDeliveryJob(TradeOrderDelayPublisher publisher, OpenTelemetry telemetry) {
        this.publisher = publisher;
        this.trace = new XxlJobTrace(telemetry);
    }

    /** Publishes a bounded batch and reports retained events as a scheduler failure. */
    @XxlJob("tradeOrderDelayDelivery")
    public void execute() {
        trace.run("tradeOrderDelayDelivery", () -> {
            int processed = 0;
            int confirmed = 0;
            int retained = 0;
            while (processed < BATCH_SIZE) {
                TradeOrderDelayPublisher.PublishResult result = publisher.publishNext();
                if (result == TradeOrderDelayPublisher.PublishResult.EMPTY) break;
                processed++;
                if (result == TradeOrderDelayPublisher.PublishResult.CONFIRMED) confirmed++;
                else retained++;
            }
            String summary = "processed=%d,confirmed=%d,retained=%d"
                    .formatted(processed, confirmed, retained);
            XxlJobHelper.log(summary);
            if (retained > 0) XxlJobHelper.handleFail(summary);
            else XxlJobHelper.handleSuccess(summary);
            return retained == 0;
        });
    }
}
