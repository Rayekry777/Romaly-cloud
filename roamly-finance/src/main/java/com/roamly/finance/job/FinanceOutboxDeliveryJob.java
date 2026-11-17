package com.roamly.finance.job;

import com.roamly.finance.event.FinanceOutboxPublisher;

import com.roamly.infrastructure.observability.XxlJobTrace;
import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.handler.annotation.XxlJob;
import io.opentelemetry.api.OpenTelemetry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

/** 由XXL-JOB有限批次投递finance已提交Outbox。 */
@Component
@ConditionalOnExpression("${ray.job.enabled:false} and ${ray.rocketmq.finance-producer-enabled:false}")
public class FinanceOutboxDeliveryJob {
    private final FinanceOutboxPublisher publisher;
    private final XxlJobTrace trace;

    /** 创建带追踪的Outbox投递任务。 */
    public FinanceOutboxDeliveryJob(FinanceOutboxPublisher publisher, OpenTelemetry telemetry) {
        this.publisher = publisher; this.trace = new XxlJobTrace(telemetry);
    }

    /** 投递最多20条事件，存在保留重试时向调度中心报告失败。 */
    @XxlJob("financeOutboxDelivery")
    public void execute() {
        trace.run("financeOutboxDelivery", () -> {
            int processed = 0, confirmed = 0, retained = 0;
            while (processed < 20) {
                FinanceOutboxPublisher.PublishResult result = publisher.publishNext();
                if (result == FinanceOutboxPublisher.PublishResult.EMPTY) break;
                processed++;
                if (result == FinanceOutboxPublisher.PublishResult.CONFIRMED) confirmed++;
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
