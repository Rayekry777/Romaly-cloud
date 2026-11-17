package com.roamly.merchant.service.impl;

import com.roamly.merchant.client.ApplicationMediaGateway;
import com.roamly.merchant.repository.MerchantAvatarChangeStore;
import com.roamly.merchant.transaction.MerchantAccountCommandLock;
import com.roamly.merchant.transaction.MerchantAvatarTransaction;

import cn.hutool.crypto.digest.BCrypt;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.roamly.merchant.config.SmsProperties;
import com.roamly.merchant.dto.MerchantAvatarUpdateDTO;
import com.roamly.merchant.dto.MerchantNicknameUpdateDTO;
import com.roamly.merchant.dto.MerchantPasswordChangeDTO;
import com.roamly.merchant.dto.MerchantPhoneChangeDTO;
import com.roamly.merchant.dto.MerchantPhoneSmsCodeDTO;
import com.roamly.merchant.entity.MerchantAccount;
import com.roamly.merchant.entity.Shop;
import com.roamly.merchant.enums.MerchantAccountStatus;
import com.roamly.merchant.enums.MerchantRole;
import com.roamly.merchant.exception.BusinessException;
import com.roamly.merchant.mapper.MerchantAccountMapper;
import com.roamly.merchant.mapper.ShopMapper;
import com.roamly.merchant.service.MerchantAccountService;
import com.roamly.merchant.service.MerchantAuthService;
import com.roamly.merchant.vo.MerchantAccountProfileVO;
import com.roamly.merchant.vo.MerchantShopSummaryVO;
import com.roamly.api.platform.MerchantAvatarBindingCommand;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 保持单体锁、版本、验证码和提交后注销语义的商户账号安全服务。 */
@Slf4j
@Service
public class MerchantAccountServiceImpl implements MerchantAccountService {
    private static final String CODE_PREFIX = "roamly:merchant:security-code:";
    private static final String LIMIT_PREFIX = "roamly:merchant:security-limit:";
    private static final long CODE_TTL_MINUTES = 2;
    private static final long SEND_INTERVAL_SECONDS = 60;

    private final MerchantAccountMapper accountMapper;
    private final ShopMapper shopMapper;
    private final MerchantAuthService authService;
    private final StringRedisTemplate redis;
    private final SmsProperties smsProperties;
    private final ApplicationMediaGateway media;
    private final MerchantAvatarTransaction avatarTransaction;
    private final MerchantAvatarChangeStore avatarChanges;
    private final MerchantAccountCommandLock accountLock;

    public MerchantAccountServiceImpl(
            MerchantAccountMapper accountMapper,
            ShopMapper shopMapper,
            MerchantAuthService authService,
            StringRedisTemplate redis,
            SmsProperties smsProperties,
            ApplicationMediaGateway media,
            MerchantAvatarTransaction avatarTransaction,
            MerchantAvatarChangeStore avatarChanges,
            MerchantAccountCommandLock accountLock) {
        this.accountMapper = accountMapper;
        this.shopMapper = shopMapper;
        this.authService = authService;
        this.redis = redis;
        this.smsProperties = smsProperties;
        this.media = media;
        this.avatarTransaction = avatarTransaction;
        this.avatarChanges = avatarChanges;
        this.accountLock = accountLock;
    }

    /** 返回当前商户账号的权威资料。 */
    @Override
    public MerchantAccountProfileVO currentProfile() {
        return toProfile(authService.requireCurrentAccount());
    }

    /** 在账号行锁内规范化并更新昵称。 */
    @Override
    @Transactional
    public MerchantAccountProfileVO updateNickname(MerchantNicknameUpdateDTO request) {
        Long accountId = authService.requireCurrentAccount().getId();
        MerchantAccount account = requireLocked(accountId);
        String nickname = request.nickname().trim();
        if (nickname.length() < 2 || nickname.length() > 64) {
            throw BusinessException.badRequest("NICKNAME_INVALID", "昵称长度必须为2至64个字符");
        }
        if (nickname.equals(account.getNickname())) {
            throw BusinessException.badRequest("NICKNAME_UNCHANGED", "新昵称不能与当前昵称相同");
        }
        account.setNickname(nickname).setVersion(nextVersion(account));
        accountMapper.updateById(account);
        log.info("[商户账号] 昵称修改成功，merchantAccountId={}", accountId);
        return toProfile(account);
    }

