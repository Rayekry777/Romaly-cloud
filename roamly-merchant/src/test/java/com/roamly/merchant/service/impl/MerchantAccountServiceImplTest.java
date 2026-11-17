package com.roamly.merchant.service.impl;

import com.roamly.merchant.client.ApplicationMediaGateway;
import com.roamly.merchant.repository.MerchantAvatarChangeStore;
import com.roamly.merchant.transaction.MerchantAccountCommandLock;
import com.roamly.merchant.transaction.MerchantAvatarTransaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.roamly.merchant.config.SmsProperties;
import com.roamly.merchant.dto.MerchantAvatarUpdateDTO;
import com.roamly.merchant.dto.MerchantNicknameUpdateDTO;
import com.roamly.merchant.dto.MerchantPasswordChangeDTO;
import com.roamly.merchant.dto.MerchantPhoneSmsCodeDTO;
import com.roamly.merchant.entity.MerchantAccount;
import com.roamly.merchant.enums.MerchantAccountStatus;
import com.roamly.merchant.enums.MerchantRole;
import com.roamly.merchant.exception.BusinessException;
import com.roamly.merchant.mapper.MerchantAccountMapper;
import com.roamly.merchant.mapper.ShopMapper;
import com.roamly.merchant.service.MerchantAuthService;
import com.roamly.merchant.vo.MerchantAccountProfileVO;
import com.roamly.api.platform.BusinessMediaSummary;
import com.roamly.api.platform.MerchantAvatarBindingCommand;
import com.roamly.api.platform.MerchantAvatarBindingSnapshot;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class MerchantAccountServiceImplTest {
    private MerchantAccountMapper accountMapper;
    private MerchantAuthService authService;
    private StringRedisTemplate redis;
    private ValueOperations<String, String> values;
    private MerchantAccountServiceImpl service;
    private MerchantAccount account;
    private ApplicationMediaGateway media;
    private MerchantAvatarTransaction avatarTransaction;
    private MerchantAvatarChangeStore avatarChanges;
    private MerchantAccountCommandLock accountLock;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        accountMapper = mock(MerchantAccountMapper.class);
        ShopMapper shopMapper = mock(ShopMapper.class);
        authService = mock(MerchantAuthService.class);
        redis = mock(StringRedisTemplate.class);
        values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        SmsProperties sms = new SmsProperties();
        sms.setMode(SmsProperties.Mode.MOCK);
        sms.setMockCode("123456");
        media = mock(ApplicationMediaGateway.class);
        avatarTransaction = mock(MerchantAvatarTransaction.class);
        avatarChanges = mock(MerchantAvatarChangeStore.class);
        accountLock = mock(MerchantAccountCommandLock.class);
        when(accountLock.execute(anyLong(), any())).thenAnswer(invocation ->
                ((Supplier<?>) invocation.getArgument(1)).get());
        service = new MerchantAccountServiceImpl(accountMapper, shopMapper, authService, redis, sms,
                media, avatarTransaction, avatarChanges, accountLock);
        account = new MerchantAccount()
                .setId(8L)
                .setPhone("13900000001")
                .setPasswordHash(MerchantAuthServiceImpl.hashPassword("Roamly123"))
                .setNickname("测试商户")
                .setRole(MerchantRole.VISITOR.name())
                .setStatus(MerchantAccountStatus.NOT_APPLIED.name())
                .setVersion(0);
        when(authService.requireCurrentAccount()).thenReturn(account);
        when(accountMapper.selectByIdForUpdate(8L)).thenReturn(account);
        when(accountMapper.selectById(8L)).thenReturn(account);
    }

    @Test
    void currentProfileExposesFullPhoneAndReadOnlyLabels() {
        MerchantAccountProfileVO profile = service.currentProfile();

        assertEquals("13900000001", profile.phone());
        assertEquals("游客", profile.roleLabel());
        assertEquals("未入驻", profile.statusLabel());
    }

    @Test
    void nicknameCannotBeUpdatedToCurrentValue() {
        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> service.updateNickname(new MerchantNicknameUpdateDTO("测试商户")));

        assertEquals("NICKNAME_UNCHANGED", exception.code());
        verify(accountMapper, never()).updateById(any(MerchantAccount.class));
    }

    @Test
    void nicknameIsTrimmedBeforePersisting() {
        MerchantAccountProfileVO profile = service.updateNickname(new MerchantNicknameUpdateDTO("  新昵称  "));

        assertEquals("新昵称", profile.nickname());
        assertEquals(1, account.getVersion());
        verify(accountMapper).updateById(account);
    }

    @Test
    void phoneCodeRejectsCurrentPhoneBeforeWritingRedis() {
        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> service.sendPhoneChangeCode(new MerchantPhoneSmsCodeDTO("13900000001")));

        assertEquals("PHONE_UNCHANGED", exception.code());
        verify(values, never()).set(any(), any(), any(Long.class), any());
    }

    @Test
    void passwordChangeRejectsWrongCurrentPasswordWithoutInvalidatingSessions() {
        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> service.changePassword(new MerchantPasswordChangeDTO(
                        "WrongPass9", "Roamly456", "Roamly456", "123456")));

        assertEquals("CURRENT_PASSWORD_INVALID", exception.code());
        verify(authService, never()).invalidateAllSessions(List.of(8L));
    }

    @Test
    void passwordChangeCodeUsesDedicatedSceneAndCurrentPhone() {
        when(values.setIfAbsent(
                "roamly:merchant:security-limit:PASSWORD_CHANGE:13900000001",
                "1", 60L, java.util.concurrent.TimeUnit.SECONDS)).thenReturn(true);

        service.sendPasswordChangeCode();

        verify(values).set(
                "roamly:merchant:security-code:PASSWORD_CHANGE:13900000001",
                "123456", 2L, java.util.concurrent.TimeUnit.MINUTES);
    }

    @Test
    void avatarUpdatePreparesCommitsAndReleasesInOrder() {
        MerchantAvatarBindingSnapshot prepared = new MerchantAvatarBindingSnapshot(
                mediaSummary("10"), null);
        when(media.prepareAvatar(anyString(), any())).thenReturn(prepared);
        when(media.traceId()).thenReturn("request-1");
        MerchantAccount committed = new MerchantAccount()
                .setId(8L)
                .setPhone(account.getPhone())
                .setNickname(account.getNickname())
                .setRole(account.getRole())
                .setStatus(account.getStatus())
                .setAvatarMediaId(10L)
                .setVersion(1);
        when(avatarTransaction.commit(eq(8L), isNull(), eq(10L), anyString(), eq("request-1")))
                .thenReturn(committed);

        MerchantAccountProfileVO profile = service.updateAvatar(new MerchantAvatarUpdateDTO("10"));

        assertEquals("/v1/merchant/business-media/images/10/content", profile.avatarContentPath());
        var ordered = inOrder(media, avatarTransaction);
        ordered.verify(media).prepareAvatar(anyString(),
                eq(new MerchantAvatarBindingCommand("8", "10", null)));
        ordered.verify(avatarTransaction).commit(eq(8L), isNull(), eq(10L), anyString(), eq("request-1"));
        ordered.verify(media).releaseAvatar(anyString(),
                eq(new MerchantAvatarBindingCommand("8", "10", null)));
        verify(avatarChanges).confirmRelease(anyString());
    }

    @Test
    void avatarRetryUsesCommittedOutboxAndOnlyRetriesRelease() {
        account.setAvatarMediaId(10L).setVersion(1);
        when(avatarChanges.find(anyString(), eq(8L), eq(10L))).thenReturn(Optional.of(
                new MerchantAvatarChangeStore.AvatarChange(10L, 9L)));
        when(avatarChanges.isReleaseConfirmed(anyString())).thenReturn(false);

        MerchantAccountProfileVO profile = service.updateAvatar(new MerchantAvatarUpdateDTO("10"));

        assertEquals("/v1/merchant/business-media/images/10/content", profile.avatarContentPath());
        verify(media).releaseAvatar(anyString(),
                eq(new MerchantAvatarBindingCommand("8", "10", "9")));
        verify(avatarChanges).confirmRelease(anyString());
        verify(media, never()).prepareAvatar(anyString(), any());
        verifyNoInteractions(avatarTransaction);
    }

    @Test
    void completedAvatarRequestKeepsMonolithExpiredConflictOnReplay() {
        account.setAvatarMediaId(10L).setVersion(1);
        when(avatarChanges.find(anyString(), eq(8L), eq(10L))).thenReturn(Optional.of(
                new MerchantAvatarChangeStore.AvatarChange(10L, 9L)));
        when(avatarChanges.isReleaseConfirmed(anyString())).thenReturn(true);

        BusinessException error = assertThrows(BusinessException.class,
                () -> service.updateAvatar(new MerchantAvatarUpdateDTO("10")));

        assertEquals("BUSINESS_MEDIA_EXPIRED", error.code());
        verifyNoInteractions(media, avatarTransaction);
    }

    @Test
    void malformedPlatformPrepareResponseFailsClosedBeforeLocalCommit() {
        when(media.prepareAvatar(anyString(), any())).thenReturn(null);

        BusinessException error = assertThrows(BusinessException.class,
                () -> service.updateAvatar(new MerchantAvatarUpdateDTO("10")));

        assertEquals(503, error.status());
        assertEquals("PLATFORM_MEDIA_SERVICE_UNAVAILABLE", error.code());
        verifyNoInteractions(avatarTransaction);
    }

    private BusinessMediaSummary mediaSummary(String id) {
        return new BusinessMediaSummary(id, "MERCHANT_AVATAR", "商户头像", "avatar.png", "image/png",
                128, 64, 64, "/content", LocalDateTime.now().plusMinutes(30));
    }
}
