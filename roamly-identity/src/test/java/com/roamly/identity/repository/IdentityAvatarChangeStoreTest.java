package com.roamly.identity.repository;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.roamly.identity.entity.User;
import com.roamly.identity.mapper.UserMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

class IdentityAvatarChangeStoreTest {
    final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    final UserMapper users=mock(UserMapper.class);
    final PlatformTransactionManager manager=mock(PlatformTransactionManager.class);
    final IdentityAvatarChangeStore store=new IdentityAvatarChangeStore(jdbc,users,manager);
    final String op="11111111-1111-1111-1111-111111111111";
    IdentityAvatarChangeStoreTest() { when(manager.getTransaction(any())).thenAnswer(i->new SimpleTransactionStatus()); }
    User user() { return new User().setId(7L).setAvatarMediaId(10L).setIcon("/old"); }
    IdentityAvatarChangeStore.Change state(String stage,boolean valid) {
        return new IdentityAvatarChangeStore.Change(op,7L,11L,10L,"/old",null,stage,"lease",valid);
    }
    void found(IdentityAvatarChangeStore.Change value) {
        doReturn(List.of(value)).when(jdbc).query(anyString(),any(RowMapper.class),eq(op));
    }
    @Test void user404PrecedesLongOverflowAndIntentInsertFollowsUserLock() {
        assertEquals("USER_NOT_FOUND",assertThrows(com.roamly.identity.exception.BusinessException.class,()->store.begin(7L,"9223372036854775808")).code());
        verifyNoInteractions(jdbc);
        when(users.selectByIdForUpdate(7L)).thenReturn(user());
        assertEquals("INVALID_ID",assertThrows(com.roamly.identity.exception.BusinessException.class,()->store.begin(7L,"9223372036854775808")).code());
        verifyNoInteractions(jdbc);
        when(jdbc.queryForObject(anyString(),eq(Integer.class),eq(7L))).thenReturn(0);
        var intent=store.begin(7L,"11");assertEquals("INTENT",intent.stage());assertNotNull(intent.leaseToken());
        verify(jdbc).update(contains("'INTENT'"),eq(intent.operationId()),eq(7L),eq(11L),eq(10L),eq("/old"),eq(intent.leaseToken()));
    }
    @Test void expiredOrReplacedLeaseCannotWriteUser() {
        when(users.selectByIdForUpdate(7L)).thenReturn(user());found(state("INTENT",false));
        assertEquals(503,assertThrows(com.roamly.identity.exception.BusinessException.class,()->store.commitLocal(state("INTENT",true),"/new")).status());
        verify(jdbc,never()).update(anyString(),any(Object[].class));verify(manager).rollback(any());
    }
    @Test void failedStageCasRollsBackTheNarrowUserUpdate() {
        when(users.selectByIdForUpdate(7L)).thenReturn(user());found(state("INTENT",true));
        when(jdbc.update(anyString(),any(Object[].class))).thenAnswer(i->((String)i.getArgument(0)).startsWith("UPDATE `user`")?1:0);
        assertThrows(com.roamly.identity.exception.BusinessException.class,()->store.commitLocal(state("INTENT",true),"/new"));
        verify(jdbc).update(contains("SET icon=?,avatar_media_id=?"),eq("/new"),eq(11L),eq(7L),eq(10L),eq("/old"));
        verify(manager).rollback(any());verify(manager,never()).commit(any());
    }
    @Test void committedStageCannotBeCancelledAndClaimFencesLateIntent() {
        found(state("LOCAL_COMMITTED",true));
        assertTrue(store.abort(state("INTENT",true)).isEmpty());verify(jdbc,never()).update(anyString(),any(Object[].class));
        when(jdbc.update(anyString(),any(Object[].class))).thenReturn(1);
        assertTrue(store.claim(op).isPresent());
        verify(jdbc).update(argThat(sql->sql.contains("stage=IF(stage='INTENT','ABORTING',stage)")&&sql.contains("lease_until<=CURRENT_TIMESTAMP(6)")),
                argThat(token->token instanceof String&&!"lease".equals(token)),eq(op));
    }
}
