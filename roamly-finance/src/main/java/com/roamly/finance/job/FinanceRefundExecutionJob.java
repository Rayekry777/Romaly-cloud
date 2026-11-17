package com.roamly.finance.job;

import com.roamly.finance.service.FinanceRefundExecutionCoordinator;

import com.roamly.infrastructure.observability.XxlJobTrace;
import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.handler.annotation.XxlJob;
import io.opentelemetry.api.OpenTelemetry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** 每30秒扫描到期退款任务，补偿消息丢失与租约超时。 */
@Component
@ConditionalOnProperty(prefix = "ray.job", name = "enabled", havingValue = "true")
public class FinanceRefundExecutionJob {
    private final FinanceRefundExecutionCoordinator coordinator;
    private final XxlJobTrace trace;

    /** 创建有限批次退款恢复任务。 */
    public FinanceRefundExecutionJob(FinanceRefundExecutionCoordinator coordinator,
            OpenTelemetry telemetry) {
        this.coordinator = coordinator; this.trace = new XxlJobTrace(telemetry);
    }

    /** 执行最多20个到期任务并记录处理数量。 */
    @XxlJob("financeRefundExecution")
    public void execute() {
        trace.run("financeRefundExecution", () -> {
            int processed = coordinator.scan(20);
            String summary = "processed=%d".formatted(processed);
            XxlJobHelper.log(summary); XxlJobHelper.handleSuccess(summary);
            return true;
        });
    }
}
