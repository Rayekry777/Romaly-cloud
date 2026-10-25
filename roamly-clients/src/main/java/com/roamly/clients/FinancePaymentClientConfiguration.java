package com.roamly.clients;

import com.roamly.infrastructure.security.ServiceRequestProof;
import feign.Logger;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import feign.Retryer;
import java.net.URI;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;

/** 限定trade只能解析和提交finance支付事实。 */
public class FinancePaymentClientConfiguration {
    private static final String CAPTURE = "/internal/v1/payments/captures";
    private static final Pattern RESOLUTION = Pattern.compile(
            "/internal/v1/payments/orders/[1-9][0-9]{0,18}/resolutions/[a-f0-9]{64}");

    @Bean Retryer financePaymentRetryer() { return Retryer.NEVER_RETRY; }
    @Bean Logger.Level financePaymentLoggerLevel() { return Logger.Level.NONE; }

    @Bean RequestInterceptor financePaymentSigner(
            @Value("${ray.internal.finance-payment.caller:${ray.internal.caller}}") String caller,
            @Value("${ray.internal.finance-payment.key-id:${ray.internal.key-id}}") String keyId,
            @Value("${ray.internal.finance-payment.private-key:${ray.internal.private-key}}") String privateKey) {
        return template -> sign(template, caller, keyId, privateKey);
    }

    private void sign(RequestTemplate template, String caller, String keyId, String privateKey) {
        URI uri = URI.create(template.url());
        boolean read = "GET".equals(template.method()) && RESOLUTION.matcher(uri.getRawPath()).matches();
        boolean command = "POST".equals(template.method()) && CAPTURE.equals(uri.getRawPath())
                && template.body() != null;
        String key = header(template, "Idempotency-Key");
        String xid = header(template, "TX_XID");
        if ((!read && !command) || uri.getRawQuery() != null || read && template.body() != null
                || read && (key != null || xid != null) || command && key == null
                || header(template, "Authorization") != null
                || xid != null && !xid.matches("[A-Za-z0-9:._-]{1,128}")) {
            throw new IllegalArgumentException("Finance payment client request not allowed");
        }
        String requestId = header(template, ServiceRequestProof.REQUEST_ID);
        String trace = header(template, "traceparent");
        if (requestId == null || trace == null) {
            throw new IllegalArgumentException("Finance payment request context invalid");
        }
        byte[] body = template.body() == null ? new byte[0] : template.body();
        var request = new ServiceRequestProof.Request("roamly-finance", caller, template.method(),
                uri.getRawPath(), null, requestId, trace, null, xid, key, body);
        template.removeHeader(ServiceRequestProof.CALLER);
        template.removeHeader(ServiceRequestProof.TOKEN);
        template.header(ServiceRequestProof.CALLER, caller);
        template.header(ServiceRequestProof.TOKEN,
                ServiceRequestProof.sign(privateKey, keyId, request, Clock.systemUTC()));
    }

    private String header(RequestTemplate template, String name) {
        var values = template.headers().entrySet().stream()
                .filter(entry -> entry.getKey().equalsIgnoreCase(name))
                .map(Map.Entry::getValue).findFirst().orElse(List.of());
        if (values.size() > 1) throw new IllegalArgumentException("Ambiguous internal context");
        return values.isEmpty() ? null : values.iterator().next();
    }
}
