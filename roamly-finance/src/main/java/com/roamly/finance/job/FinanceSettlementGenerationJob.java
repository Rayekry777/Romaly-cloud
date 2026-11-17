package com.roamly.finance.job;

import com.roamly.finance.service.FinanceSettlementCoordinator;

import com.roamly.infrastructure.observability.XxlJobTrace;
import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.handler.annotation.XxlJob;
import io.opentelemetry.api.OpenTelemetry;
import java.time.Clock;
import java.time.LocalDate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** 北京时间每日02:00生成T+1结算批次并执行首次Mock出款。 */
@Component
@ConditionalOnProperty(prefix = "ray.job", name = "enabled", havingValue = "true")
public class FinanceSettlementGenerationJob {
    private final FinanceSettlementCoordinator coordinator;
    private final XxlJobTrace trace;
    private final Clock clock;

    public FinanceSettlementGenerationJob(FinanceSettlementCoordinator coordinator,
            OpenTelemetry telemetry, Clock clock) {
        this.coordinator = coordinator; this.trace = new XxlJobTrace(telemetry);
        this.clock = clock;
    }

    @XxlJob("financeSettlementGeneration")
    public void execute() {
        trace.run("financeSettlementGeneration", () -> {
            String parameter = XxlJobHelper.getJobParam();
            LocalDate date = parameter == null || parameter.isBlank()
                    ? LocalDate.now(clock) : LocalDate.parse(parameter.trim());
            var result = coordinator.run(date, 100);
            String summary = "date=%s,created=%d,reused=%d,executed=%d".formatted(
                    date, result.created(), result.reused(), result.executed());
            XxlJobHelper.log(summary); XxlJobHelper.handleSuccess(summary);
            return true;
        });
    }
}
