package com.roamly.support.job;

import com.roamly.support.service.SupportMaintenanceService;

import com.roamly.infrastructure.observability.XxlJobTrace;
import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.handler.annotation.XxlJob;
import io.opentelemetry.api.OpenTelemetry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** 由XXL-JOB唤醒客服SLA刷新与空闲关闭，不建立本地轮询线程。 */
@Component
@ConditionalOnProperty(prefix = "ray.job", name = "enabled", havingValue = "true")
public class SupportMaintenanceJob {
    private final SupportMaintenanceService maintenance;
    private final XxlJobTrace trace;

    public SupportMaintenanceJob(SupportMaintenanceService maintenance,
            OpenTelemetry telemetry) {
        this.maintenance = maintenance;
        this.trace = new XxlJobTrace(telemetry);
    }

    /** 刷新当前已超时的活动工单。 */
    @XxlJob("supportSlaRefresh")
    public void refreshSla() {
        trace.run("supportSlaRefresh", () -> success(
                "slaBreached=" + maintenance.refreshSlaBreaches()));
    }

    /** 关闭七天无活动的已解决或等待申请人工单。 */
    @XxlJob("supportIdleClose")
    public void closeIdle() {
        trace.run("supportIdleClose", () -> success(
                "closed=" + maintenance.closeIdleTickets()));
    }

    private boolean success(String summary) {
        XxlJobHelper.log(summary);
        XxlJobHelper.handleSuccess(summary);
        return true;
    }
}
