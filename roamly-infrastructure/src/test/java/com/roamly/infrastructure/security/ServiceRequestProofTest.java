package com.roamly.infrastructure.security;

import static org.junit.jupiter.api.Assertions.*;
import java.security.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class ServiceRequestProofTest {
    static final String TRACE="00-12345678901234567890123456789012-1234567890123456-01";
    @Test void allAuthorityFieldsAndBodyAreBoundToTheReceiver() throws Exception {
        var pair=KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var clock=Clock.fixed(Instant.parse("2026-09-19T08:00:00Z"),ZoneOffset.UTC);
        String[] fields={"roamly-identity","roamly-trade","GET","/internal/v1/consumers/session","a=1","request-id",TRACE,"Bearer abc","xid","idem"};
        var request=request(fields,new byte[]{1,2});
        String token=ServiceRequestProof.sign(Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded()),"key-v1",request,clock);
        assertNotNull(ServiceRequestProof.verify(token,pair.getPublic(),request,clock));
        for(int i=0;i<fields.length;i++) {
            String[] changed=fields.clone();changed[i]+="changed";
            assertNull(ServiceRequestProof.verify(token,pair.getPublic(),request(changed,new byte[]{1,2}),clock));
        }
        assertNull(ServiceRequestProof.verify(token,pair.getPublic(),request(fields,new byte[]{1,3}),clock));
        assertNull(ServiceRequestProof.verify(token,pair.getPublic(),request,Clock.offset(clock,Duration.ofSeconds(31))));
        assertNull(ServiceRequestProof.verify(token,pair.getPublic(),request,Clock.offset(clock,Duration.ofSeconds(-31))));
        assertNull(ServiceRequestProof.verify(token,KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPublic(),request,clock));
        assertEquals("ServiceRequest[redacted]",request.toString());
    }
    @Test void observedFeignMayCreateAChildSpanButCannotChangeTraceIdentityOrFlags() throws Exception {
        var pair=KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var clock=Clock.fixed(Instant.parse("2026-09-19T08:00:00Z"),ZoneOffset.UTC);
        String privateKey=Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded());
        String[] fields={"roamly-identity","roamly-platform","GET","/internal/v1/admins/session",null,
                "request-id",TRACE,"Bearer abc",null,null};
        String token=ServiceRequestProof.sign(privateKey,"key-v1",request(fields,null),clock);
        String[] child=fields.clone();
        child[6]="00-12345678901234567890123456789012-abcdefabcdefabcd-01";
        assertNotNull(ServiceRequestProof.verify(token,pair.getPublic(),request(child,null),clock));
        String[] anotherTrace=child.clone();
        anotherTrace[6]="00-abcdefabcdefabcdefabcdefabcdefab-abcdefabcdefabcd-01";
        assertNull(ServiceRequestProof.verify(token,pair.getPublic(),request(anotherTrace,null),clock));
        String[] changedFlags=child.clone();
        changedFlags[6]="00-12345678901234567890123456789012-abcdefabcdefabcd-00";
        assertNull(ServiceRequestProof.verify(token,pair.getPublic(),request(changedFlags,null),clock));
    }
    private ServiceRequestProof.Request request(String[] f,byte[] body) {
        return new ServiceRequestProof.Request(f[0],f[1],f[2],f[3],f[4],f[5],f[6],f[7],f[8],f[9],body);
    }
}
