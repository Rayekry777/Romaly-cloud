package com.roamly.support.event;

import com.roamly.api.platform.AuditAppendCommand;
import com.roamly.api.platform.AuditReceipt;
import com.roamly.clients.platform.PlatformAuditClient;
import com.roamly.infrastructure.event.JdbcOutbox;
import feign.FeignException;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Scope;
import java.time.Duration;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

/** 在support业务提交后可重试地投递审计Outbox，不占用业务事务。 */
@Service
@ConditionalOnProperty(name = "ray.audit.transport", havingValue = "http-outbox")
public class SupportAuditPublisher {
    private static final Logger log = LoggerFactory.getLogger(SupportAuditPublisher.class);
    private final JdbcOutbox outbox;
    private final PlatformAuditClient platform;
    private final JsonMapper json = JsonMapper.builder().build();

    @Autowired
    public SupportAuditPublisher(JdbcTemplate jdbc, PlatformTransactionManager transactions,
            PlatformAuditClient platform) {
        this(new JdbcOutbox(jdbc, transactions), platform);
    }

    SupportAuditPublisher(JdbcOutbox outbox, PlatformAuditClient platform) {
        this.outbox = outbox;
        this.platform = platform;
    }

    /** 最多投递一条；platform确认幂等落库后才确认本地事件。 */
    public PublishResult publishNext() {
        var delivery = outbox.claim(Duration.ofSeconds(30), "roamly-support",
                SupportAuditEventStore.EVENT_TYPE);
        if (delivery == null) return PublishResult.EMPTY;
        try {
            var command = json.treeToValue(
                    delivery.event().payload(), AuditAppendCommand.class);
            SpanContext active = Span.current().getSpanContext();
            String traceId = active.isValid()
                    ? active.getTraceId() : UUID.randomUUID().toString().replace("-", "");
            String spanId = active.isValid()
                    ? active.getSpanId() : UUID.randomUUID().toString().replace("-", "").substring(0, 16);
            TraceFlags flags = active.isValid() ? active.getTraceFlags() : TraceFlags.getSampled();
            String traceparent = "00-" + traceId + "-" + spanId + "-"
                    + (flags.isSampled() ? "01" : "00");
            Span transport = active.isValid() ? null : Span.wrap(SpanContext.create(
                    traceId, spanId, flags, TraceState.getDefault()));
            AuditReceipt receipt;
            try (Scope ignored = transport == null ? () -> { } : transport.makeCurrent()) {
                receipt = platform.append(delivery.event().eventId(), command,
                        delivery.event().traceId(), traceparent);
            }
            if (receipt == null || receipt.auditId() == null
                    || !receipt.auditId().matches("[1-9][0-9]{0,18}")) {
                throw new IllegalStateException("Invalid audit receipt");
            }
            if (!outbox.confirm(delivery)) {
                log.warn("[客服审计] platform已确认但Outbox租约失效，eventId={}",
                        delivery.event().eventId());
                return PublishResult.RETAINED;
            }
            return PublishResult.CONFIRMED;
        } catch (RuntimeException exception) {
            int status = exception instanceof FeignException feign ? feign.status() : -1;
            String responseCode = exception instanceof FeignException feign
                    ? responseCode(feign) : "CLIENT_FAILURE";
            boolean requiresReview = status >= 400 && status < 500 && status != 429;
            outbox.retry(delivery, Duration.ofSeconds(requiresReview ? 3600 : 5));
            log.warn("[客服审计] 投递保留待重试，eventId={}，status={}，responseCode={}，"
                            + "requiresReview={}，failureType={}",
                    delivery.event().eventId(), status, responseCode, requiresReview,
                    exception.getClass().getSimpleName());
            return PublishResult.RETAINED;
        }
    }

    /** 只提取稳定错误码，日志不包含内部签名、正文或应答原文。 */
    private String responseCode(FeignException exception) {
        try {
            String code = json.readTree(exception.contentUTF8()).path("code").asString();
            return code.matches("[A-Z][A-Z0-9_]{1,63}") ? code : "UNKNOWN";
        } catch (RuntimeException ignored) {
            return "UNKNOWN";
        }
    }

    /** 单条投递结果，不暴露事件载荷或凭据。 */
    public enum PublishResult { EMPTY, CONFIRMED, RETAINED }
}
