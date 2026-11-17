package com.roamly.clients.trade;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.roamly.infrastructure.security.ServiceRequestProof;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class TradeRefundReadClientConfigurationTest {
    private static final String TRACE =
            "00-12345678901234567890123456789012-1234567890123456-01";

    @Test
    void signsOnlyExactConsumerOrderResolverWithoutWriteContext() throws Exception {
        var keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        RequestInterceptor signer = new TradeRefundReadClientConfiguration().tradeRefundReadSigner(
                "roamly-finance", "finance-trade-refund-read-v1",
                Base64.getEncoder().encodeToString(keys.getPrivate().getEncoded()));
        String path = "/internal/v1/refund-read/consumers/7/vouchers/81/order";
        RequestTemplate request = template(path);

        signer.apply(request);

        assertEquals("roamly-finance", request.headers().get(ServiceRequestProof.CALLER)
                .iterator().next());
        String token = request.headers().get(ServiceRequestProof.TOKEN).iterator().next();
        assertNotNull(ServiceRequestProof.verify(token, keys.getPublic(),
                new ServiceRequestProof.Request("roamly-trade", "roamly-finance", "GET", path,
                        null, "request-refund-read", TRACE, null, null, null, null),
                Clock.systemUTC()));
        RequestTemplate bearer = template(path);
        bearer.header("Authorization", "Bearer external");
        assertThrows(IllegalArgumentException.class, () -> signer.apply(bearer));
        RequestTemplate xid = template(path);
        xid.header("TX_XID", "xid-1");
        assertThrows(IllegalArgumentException.class, () -> signer.apply(xid));
    }

    private RequestTemplate template(String path) {
        RequestTemplate template = new RequestTemplate();
        template.method("GET");
        template.uri(path);
        template.header(ServiceRequestProof.REQUEST_ID, "request-refund-read");
        template.header("traceparent", TRACE);
        return template;
    }
}
