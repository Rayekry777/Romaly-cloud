package com.roamly.infrastructure.security;

import static org.junit.jupiter.api.Assertions.*;
import java.time.*;
import org.junit.jupiter.api.Test;

class GatewayAddressProofTest {
    private final Clock clock=Clock.fixed(Instant.parse("2026-09-19T08:00:00Z"),ZoneOffset.UTC);
    private final GatewayAddressProof proof=new GatewayAddressProof("ab".repeat(32),clock);

    @Test void addressCannotBeMovedToAnotherRequestOrAltered() {
        String token=proof.sign("POST","/v1/auth/password-sessions","a=1","203.0.113.4","request-1","Bearer original");
        assertNotNull(proof.verify(token,"POST","/v1/auth/password-sessions","a=1","203.0.113.4","request-1","Bearer original"));
        assertNull(proof.verify(token,"POST","/v1/auth/password-sessions","a=1","203.0.113.5","request-1","Bearer original"));
        assertNull(proof.verify(token,"PUT","/v1/auth/password-sessions","a=1","203.0.113.4","request-1","Bearer original"));
        assertNull(proof.verify(token,"POST","/v1/auth/sessions","a=1","203.0.113.4","request-1","Bearer original"));
        assertNull(proof.verify(token,"POST","/v1/auth/password-sessions","a=2","203.0.113.4","request-1","Bearer original"));
        assertNull(proof.verify(token,"POST","/v1/auth/password-sessions","a=1","203.0.113.4","request-2","Bearer original"));
        assertNull(proof.verify(token,"POST","/v1/auth/password-sessions","a=1","203.0.113.4","request-1","Bearer forged"));
    }

    @Test void expirationFutureTimestampAndOtherKeysAreRejected() {
        for(long seconds:new long[]{-31,31}) {
            var other=new GatewayAddressProof("ab".repeat(32),Clock.offset(clock,Duration.ofSeconds(seconds)));
            assertNull(proof.verify(other.sign("GET","/v1/users",null,"::1","id",null),"GET","/v1/users",null,"::1","id",null));
        }
        var other=new GatewayAddressProof("cd".repeat(32),clock);
        assertNull(proof.verify(other.sign("GET","/v1/users",null,"::1","id",null),"GET","/v1/users",null,"::1","id",null));
        assertNull(proof.verify("1.invalid.invalid","GET","/v1/users",null,"::1","id",null));
        assertThrows(IllegalArgumentException.class,()->new GatewayAddressProof("replace-me",clock));
    }
}
