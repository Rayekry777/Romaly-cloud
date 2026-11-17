package com.roamly.identity.job;

import com.roamly.identity.service.IdentityAvatarRecoveryService;

import com.roamly.infrastructure.observability.XxlJobTrace;
import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.handler.annotation.XxlJob;
import io.opentelemetry.api.OpenTelemetry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** 统一由XXL-JOB触发消费者头像租约恢复，不启动额外本地定时器。 */
@Component @ConditionalOnProperty(prefix="ray.job",name="enabled",havingValue="true")
public class IdentityAvatarRecoveryJob {
    private final IdentityAvatarRecoveryService recovery;
    private final XxlJobTrace trace;
    public IdentityAvatarRecoveryJob(IdentityAvatarRecoveryService recovery,OpenTelemetry telemetry) { this.recovery=recovery;this.trace=new XxlJobTrace(telemetry); }
    /** 调度有限批次，未完成操作留待租约到期重试。 */
    @XxlJob("identityAvatarRecovery")
    public void execute() {
        trace.run("identityAvatarRecovery",()->{
            var result=recovery.recoverBatch();
            String summary="processed=%d,completed=%d,retained=%d".formatted(result.processed(),result.completed(),result.retained());
            XxlJobHelper.log(summary);
            if(result.retained()>0) XxlJobHelper.handleFail(summary);else XxlJobHelper.handleSuccess(summary);
            return result.retained()==0;
        });
    }
}
