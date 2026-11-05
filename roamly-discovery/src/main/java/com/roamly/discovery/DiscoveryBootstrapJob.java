package com.roamly.discovery;

import com.roamly.infrastructure.observability.XxlJobTrace;
import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.handler.annotation.XxlJob;
import io.opentelemetry.api.OpenTelemetry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Runs one full or resumed calibration of the two discovery projections. */
@Component
@ConditionalOnProperty(prefix = "ray.job", name = "enabled", havingValue = "true")
public class DiscoveryBootstrapJob {
    private final DiscoveryBootstrapService bootstrap;
    private final XxlJobTrace trace;

    public DiscoveryBootstrapJob(DiscoveryBootstrapService bootstrap, OpenTelemetry telemetry) {
        this.bootstrap = bootstrap;
        this.trace = new XxlJobTrace(telemetry);
    }

    @XxlJob("discoveryProjectionBootstrap")
    public void execute() {
        trace.run("discoveryProjectionBootstrap", () -> {
            var result = bootstrap.calibrate();
            String summary = "shopsApplied=%d,shopsRemoved=%d,productsApplied=%d,productsRemoved=%d"
                    .formatted(result.shops().applied(), result.shops().removed(),
                            result.products().applied(), result.products().removed());
            XxlJobHelper.log(summary);
            XxlJobHelper.handleSuccess(summary);
            return true;
        });
    }
}
