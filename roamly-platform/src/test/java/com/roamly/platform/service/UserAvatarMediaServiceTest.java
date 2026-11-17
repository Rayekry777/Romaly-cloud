package com.roamly.platform.service;

import com.roamly.platform.entity.ConsumerMediaAsset;
import com.roamly.platform.exception.BusinessException;
import com.roamly.platform.repository.ConsumerMediaRepository;
import com.roamly.platform.repository.UserAvatarMediaRepository;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.roamly.api.platform.UserAvatarBindingCommand;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;

/** 单体头像校验顺序与跨服务取消/确认状态机，独立于点评媒体规则。 */
class UserAvatarMediaServiceTest {
    final UserAvatarMediaRepository operations=mock(UserAvatarMediaRepository.class);
    final ConsumerMediaRepository media=mock(ConsumerMediaRepository.class);
    final Clock clock=Clock.fixed(Instant.parse("2026-11-05T03:00:00Z"),ZoneOffset.UTC);
    final LocalDateTime now=LocalDateTime.now(clock),expiry=now.plusHours(2);
    final String op="11111111-1111-1111-1111-111111111111";
    final UserAvatarMediaService service=new UserAvatarMediaService(operations,media,clock);
    UserAvatarBindingCommand command(String previous) { return new UserAvatarBindingCommand(op,"7","11",previous); }
    ConsumerMediaAsset asset(Long id,Long owner,String path,int status,Integer type,Long bound,LocalDateTime expires) {
        return new ConsumerMediaAsset(id,owner,path,"image/png",100,10,10,status,type,bound,expires);
    }
    ConsumerMediaAsset temporary() { return asset(11L,7L,"/media/user/avatar/7/new.png",0,null,null,expiry); }
    UserAvatarMediaRepository.State state(String status) {
        return new UserAvatarMediaRepository.State(op,7L,11L,10L,"/media/user/avatar/7/new.png",expiry,status);
    }
    void targets(ConsumerMediaAsset target,ConsumerMediaAsset previous) {
        var values=new HashMap<Long,ConsumerMediaAsset>();if(target!=null)values.put(11L,target);if(previous!=null)values.put(10L,previous);
        doReturn(Map.copyOf(values)).when(media).findAll(anyList(),eq(true));
        doReturn(Optional.empty()).when(operations).find(op,true);
    }
    BusinessException failure(ConsumerMediaAsset target,String previous) {
        targets(target,null);return assertThrows(BusinessException.class,()->service.prepare(command(previous)));
    }
    @Test void targetValidationPreservesMonolithPrecedence() {
        assertEquals("MEDIA_NOT_FOUND",failure(null,null).code());
        assertEquals("MEDIA_NOT_OWNED",failure(asset(11L,8L,"/blogs/a",1,1,99L,now.minusSeconds(1)),null).code());
        assertEquals("MEDIA_PURPOSE_MISMATCH",failure(asset(11L,7L,"/blogs/a",1,1,99L,now.minusSeconds(1)),null).code());
        assertEquals("MEDIA_ALREADY_BOUND",failure(asset(11L,7L,temporary().storagePath(),1,3,7L,null),null).code());
        assertEquals("MEDIA_EXPIRED",failure(asset(11L,7L,temporary().storagePath(),2,3,7L,expiry),null).code());
        assertEquals("MEDIA_EXPIRED",failure(asset(11L,7L,temporary().storagePath(),0,3,7L,now),null).code());
        assertEquals("MEDIA_ALREADY_BOUND",failure(asset(11L,7L,temporary().storagePath(),0,3,null,expiry),null).code());
        verify(operations,never()).insert(any(),any(),any(),any());verify(operations,never()).bind(any(),any(),any());
    }
    @Test void oldMissingOrCorruptBindingRejectsBeforeAnyNewBinding() {
        assertEquals("MEDIA_NOT_FOUND",failure(temporary(),"10").code());
        targets(temporary(),asset(10L,7L,"/old",1,1,7L,null));
        assertEquals("MEDIA_ALREADY_BOUND",assertThrows(BusinessException.class,()->service.prepare(command("10"))).code());
        verify(operations,never()).insert(any(),any(),any(),any());verify(operations,never()).bind(any(),any(),any());
    }
    @Test void prepareBindsTypeThreeThroughDedicatedRepositoryAndRetainsOld() {
        // 原单体按旧绑定类型/id判断，不额外以历史owner列拒绝当前业务绑定。
        targets(temporary(),asset(10L,8L,"/old",1,3,7L,null));
        var result=service.prepare(command("10"));assertEquals("PREPARED",result.state());assertEquals(temporary().storagePath(),result.storagePath());
        verify(media).findAll(eq(List.of(11L,10L)),eq(true));
        var order=inOrder(operations);order.verify(operations).insert(command("10"),temporary().storagePath(),expiry,"PREPARED");order.verify(operations).bind(7L,11L,now);
        verify(operations,never()).deletePrevious(any(),any());
    }
    @Test void historicalSelfReferenceToTemporaryTargetBindsWithoutOldValidation() {
        targets(temporary(),null);
        assertEquals("PREPARED",service.prepare(command("11")).state());
        verify(operations).bind(7L,11L,now);
        verify(operations).insert(command("11"),temporary().storagePath(),expiry,"PREPARED");
    }
    @Test void fixedOperationReplaysButANewOperationOnBoundTargetStillConflicts() {
        when(operations.find(op,true)).thenReturn(Optional.of(state("PREPARED")));
        assertEquals("PREPARED",service.prepare(command("10")).state());verifyNoInteractions(media);
        doReturn(Optional.empty()).when(operations).find(op,true);
        targets(asset(11L,7L,temporary().storagePath(),1,3,7L,null),null);
        assertEquals("MEDIA_ALREADY_BOUND",assertThrows(BusinessException.class,()->service.prepare(command(null))).code());
    }
    @Test void cancellationBeforePreparePersistsFenceAndLatePrepareCannotBind() {
        when(operations.find(op,true)).thenReturn(Optional.empty());
        var cancelled=service.rollback(command(null));assertEquals("ROLLED_BACK",cancelled.state());assertNull(cancelled.storagePath());
        verify(operations).insert(command(null),null,null,"ROLLED_BACK");
        doReturn(Optional.of(new UserAvatarMediaRepository.State(op,7L,11L,null,null,null,"ROLLED_BACK"))).when(operations).find(op,true);
        assertEquals("ROLLED_BACK",service.prepare(command(null)).state());verifyNoInteractions(media);verify(operations,never()).bind(any(),any(),any());
    }
    @Test void rollbackRestoresOriginalExpiryAndCommitOnlyMarksPreviousForCleanup() {
        when(operations.find(op,true)).thenReturn(Optional.of(state("PREPARED")));
        assertEquals("ROLLED_BACK",service.rollback(command("10")).state());verify(operations).restore(state("PREPARED"));verify(operations).finish(state("PREPARED"),"ROLLED_BACK");
        assertEquals("COMMITTED",service.commit(command("10")).state());verify(operations).deletePrevious(state("PREPARED"),now);verify(operations).finish(state("PREPARED"),"COMMITTED");
    }
    @Test void terminalHistoryIsIdempotentAndCrossReferencesCannotMutateIt() {
        when(operations.find(op,true)).thenReturn(Optional.of(state("COMMITTED")));
        assertEquals("COMMITTED",service.commit(command("10")).state());
        assertEquals("MEDIA_BINDING_CHANGED",assertThrows(BusinessException.class,()->service.rollback(command("10"))).code());
        assertEquals("MEDIA_BINDING_CHANGED",assertThrows(BusinessException.class,()->service.prepare(command(null))).code());
        verify(operations,never()).finish(any(),any());verify(operations,never()).restore(any());
    }
    @Test void snapshotUnknownAndOutOfLongRangeReject() {
        when(operations.find(op,false)).thenReturn(Optional.empty());
        assertEquals(404,assertThrows(BusinessException.class,()->service.snapshot(command(null))).status());
        assertEquals(400,assertThrows(BusinessException.class,()->service.prepare(new UserAvatarBindingCommand(op,"7","9223372036854775808",null))).status());
    }
}
