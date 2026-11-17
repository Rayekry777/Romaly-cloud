package com.roamly.clients.merchant;

import static org.junit.jupiter.api.Assertions.*;
import com.roamly.infrastructure.security.ServiceRequestProof;
import feign.RequestTemplate;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class MerchantRedemptionSignerTest {
    @Test void redemptionReadProofCannotBeReusedAsOrderReadProof() throws Exception {
        var pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        String privateKey = Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded());
        var signer = new MerchantClientConfiguration().merchantSigner("roamly-trade","reader-v1",privateKey);
        var template = new RequestTemplate(); template.method("GET"); template.uri("/internal/v1/merchants/redemption-reader");
        String trace = "00-12345678901234567890123456789012-1234567890123456-01";
        template.header("Authorization","Bearer test-reader");
        template.header(ServiceRequestProof.REQUEST_ID,"redemption-reader-test"); template.header("traceparent",trace);
        signer.apply(template);
        String proof = template.headers().get(ServiceRequestProof.TOKEN).iterator().next();
        for (String path : new String[]{"redemption-reader","order-reader"}) {
            var request = new ServiceRequestProof.Request("roamly-merchant","roamly-trade","GET","/internal/v1/merchants/" + path,
                    null,"redemption-reader-test",trace,"Bearer test-reader",null,null,null);
            var nonce = ServiceRequestProof.verify(proof,pair.getPublic(),request,Clock.systemUTC());
            if (path.equals("redemption-reader")) assertNotNull(nonce); else assertNull(nonce);
        }
    }
}
