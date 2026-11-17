package com.roamly.trade.job;

import com.roamly.trade.service.VoucherOrderExpiryService;

import com.roamly.infrastructure.observability.XxlJobTrace;
import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.handler.annotation.XxlJob;
import io.opentelemetry.api.OpenTelemetry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** 由XXL-JOB每30秒唤醒过期待支付订单补偿扫描。 */
@Component
@ConditionalOnProperty(prefix = "ray.job", name = "enabled", havingValue = "true")
public class VoucherOrderExpiryJob {
    private final VoucherOrderExpiryService expiry;
    private final XxlJobTrace trace;

    public VoucherOrderExpiryJob(VoucherOrderExpiryService expiry, OpenTelemetry telemetry) {
        this.expiry = expiry;
        this.trace = new XxlJobTrace(telemetry);
    }

    /** 执行一个有限批次，并让调度中心感知仍需重试的订单。 */
    @XxlJob("tradeOrderExpiry")
    public void execute() {
        trace.run("tradeOrderExpiry", () -> {
            VoucherOrderExpiryService.ScanResult result = expiry.scanBatch();
            String summary = "scanned=%d,closed=%d,retained=%d"
                    .formatted(result.scanned(), result.closed(), result.retained());
            XxlJobHelper.log(summary);
            if (result.retained() > 0) XxlJobHelper.handleFail(summary);
            else XxlJobHelper.handleSuccess(summary);
            return result.retained() == 0;
        });
    }
}
