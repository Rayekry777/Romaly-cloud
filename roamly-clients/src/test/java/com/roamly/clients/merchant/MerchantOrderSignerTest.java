package com.roamly.clients.merchant;

import static org.junit.jupiter.api.Assertions.*;
import com.roamly.infrastructure.security.ServiceRequestProof;
import feign.RequestTemplate;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class MerchantOrderSignerTest {
    @Test void signsExactOrderReaderPathAndBearerWithoutExpandingOtherPaths() throws Exception {
        var pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        String privateKey = Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded());
        var signer = new MerchantClientConfiguration().merchantSigner("roamly-trade","order-v1",privateKey);
        var template = new RequestTemplate(); template.method("GET"); template.uri("/internal/v1/merchants/order-reader");
        String trace = "00-12345678901234567890123456789012-1234567890123456-01";
        template.header("Authorization","Bearer test-order-reader");
        template.header(ServiceRequestProof.REQUEST_ID,"order-reader-test"); template.header("traceparent",trace);
        signer.apply(template);
        String proof = template.headers().get(ServiceRequestProof.TOKEN).iterator().next();
        var signed = new ServiceRequestProof.Request("roamly-merchant","roamly-trade","GET","/internal/v1/merchants/order-reader",
                null,"order-reader-test",trace,"Bearer test-order-reader",null,null,null);
        assertNotNull(ServiceRequestProof.verify(proof,pair.getPublic(),signed,Clock.systemUTC()));
        var other = new RequestTemplate(); other.method("GET"); other.uri("/internal/v1/merchants/other");
        assertThrows(IllegalArgumentException.class, () -> signer.apply(other));
    }
}
