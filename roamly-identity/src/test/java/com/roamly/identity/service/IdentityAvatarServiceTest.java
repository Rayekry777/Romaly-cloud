package com.roamly.identity.service;

import com.roamly.identity.repository.IdentityAvatarChangeStore;
import com.roamly.identity.security.IdentityAvatarMediaAuthority;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.roamly.identity.dto.AvatarUpdateDTO;
import com.roamly.identity.enums.UserGender;
import com.roamly.identity.exception.BusinessException;
import com.roamly.identity.security.CurrentUserProvider;
import com.roamly.identity.vo.CurrentUserProfileVO;
import com.roamly.api.platform.UserAvatarBindingSnapshot;
import java.util.*;
import org.junit.jupiter.api.Test;

class IdentityAvatarServiceTest {
    final CurrentUserProvider current=mock(CurrentUserProvider.class);
    final UserProfileService profiles=mock(UserProfileService.class);
    final IdentityAvatarChangeStore changes=mock(IdentityAvatarChangeStore.class);
    final IdentityAvatarMediaAuthority media=mock(IdentityAvatarMediaAuthority.class);
    final IdentityAvatarService service=new IdentityAvatarService(current,profiles,changes,media);
    IdentityAvatarChangeStore.Change state(String stage) {
        return new IdentityAvatarChangeStore.Change("11111111-1111-1111-1111-111111111111",7L,11L,10L,"/old",
                "LOCAL_COMMITTED".equals(stage)?"/media/user/avatar/7/new.png":null,stage,"lease",true);
    }
    void intent() { when(current.requireUserId()).thenReturn(7L);when(changes.begin(7L,"11")).thenReturn(state("INTENT")); }
    @Test void successfulResponseIsCapturedBeforeReleasingActiveOperation() {
        intent();when(media.prepare(state("INTENT"))).thenReturn(new UserAvatarBindingSnapshot(state("INTENT").operationId(),"7","PREPARED","11","/media/user/avatar/7/new.png","10"));
        when(changes.commitLocal(state("INTENT"),"/media/user/avatar/7/new.png")).thenReturn(state("LOCAL_COMMITTED"));
        var response=new CurrentUserProfileVO("7","昵称","/media/user/avatar/7/new.png","13500000000",UserGender.FEMALE,null,true,null);
        when(profiles.currentProfile()).thenReturn(response);assertSame(response,service.update(new AvatarUpdateDTO("11")));
        var order=inOrder(current,changes,media,profiles);order.verify(current).requireUserId();order.verify(changes).begin(7L,"11");
        order.verify(media).prepare(state("INTENT"));order.verify(changes).commitLocal(state("INTENT"),response.icon());
        order.verify(media).commit(state("LOCAL_COMMITTED"));order.verify(profiles).currentProfile();order.verify(changes).finish(state("LOCAL_COMMITTED"),true);
        verify(changes,never()).abort(any());
    }
    @Test void nativeMediaFailureIsPreservedAndUncommittedIntentCancelled() {
        intent();var original=BusinessException.conflict("MEDIA_ALREADY_BOUND","媒体资产已绑定其他业务");
        doThrow(original).when(media).prepare(any());when(changes.abort(state("INTENT"))).thenReturn(Optional.of(state("ABORTING")));
        assertSame(original,assertThrows(BusinessException.class,()->service.update(new AvatarUpdateDTO("11"))));
        verify(media).rollback(state("ABORTING"));verify(changes).finish(state("ABORTING"),false);
        verify(changes,never()).commitLocal(any(),any());verifyNoInteractions(profiles);
    }
    @Test void unknownLocalCommitResultNeverCompensatesACommittedState() {
        intent();when(media.prepare(any())).thenReturn(new UserAvatarBindingSnapshot(state("INTENT").operationId(),"7","PREPARED","11","/media/user/avatar/7/new.png","10"));
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("commit unknown")).when(changes).commitLocal(any(),any());
        when(changes.abort(state("INTENT"))).thenReturn(Optional.empty());
        assertThrows(RuntimeException.class,()->service.update(new AvatarUpdateDTO("11")));
        verify(media,never()).rollback(any());verify(changes).retrySoon(state("INTENT"));
    }
    @Test void commitOutageRetainsForwardRecoveryAndDoesNotRollBackUser() {
        intent();when(media.prepare(any())).thenReturn(new UserAvatarBindingSnapshot(state("INTENT").operationId(),"7","PREPARED","11","/media/user/avatar/7/new.png","10"));
        when(changes.commitLocal(any(),any())).thenReturn(state("LOCAL_COMMITTED"));
        doThrow(new BusinessException(503,"PLATFORM_AVATAR_UNAVAILABLE","暂不可用")).when(media).commit(any());
        when(changes.abort(state("LOCAL_COMMITTED"))).thenReturn(Optional.empty());
        assertEquals(503,assertThrows(BusinessException.class,()->service.update(new AvatarUpdateDTO("11"))).status());
        verify(media,never()).rollback(any());verify(changes).retrySoon(state("LOCAL_COMMITTED"));verify(changes,never()).finish(any(),anyBoolean());
    }
    @Test void authorizationPrecedesIntentAndRecoveryUsesOnlyCommittedDirection() {
        doThrow(new BusinessException(401,"UNAUTHORIZED","无登录")).when(current).requireUserId();
        assertEquals(401,assertThrows(BusinessException.class,()->service.update(new AvatarUpdateDTO("11"))).status());verifyNoInteractions(changes,media);
        when(changes.recoveryCandidates()).thenReturn(List.of("a","b","skip"));
        when(changes.claim("a")).thenReturn(Optional.of(state("LOCAL_COMMITTED")));when(changes.claim("b")).thenReturn(Optional.of(state("ABORTING")));when(changes.claim("skip")).thenReturn(Optional.empty());
        var result=new IdentityAvatarRecoveryService(changes,media).recoverBatch();assertEquals(2,result.completed());assertEquals(0,result.retained());
        verify(media).commit(state("LOCAL_COMMITTED"));verify(media).rollback(state("ABORTING"));verify(media,never()).prepare(any());
    }
    @Test void recoveryFailureRetainsOperationForLeaseRetry() {
        when(changes.recoveryCandidates()).thenReturn(List.of("a"));when(changes.claim("a")).thenReturn(Optional.of(state("LOCAL_COMMITTED")));
        doThrow(new BusinessException(503,"PLATFORM_AVATAR_UNAVAILABLE","暂不可用")).when(media).commit(any());
        var result=new IdentityAvatarRecoveryService(changes,media).recoverBatch();assertEquals(1,result.retained());assertEquals(0,result.completed());verify(changes,never()).finish(any(),anyBoolean());
    }
}
