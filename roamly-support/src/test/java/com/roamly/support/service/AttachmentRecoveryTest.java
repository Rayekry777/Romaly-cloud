package com.roamly.support.service;

import static org.mockito.Mockito.*;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import com.roamly.clients.platform.SupportMediaClient;

class AttachmentRecoveryTest {
    @Test void deletesOnlyAfterClaimAndConfirmsReceipt() {
        var jdbc=mock(JdbcTemplate.class);
        var client=mock(SupportMediaClient.class);
        String key="customer-service/71/19.png";
        when(jdbc.queryForList(anyString())).thenReturn(List.of(
                Map.of("id",19L,"ticket_id",71L,"object_key",key,"cleanup_attempts",0)));
        when(jdbc.update(contains("cleanup_attempts=cleanup_attempts+1"),eq(1),eq(19L),eq(key),eq(0)))
                .thenReturn(1);
        when(client.delete(eq("support-delete-19"),any(),anyString(),anyString()))
                .thenReturn(new com.roamly.api.platform.SupportMediaDeleteReceipt(key,true));
        new AttachmentRecovery(jdbc,client).run();
        verify(client).delete(eq("support-delete-19"),
                eq(new com.roamly.api.platform.SupportMediaObjectCommand(key)),anyString(),anyString());
        verify(jdbc).update(contains("cleanup_after=NULL"),eq(19L),eq(key),eq(1));
    }

    @Test void skipsForeignKeysAndLostCleanupClaims() {
        var jdbc=mock(JdbcTemplate.class);
        var storage=mock(SupportMediaClient.class);
        when(jdbc.queryForList(anyString())).thenReturn(List.of(
                Map.of("id",12L,"ticket_id",4L,"object_key","customer-service/5/12.png","cleanup_attempts",0),
                Map.of("id",13L,"ticket_id",4L,"object_key","customer-service/4/13.png","cleanup_attempts",0)));
        new AttachmentRecovery(jdbc,storage).run();
        verifyNoInteractions(storage);
    }
}