    /** 串行执行两段式媒体绑定，并用本地Outbox恢复提交后的旧头像释放。 */
    @Override
    public MerchantAccountProfileVO updateAvatar(MerchantAvatarUpdateDTO request) {
        Long accountId = authService.requireCurrentAccount().getId();
        Long mediaId = parseId(request.mediaId(), "mediaId");
        return accountLock.execute(accountId, () -> updateAvatarLocked(accountId, mediaId));
    }

    private MerchantAccountProfileVO updateAvatarLocked(Long accountId, Long mediaId) {
        String eventId = avatarEventId(accountId, mediaId);
        MerchantAccount current = accountMapper.selectById(accountId);
        if (current == null) {
            throw BusinessException.notFound("MERCHANT_ACCOUNT_NOT_FOUND", "商户账号不存在");
        }
        var recovery = avatarChanges.find(eventId, accountId, mediaId);
        if (recovery.isPresent() && mediaId.equals(current.getAvatarMediaId())) {
            if (avatarChanges.isReleaseConfirmed(eventId)) {
                throw BusinessException.conflict("BUSINESS_MEDIA_EXPIRED", "临时商户头像已过期或不可用");
            }
            var change = recovery.get();
            releaseAvatar(accountId, change.mediaId(), change.previousMediaId(), eventId);
            return toProfile(current);
        }
        Long previousMediaId = current.getAvatarMediaId();
        var command = avatarCommand(accountId, mediaId, previousMediaId);
        String prepareKey = "avatar-prepare-" + eventId.substring(0, 48);
        var prepared = media.prepareAvatar(prepareKey, command);
        if (prepared == null || prepared.avatar() == null
                || !mediaId.toString().equals(prepared.avatar().id())
                || !Objects.equals(stringId(previousMediaId), prepared.previousMediaId())) {
            throw new BusinessException(503, "PLATFORM_MEDIA_SERVICE_UNAVAILABLE", "经营媒体服务暂不可用");
        }
        MerchantAccount committed = avatarTransaction.commit(
                accountId, previousMediaId, mediaId, eventId, media.traceId());
        releaseAvatar(accountId, mediaId, previousMediaId, eventId);
        log.info("[商户账号] 头像修改成功，merchantAccountId={}，mediaId={}", accountId, mediaId);
        return toProfile(committed);
    }

    private void releaseAvatar(Long accountId, Long mediaId, Long previousMediaId, String eventId) {
        media.releaseAvatar("avatar-release-" + eventId.substring(0, 48),
                avatarCommand(accountId, mediaId, previousMediaId));
        avatarChanges.confirmRelease(eventId);
    }

    private MerchantAvatarBindingCommand avatarCommand(Long accountId, Long mediaId, Long previousMediaId) {
        return new MerchantAvatarBindingCommand(
                accountId.toString(), mediaId.toString(), stringId(previousMediaId));
    }

    private String stringId(Long value) {
        return value == null ? null : value.toString();
    }

