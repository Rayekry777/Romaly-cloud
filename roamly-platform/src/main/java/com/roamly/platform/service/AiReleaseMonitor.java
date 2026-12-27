package com.roamly.platform.service;

import com.roamly.platform.repository.AiConfigRepository.Revision;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** 仅记录本部署最新发布的聚合状态，不以版本号、实例或管理员作为标签。 */
@Component
public class AiReleaseMonitor implements MeterBinder {
    private final AtomicInteger state = new AtomicInteger(-1);

    /** 未核验为 -1，全部回执匹配为 0，明确失败、错版或逾期未齐为 1。 */
    @Override
    public void bindTo(MeterRegistry registry) {
        registry.gauge("roamly.voice.release.unconfirmed", state);
    }

    void unknown() {
        state.set(-1);
    }

    void observe(Revision target, Map<String, Object> status) {
        boolean failed = "FAILED".equals(status.get("status"));
        if (status.get("instances") instanceof List<?> rows) {
            for (Object item : rows) {
                if (!(item instanceof Map<?, ?> row)) continue;
                failed |= "FAILED".equals(row.get("status"))
                        || row.get("revision") != null && !Long.toString(target.id()).equals(row.get("revision"))
                        || row.get("checksum") != null && !target.checksum().equals(row.get("checksum"));
            }
        }
        if (failed) state.set(1);
        else if ("ACTIVE".equals(status.get("status"))) state.set(0);
        else state.set(target.createdAt().plusSeconds(30).isAfter(Instant.now()) ? -1 : 1);
    }
}
