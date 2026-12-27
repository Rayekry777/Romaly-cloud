package com.roamly.identity.job;

import com.roamly.identity.repository.AgentRetentionRepository;
import com.roamly.identity.repository.AgentRetentionRepository.Window;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.time.Instant;

/** 独立、显式、默认关闭的单批维护命令。无 HTTP 或定时入口，配置发布从不调用。 */
@Slf4j
@Component
@Profile("memory-maintenance")
@ConditionalOnProperty(name = "roamly.memory.maintenance.enabled", havingValue = "true")
@RequiredArgsConstructor
public class AgentRetentionMaintenance implements ApplicationRunner {
    private final AgentRetentionRepository repository;

    private static String value(ApplicationArguments args, String name) {
        var values = args.getOptionValues(name);
        if (values == null || values.size() != 1) throw new IllegalArgumentException("Missing " + name);
        return values.get(0);
    }

    /** 默认只预览。执行要求显式确认、指定 UTC 截点和精确的待影响记录数。 */
    @Override
    public void run(ApplicationArguments args) {
        Instant asOf = Instant.parse(value(args, "memory-as-of"));
        if (asOf.isAfter(Instant.now())) throw new IllegalArgumentException("Future retention cutoff");
        var window = new Window(Integer.parseInt(value(args, "memory-from-days")),
                Integer.parseInt(value(args, "memory-to-days")), asOf.toEpochMilli());
        var preview = repository.preview(window);
        long affected = preview.get("affectedPreferences") + preview.get("affectedSignals");
        log.info("[记忆维护] 固定截点={}，影响人数={}，证据条数={}", asOf, preview.get("affectedUsers"), affected);
        if (!args.containsOption("memory-confirm-count")) return;
        if (Long.parseLong(value(args, "memory-confirm-count")) != affected)
            throw new IllegalArgumentException("Retention count changed; preview again");
        log.info("[记忆维护] 已清除本批证据，条数={}", repository.clearBatch(window));
    }
}