    private String avatarEventId(Long accountId, Long mediaId) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(
                    ("MerchantAvatarChanged\n" + accountId + "\n" + mediaId)
                            .getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private Long parseId(String value, String field) {
        try {
            long parsed = Long.parseLong(value);
            if (parsed <= 0) throw new NumberFormatException();
            return parsed;
        } catch (NumberFormatException exception) {
            throw BusinessException.badRequest("INVALID_ID", field + "必须是正整数字符串");
        }
    }

    /** 校验新手机号并发送换绑验证码。 */
    @Override
    public void sendPhoneChangeCode(MerchantPhoneSmsCodeDTO request) {
        MerchantAccount account = authService.requireCurrentAccount();
        if (account.getPhone().equals(request.newPhone())) {
            throw BusinessException.badRequest("PHONE_UNCHANGED", "新手机号不能与当前手机号相同");
        }
        if (findByPhone(request.newPhone()) != null) {
            throw BusinessException.conflict("PHONE_ALREADY_REGISTERED", "该手机号已被其他商户账号使用");
        }
        storeCode("PHONE_CHANGE", request.newPhone());
    }

    /** 校验当前密码与验证码后原子换绑手机号。 */
    @Override
    @Transactional
    public void changePhone(MerchantPhoneChangeDTO request) {
        Long accountId = authService.requireCurrentAccount().getId();
        MerchantAccount account = requireLocked(accountId);
        verifyPassword(request.currentPassword(), account);
        if (account.getPhone().equals(request.newPhone())) {
            throw BusinessException.badRequest("PHONE_UNCHANGED", "新手机号不能与当前手机号相同");
        }
        verifyCode("PHONE_CHANGE", request.newPhone(), request.code());
        try {
            int affected = accountMapper.update(
                    null,
                    Wrappers.<MerchantAccount>lambdaUpdate()
                            .eq(MerchantAccount::getId, accountId)
                            .eq(MerchantAccount::getPhone, account.getPhone())
                            .set(MerchantAccount::getPhone, request.newPhone())
                            .set(MerchantAccount::getVersion, nextVersion(account)));
            if (affected != 1) {
                throw BusinessException.conflict("MERCHANT_ACCOUNT_CONFLICT", "账号信息已发生变化");
            }
        } catch (DuplicateKeyException exception) {
            throw BusinessException.conflict("PHONE_ALREADY_REGISTERED", "该手机号已被其他商户账号使用");
        }
        deleteKey(codeKey("PHONE_CHANGE", request.newPhone()));
        logoutAllAfterCommit(accountId);
        log.info("[商户账号] 手机号换绑成功，merchantAccountId={}", accountId);
    }

    /** 向当前手机号发送密码修改验证码。 */
    @Override
    public void sendPasswordChangeCode() {
        MerchantAccount account = authService.requireCurrentAccount();
        storeCode("PASSWORD_CHANGE", account.getPhone());
    }

    /** 校验旧密码与验证码后更新密码并注销已有会话。 */
    @Override
    @Transactional
    public void changePassword(MerchantPasswordChangeDTO request) {
        if (!request.newPassword().equals(request.confirmPassword())) {
            throw BusinessException.badRequest("PASSWORD_CONFIRMATION_MISMATCH", "两次输入的新密码不一致");
        }
        Long accountId = authService.requireCurrentAccount().getId();
        MerchantAccount account = requireLocked(accountId);
        verifyPassword(request.currentPassword(), account);
        if (BCrypt.checkpw(request.newPassword(), account.getPasswordHash())) {
            throw BusinessException.badRequest("PASSWORD_UNCHANGED", "新密码不能与当前密码相同");
        }
        verifyCode("PASSWORD_CHANGE", account.getPhone(), request.code());
        int affected = accountMapper.update(
                null,
                Wrappers.<MerchantAccount>lambdaUpdate()
                        .eq(MerchantAccount::getId, accountId)
                        .eq(MerchantAccount::getPasswordHash, account.getPasswordHash())
                        .set(MerchantAccount::getPasswordHash, MerchantAuthServiceImpl.hashPassword(request.newPassword()))
                        .set(MerchantAccount::getVersion, nextVersion(account)));
        if (affected != 1) {
            throw BusinessException.conflict("MERCHANT_ACCOUNT_CONFLICT", "账号信息已发生变化");
        }
        deleteKey(codeKey("PASSWORD_CHANGE", account.getPhone()));
        logoutAllAfterCommit(accountId);
        log.info("[商户账号] 密码修改成功，merchantAccountId={}", accountId);
    }

    private MerchantAccountProfileVO toProfile(MerchantAccount account) {
        MerchantRole role = MerchantRole.valueOf(account.getRole());
        MerchantAccountStatus status = MerchantAccountStatus.valueOf(account.getStatus());
        MerchantShopSummaryVO shop = account.getShopId() == null ? null : shopSummary(account.getShopId());
        String avatarContentPath = account.getAvatarMediaId() == null
                ? null
                : "/v1/merchant/business-media/images/" + account.getAvatarMediaId() + "/content";
        return new MerchantAccountProfileVO(
                account.getId().toString(), account.getNickname(), account.getPhone(), avatarContentPath,
                role, role.label(), status, status.label(), shop);
    }

    private MerchantShopSummaryVO shopSummary(Long shopId) {
        Shop shop = shopMapper.selectById(shopId);
        if (shop == null) {
            throw BusinessException.conflict("MERCHANT_SHOP_NOT_FOUND", "商户账号绑定的门店不存在");
        }
        return new MerchantShopSummaryVO(shop.getId().toString(), shop.getName(), shop.getAddress());
    }

    private MerchantAccount requireLocked(Long accountId) {
        MerchantAccount account = accountMapper.selectByIdForUpdate(accountId);
        if (account == null) {
            throw BusinessException.notFound("MERCHANT_ACCOUNT_NOT_FOUND", "商户账号不存在");
        }
        return account;
    }

    private MerchantAccount findByPhone(String phone) {
        return accountMapper.selectOne(Wrappers.<MerchantAccount>lambdaQuery().eq(MerchantAccount::getPhone, phone));
    }

    private void storeCode(String scene, String phone) {
        if (smsProperties.getMode() == SmsProperties.Mode.DISABLED) {
            throw new BusinessException(503, "SMS_SERVICE_UNAVAILABLE", "短信服务暂不可用");
        }
        try {
            String limitKey = LIMIT_PREFIX + scene + ":" + phone;
            Boolean accepted = redis.opsForValue().setIfAbsent(limitKey, "1", SEND_INTERVAL_SECONDS, TimeUnit.SECONDS);
            if (!Boolean.TRUE.equals(accepted)) {
                throw new BusinessException(429, "SMS_SEND_TOO_FREQUENT", "请稍后再获取验证码");
            }
            redis.opsForValue().set(
                    codeKey(scene, phone), smsProperties.requireMockCode(), CODE_TTL_MINUTES, TimeUnit.MINUTES);
        } catch (DataAccessException exception) {
            throw new BusinessException(503, "MERCHANT_AUTH_SERVICE_UNAVAILABLE", "商户认证服务暂不可用", exception);
        }
        log.debug("[商户账号] 安全验证码已写入缓存，场景={}，手机号={}", scene, maskPhone(phone));
    }

    private void verifyCode(String scene, String phone, String code) {
        try {
            String cached = redis.opsForValue().get(codeKey(scene, phone));
            if (cached == null || !cached.equals(code)) {
                throw BusinessException.badRequest("INVALID_SMS_CODE", "验证码错误或已过期");
            }
        } catch (DataAccessException exception) {
            throw new BusinessException(503, "MERCHANT_AUTH_SERVICE_UNAVAILABLE", "商户认证服务暂不可用", exception);
        }
    }

    private void verifyPassword(String password, MerchantAccount account) {
        if (account.getPasswordHash() == null || !BCrypt.checkpw(password, account.getPasswordHash())) {
            throw BusinessException.badRequest("CURRENT_PASSWORD_INVALID", "当前密码错误");
        }
    }

    private void deleteKey(String key) {
        try {
            redis.delete(key);
        } catch (DataAccessException exception) {
            throw new BusinessException(503, "MERCHANT_AUTH_SERVICE_UNAVAILABLE", "商户认证服务暂不可用", exception);
        }
    }

    private String codeKey(String scene, String phone) {
        return CODE_PREFIX + scene + ":" + phone;
    }

    private int nextVersion(MerchantAccount account) {
        return (account.getVersion() == null ? 0 : account.getVersion()) + 1;
    }

    private void logoutAllAfterCommit(Long accountId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    authService.invalidateAllSessions(List.of(accountId));
                }
            });
        } else {
            authService.invalidateAllSessions(List.of(accountId));
        }
    }

    private String maskPhone(String phone) {
        return phone.substring(0, 3) + "****" + phone.substring(7);
    }
}
