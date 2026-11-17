package com.roamly.identity.security;

import com.roamly.identity.repository.IdentityAvatarChangeStore;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.roamly.api.platform.UserAvatarBindingSnapshot;
import com.roamly.clients.platform.UserAvatarMediaClient;
import feign.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;

class IdentityAvatarMediaAuthorityTest {
    final UserAvatarMediaClient client=mock(UserAvatarMediaClient.class);
    final IdentityAvatarMediaAuthority authority=new IdentityAvatarMediaAuthority(client);
    final IdentityAvatarChangeStore.Change change=new IdentityAvatarChangeStore.Change("11111111-1111-1111-1111-111111111111",7L,11L,10L,"/old",null,"INTENT","lease",true);
    UserAvatarBindingSnapshot receipt(String state,String owner,String media,String previous,String path) {
        return new UserAvatarBindingSnapshot(change.operationId(),owner,state,media,path,previous);
    }
    @Test void wrongReferencesMissingPathAndUnexpectedStateAllFailClosed() {
        for(var receipt:List.of(receipt("COMMITTED","7","11","10","/media/user/avatar/7/a"),
                receipt("PREPARED","8","11","10","/media/user/avatar/7/a"),receipt("PREPARED","7","12","10","/media/user/avatar/7/a"),
                receipt("PREPARED","7","11",null,"/media/user/avatar/7/a"),receipt("PREPARED","7","11","10",null),
                receipt("PREPARED","7","11","10","/blogs/a"))) {
            doReturn(receipt).when(client).prepare(any(),anyString(),anyString(),anyString());
            assertEquals(503,assertThrows(com.roamly.identity.exception.BusinessException.class,()->authority.prepare(change)).status());
        }
        doReturn(null).when(client).prepare(any(),anyString(),anyString(),anyString());
        assertEquals(503,assertThrows(com.roamly.identity.exception.BusinessException.class,()->authority.prepare(change)).status());
    }
    @Test void nativeBusinessCodeAndOldBindingMessageArePreservedOnlyOnMatchingStatus() {
        var request=Request.create(Request.HttpMethod.POST,"http://platform/internal",Map.of(),null,StandardCharsets.UTF_8,null);
        var response=Response.builder().request(request).status(409).headers(Map.of())
                .body("{\"code\":\"MEDIA_ALREADY_BOUND\",\"message\":\"媒体资产不属于当前业务\"}",StandardCharsets.UTF_8).build();
        doThrow(FeignException.errorStatus("prepare",response)).when(client).prepare(any(),anyString(),anyString(),anyString());
        var error=assertThrows(com.roamly.identity.exception.BusinessException.class,()->authority.prepare(change));assertEquals(409,error.status());assertEquals("MEDIA_ALREADY_BOUND",error.code());assertEquals("媒体资产不属于当前业务",error.getMessage());
        doThrow(FeignException.errorStatus("prepare",response.toBuilder().status(500).build())).when(client).prepare(any(),anyString(),anyString(),anyString());
        assertEquals(503,assertThrows(com.roamly.identity.exception.BusinessException.class,()->authority.prepare(change)).status());
    }
    @Test void cancelTombstoneMayHaveNoPathAndFixedPhaseKeysAreReused() {
        when(client.rollback(any(),anyString(),anyString(),anyString())).thenReturn(receipt("ROLLED_BACK","7","11","10",null));
        authority.rollback(change);authority.rollback(change);
        verify(client,times(2)).rollback(eq(change.command()),eq(change.operationId()+".rollback"),anyString(),anyString());
        when(client.commit(any(),anyString(),anyString(),anyString())).thenReturn(receipt("ROLLED_BACK","7","11","10",null));
        assertEquals(503,assertThrows(com.roamly.identity.exception.BusinessException.class,()->authority.commit(change)).status());
    }
    @Test void backgroundRecoverySignsTheCurrentXxlTraceInsteadOfAnUnrelatedRandomTrace() {
        var context=io.opentelemetry.api.trace.SpanContext.create("12345678901234567890123456789012","abcdef0123456789",
                io.opentelemetry.api.trace.TraceFlags.getSampled(),io.opentelemetry.api.trace.TraceState.getDefault());
        when(client.rollback(any(),anyString(),anyString(),anyString())).thenReturn(receipt("ROLLED_BACK","7","11","10",null));
        try(var ignored=io.opentelemetry.api.trace.Span.wrap(context).makeCurrent()) { authority.rollback(change); }
        verify(client).rollback(eq(change.command()),eq(change.operationId()+".rollback"),anyString(),eq("00-12345678901234567890123456789012-abcdef0123456789-01"));
    }
}
