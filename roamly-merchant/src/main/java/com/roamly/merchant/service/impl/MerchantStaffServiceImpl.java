package com.roamly.merchant.service.impl;

import cn.hutool.crypto.digest.DigestUtil;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.roamly.merchant.dto.MerchantStaffAcceptanceDTO;
import com.roamly.merchant.dto.MerchantStaffInvitationCreateDTO;
import com.roamly.merchant.entity.MerchantAccount;
import com.roamly.merchant.entity.MerchantStaffInvitation;
import com.roamly.merchant.enums.MerchantAccountDisabledSource;
import com.roamly.merchant.enums.MerchantAccountStatus;
import com.roamly.merchant.enums.MerchantRole;
import com.roamly.merchant.exception.BusinessException;
import com.roamly.merchant.mapper.MerchantAccountMapper;
import com.roamly.merchant.mapper.MerchantApplicationMapper;
import com.roamly.merchant.mapper.MerchantStaffInvitationMapper;
import com.roamly.merchant.result.PageResult;
import com.roamly.merchant.service.MerchantAuthService;
import com.roamly.merchant.service.MerchantStaffService;
import com.roamly.merchant.utils.converter.IdUtils;
import com.roamly.merchant.vo.MerchantStaffInvitationVO;
import com.roamly.merchant.vo.MerchantStaffVO;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/** 在merchant本地事务内实现员工邀请、接受、撤销及账号状态治理。 */
@Slf4j
@Service
public class MerchantStaffServiceImpl implements MerchantStaffService {
    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final String RESPONSE_CACHE_PREFIX = "roamly:merchant:staff-invitation:response:";
    private static final String FAILURE_PREFIX = "roamly:merchant:staff-invitation:failure:";
    private static final int CREDENTIAL_TTL_SECONDS = 60;
    private static final int MAX_ACCEPTANCE_FAILURES = 5;

    private final MerchantStaffInvitationMapper invitationMapper;
    private final MerchantAccountMapper accountMapper;
    private final MerchantApplicationMapper applicationMapper;
    private final MerchantAuthService authService;
    private final StringRedisTemplate redis;
    private final String hmacSecret;
    private final SecureRandom secureRandom = new SecureRandom();

    public MerchantStaffServiceImpl(
            MerchantStaffInvitationMapper invitationMapper,
            MerchantAccountMapper accountMapper,
            MerchantApplicationMapper applicationMapper,
            MerchantAuthService authService,
            StringRedisTemplate redis,
            @Value("${ray.merchant-invitation.hmac-secret}") String hmacSecret) {
        if (!StringUtils.hasText(hmacSecret)) {
            throw new IllegalArgumentException("商户邀请 HMAC 密钥不能为空");
        }
        this.invitationMapper = invitationMapper;
        this.accountMapper = accountMapper;
        this.applicationMapper = applicationMapper;
        this.authService = authService;
        this.redis = redis;
        this.hmacSecret = hmacSecret;
    }

    /** 查询当前租户门店的店长与核销员，不返回租户本人。 */
    @Override
    public PageResult<MerchantStaffVO> list(int page, int size) {
        MerchantAccount tenant = requireTenant();
        Page<MerchantAccount> result = accountMapper.selectPage(
                new Page<>(page, size),
                new QueryWrapper<MerchantAccount>()
                        .eq("shop_id", tenant.getShopId())
                        .in("role", MerchantRole.MANAGER.name(), MerchantRole.VERIFIER.name())
                        .orderByAsc("id"));
        return new PageResult<>(result.getRecords().stream().map(this::toStaff).toList(),
                page, size, result.getTotal());
    }

    /** 锁定租户和目标账号，签发数据库可验证、Redis可重放的60秒凭证。 */
    @Override
    @Transactional
    public MerchantStaffInvitationVO invite(
            MerchantStaffInvitationCreateDTO request, String idempotencyKey) {
        MerchantAccount current = requireTenant();
        MerchantAccount tenant = accountMapper.selectByIdForUpdate(current.getId());
        requireTenant(tenant);
        MerchantRole targetRole = parseStaffRole(request.role());
        LocalDateTime now = LocalDateTime.now();
        MerchantAccount target = accountMapper.selectByPhoneForUpdate(request.phone());
        if (target == null) {
            throw BusinessException.notFound(
                    "MERCHANT_INVITEE_NOT_REGISTERED", "该手机号尚未注册商户端账号");
        }

        String fingerprint = DigestUtil.sha256Hex(request.phone() + "|" + targetRole.name());
        MerchantStaffInvitation replay = invitationMapper.selectByIssueKey(tenant.getId(), idempotencyKey);
        if (replay != null) {
            return replayIssuedCredential(replay, fingerprint, tenant.getId(), idempotencyKey, now);
        }

        requireEligibleVisitor(target);
        if (applicationMapper.selectByAccountForUpdate(target.getId()) != null) {
            throw BusinessException.conflict(
                    "MERCHANT_INVITEE_HAS_APPLICATION", "该账号已创建入驻申请，不能接受公司邀请");
        }
        invitationMapper.update(null, new UpdateWrapper<MerchantStaffInvitation>()
                .eq("target_phone", target.getPhone())
                .eq("status", "PENDING")
                .le("expire_time", now)
                .set("status", "EXPIRED"));
        if (invitationMapper.selectActiveByPhoneForUpdate(target.getPhone(), now) != null) {
            throw BusinessException.conflict(
                    "MERCHANT_INVITATION_ALREADY_ACTIVE", "该账号已有未过期邀请，请稍后再试");
        }

        String credentialCode = "%06d".formatted(secureRandom.nextInt(1_000_000));
        MerchantStaffInvitation invitation = new MerchantStaffInvitation()
                .setShopId(tenant.getShopId())
                .setInviterAccountId(tenant.getId())
                .setCredentialDigest(credentialDigest(target.getPhone(), credentialCode))
                .setTargetPhone(target.getPhone())
                .setTargetRole(targetRole.name())
                .setStatus("PENDING")
                .setExpireTime(now.plusSeconds(CREDENTIAL_TTL_SECONDS))
                .setIssueIdempotencyKey(idempotencyKey)
                .setIssueRequestFingerprint(fingerprint);
        if (invitationMapper.insert(invitation) != 1 || invitation.getId() == null) {
            throw new IllegalStateException("员工邀请写入失败");
        }
        cacheIssuedCredential(tenant.getId(), idempotencyKey, credentialCode);
        log.info("[商户员工] 邀请已签发，invitationId={}，shopId={}，targetRole={}",
                invitation.getId(), tenant.getShopId(), targetRole.name());
        return toInvitation(invitation, credentialCode, now);
    }

    /** 只允许邀请所属门店的租户撤销仍为PENDING的邀请。 */
    @Override
    @Transactional
    public MerchantStaffInvitationVO revoke(Long id, String idempotencyKey) {
        MerchantAccount tenant = requireTenant();
        MerchantStaffInvitation invitation = invitationMapper.selectByIdForUpdate(id);
        if (invitation == null || !tenant.getShopId().equals(invitation.getShopId())) {
            throw BusinessException.notFound("INVITATION_NOT_FOUND", "邀请不存在");
        }
        if (!"PENDING".equals(invitation.getStatus())) {
            throw BusinessException.conflict("INVITATION_STATUS_CONFLICT", "邀请状态已变化");
        }
        LocalDateTime now = LocalDateTime.now();
        int changed = invitationMapper.update(null, new UpdateWrapper<MerchantStaffInvitation>()
                .eq("id", invitation.getId())
                .eq("status", "PENDING")
                .set("status", "REVOKED")
                .set("revoked_time", now));
        if (changed != 1) {
            throw BusinessException.conflict("INVITATION_STATUS_CONFLICT", "邀请状态已变化");
        }
        invitation.setStatus("REVOKED").setRevokedTime(now);
        deleteKey(responseCacheKey(invitation.getInviterAccountId(), invitation.getIssueIdempotencyKey()));
        log.info("[商户员工] 邀请已撤销，invitationId={}，shopId={}", id, tenant.getShopId());
        return toInvitation(invitation, null, now);
    }

    /** 将邀请和目标账号在同一本地事务推进，避免角色绑定与邀请结果分离。 */
    @Override
    @Transactional
    public MerchantStaffVO accept(MerchantStaffAcceptanceDTO request, String idempotencyKey) {
        MerchantAccount current = authService.requireCurrentAccount();
        assertAcceptanceAttemptsAllowed(current.getId());
        MerchantAccount locked = accountMapper.selectByIdForUpdate(current.getId());
        if (locked == null) throw invalidCredential();

        String digest = credentialDigest(locked.getPhone(), request.credentialCode());
        MerchantStaffInvitation invitation = invitationMapper.selectByCredentialForUpdate(locked.getPhone(), digest);
        if (invitation != null
                && "ACCEPTED".equals(invitation.getStatus())
                && locked.getId().equals(invitation.getAcceptedAccountId())
                && idempotencyKey.equals(invitation.getAcceptanceIdempotencyKey())) {
            return toStaff(locked);
        }
        if (invitation == null) {
            registerAcceptanceFailure(locked.getId());
            throw invalidCredential();
        }
        LocalDateTime now = LocalDateTime.now();
        if (!"PENDING".equals(invitation.getStatus()) || !invitation.getExpireTime().isAfter(now)) {
            if ("PENDING".equals(invitation.getStatus())) {
                invitationMapper.update(null, new UpdateWrapper<MerchantStaffInvitation>()
                        .eq("id", invitation.getId())
                        .eq("status", "PENDING")
                        .set("status", "EXPIRED"));
            }
            registerAcceptanceFailure(locked.getId());
            throw invalidCredential();
        }

        requireEligibleVisitor(locked);
        if (applicationMapper.selectByAccountForUpdate(locked.getId()) != null) {
            throw BusinessException.conflict(
                    "MERCHANT_INVITEE_HAS_APPLICATION", "当前账号已创建入驻申请，不能接受公司邀请");
        }
        int accountChanged = accountMapper.update(null, new UpdateWrapper<MerchantAccount>()
                .eq("id", locked.getId())
                .eq("version", locked.getVersion())
                .eq("role", MerchantRole.VISITOR.name())
                .eq("status", MerchantAccountStatus.NOT_APPLIED.name())
                .isNull("shop_id")
                .set("shop_id", invitation.getShopId())
                .set("role", invitation.getTargetRole())
                .set("status", MerchantAccountStatus.ACTIVE.name())
                .setSql("version=version+1"));
        if (accountChanged != 1) {
            throw BusinessException.conflict(
                    "MERCHANT_ACCOUNT_BINDING_CONFLICT", "账号归属已变化，请刷新后重试");
        }
        int invitationChanged = invitationMapper.update(null, new UpdateWrapper<MerchantStaffInvitation>()
                .eq("id", invitation.getId())
                .eq("status", "PENDING")
                .gt("expire_time", now)
                .set("status", "ACCEPTED")
                .set("accepted_time", now)
                .set("accepted_account_id", locked.getId())
                .set("acceptance_idempotency_key", idempotencyKey));
        if (invitationChanged != 1) {
            throw BusinessException.conflict("INVITATION_STATUS_CONFLICT", "邀请已被其他请求处理");
        }
        invitationMapper.update(null, new UpdateWrapper<MerchantStaffInvitation>()
                .eq("target_phone", locked.getPhone())
                .eq("status", "PENDING")
                .ne("id", invitation.getId())
                .set("status", "REVOKED")
                .set("revoked_time", now));
        deleteKey(failureKey(locked.getId()));
        MerchantAccount accepted = accountMapper.selectById(locked.getId());
        log.info("[商户员工] 邀请已接受，invitationId={}，merchantAccountId={}，shopId={}，role={}",
                invitation.getId(), locked.getId(), invitation.getShopId(), invitation.getTargetRole());
        return toStaff(accepted);
    }

    /** 使用显式NULL更新修复单体启用路径，保持数据库停用字段约束。 */
    @Override
    @Transactional
    public MerchantStaffVO setEnabled(Long id, boolean enabled, String idempotencyKey) {
        MerchantAccount tenant = requireTenant();
        MerchantAccount target = accountMapper.selectByIdForUpdate(id);
        if (target == null
                || !tenant.getShopId().equals(target.getShopId())
                || !(MerchantRole.MANAGER.name().equals(target.getRole())
                || MerchantRole.VERIFIER.name().equals(target.getRole()))) {
            throw BusinessException.notFound("MERCHANT_STAFF_NOT_FOUND", "员工不存在");
        }
        UpdateWrapper<MerchantAccount> update = new UpdateWrapper<MerchantAccount>()
                .eq("id", target.getId())
                .eq("shop_id", tenant.getShopId())
                .in("role", MerchantRole.MANAGER.name(), MerchantRole.VERIFIER.name())
                .setSql("version=version+1");
        if (enabled) {
            update.set("status", MerchantAccountStatus.ACTIVE.name())
                    .set("disabled_source", null)
                    .set("disabled_reason", null)
                    .set("disabled_at", null);
        } else {
            update.set("status", MerchantAccountStatus.DISABLED.name())
                    .set("disabled_source", MerchantAccountDisabledSource.STAFF_MANAGEMENT.name())
                    .set("disabled_reason", "租户停用员工")
                    .set("disabled_at", LocalDateTime.now());
        }
        if (accountMapper.update(null, update) != 1) {
            throw BusinessException.conflict("MERCHANT_ACCOUNT_BINDING_CONFLICT", "员工状态已变化，请刷新后重试");
        }
        authService.invalidateAllSessions(List.of(target.getId()));
        MerchantAccount updated = accountMapper.selectById(target.getId());
        log.info("[商户员工] 员工状态已更新，merchantAccountId={}，shopId={}，enabled={}",
                target.getId(), tenant.getShopId(), enabled);
        return toStaff(updated);
    }

    private MerchantAccount requireTenant() {
        MerchantAccount account = authService.requireCurrentAccount();
        requireTenant(account);
        return account;
    }

    private void requireTenant(MerchantAccount account) {
        if (account == null
                || !MerchantRole.TENANT.name().equals(account.getRole())
                || !MerchantAccountStatus.ACTIVE.name().equals(account.getStatus())
                || account.getShopId() == null) {
            throw BusinessException.forbidden("MERCHANT_STAFF_FORBIDDEN", "仅激活租户可管理员工");
        }
    }

    private MerchantRole parseStaffRole(String roleValue) {
        MerchantRole role;
        try {
            role = MerchantRole.valueOf(roleValue);
        } catch (IllegalArgumentException exception) {
            throw BusinessException.badRequest(
                    "MERCHANT_STAFF_ROLE_INVALID", "员工角色只能为店长或核销员");
        }
        if (role != MerchantRole.MANAGER && role != MerchantRole.VERIFIER) {
            throw BusinessException.badRequest(
                    "MERCHANT_STAFF_ROLE_INVALID", "员工角色只能为店长或核销员");
        }
        return role;
    }

    private void requireEligibleVisitor(MerchantAccount account) {
        if (account.getShopId() != null) {
            throw BusinessException.conflict("MERCHANT_STAFF_ALREADY_BOUND", "该账号已绑定公司");
        }
        if (!MerchantRole.VISITOR.name().equals(account.getRole())
                || !MerchantAccountStatus.NOT_APPLIED.name().equals(account.getStatus())) {
            throw BusinessException.conflict(
                    "MERCHANT_INVITEE_INELIGIBLE", "该账号当前状态不能接受邀请");
        }
    }

    private MerchantStaffInvitationVO replayIssuedCredential(
            MerchantStaffInvitation invitation,
            String fingerprint,
            Long tenantId,
            String idempotencyKey,
            LocalDateTime now) {
        if (!fingerprint.equals(invitation.getIssueRequestFingerprint())) {
            throw BusinessException.conflict(
                    "MERCHANT_INVITATION_IDEMPOTENCY_CONFLICT", "邀请幂等键已用于其他请求");
        }
        if (!"PENDING".equals(invitation.getStatus()) || !invitation.getExpireTime().isAfter(now)) {
            throw BusinessException.conflict("INVITATION_EXPIRED", "邀请凭证已失效，请重新生成");
        }
        String credentialCode = readCachedCredential(tenantId, idempotencyKey);
        if (!StringUtils.hasText(credentialCode)) {
            throw new BusinessException(
                    503, "MERCHANT_INVITATION_SERVICE_UNAVAILABLE", "邀请服务暂不可用，请重新生成");
        }
        return toInvitation(invitation, credentialCode, now);
    }

    private MerchantStaffInvitationVO toInvitation(
            MerchantStaffInvitation invitation, String credentialCode, LocalDateTime now) {
        MerchantRole role = MerchantRole.valueOf(invitation.getTargetRole());
        long remainingSeconds = Math.max(0, ChronoUnit.SECONDS.between(now, invitation.getExpireTime()));
        return new MerchantStaffInvitationVO(
                IdUtils.format(invitation.getId()),
                invitation.getTargetPhone(),
                role.name(),
                role.label(),
                invitation.getStatus(),
                invitation.getExpireTime(),
                Math.min(CREDENTIAL_TTL_SECONDS, remainingSeconds),
                credentialCode);
    }

    private MerchantStaffVO toStaff(MerchantAccount account) {
        MerchantRole role = MerchantRole.valueOf(account.getRole());
        MerchantAccountStatus status = MerchantAccountStatus.valueOf(account.getStatus());
        return new MerchantStaffVO(
                IdUtils.format(account.getId()), account.getPhone(), account.getNickname(),
                role.name(), role.label(), status.name(), status.label());
    }

    private String credentialDigest(String phone, String credentialCode) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(hmacSecret.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM));
            return HexFormat.of().formatHex(
                    mac.doFinal((phone + ":" + credentialCode).getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("无法计算商户邀请凭证摘要", exception);
        }
    }

    private void cacheIssuedCredential(Long tenantId, String idempotencyKey, String credentialCode) {
        try {
            redis.opsForValue().set(
                    responseCacheKey(tenantId, idempotencyKey), credentialCode,
                    Duration.ofSeconds(CREDENTIAL_TTL_SECONDS));
        } catch (DataAccessException exception) {
            throw unavailable(exception);
        }
    }

    private String readCachedCredential(Long tenantId, String idempotencyKey) {
        try {
            return redis.opsForValue().get(responseCacheKey(tenantId, idempotencyKey));
        } catch (DataAccessException exception) {
            throw unavailable(exception);
        }
    }

    private void assertAcceptanceAttemptsAllowed(Long accountId) {
        try {
            String value = redis.opsForValue().get(failureKey(accountId));
            if (value != null && Long.parseLong(value) >= MAX_ACCEPTANCE_FAILURES) {
                throw acceptanceLimited();
            }
        } catch (NumberFormatException exception) {
            deleteKey(failureKey(accountId));
        } catch (DataAccessException exception) {
            throw unavailable(exception);
        }
    }

    private void registerAcceptanceFailure(Long accountId) {
        try {
            String key = failureKey(accountId);
            Long failures = redis.opsForValue().increment(key);
            if (failures != null && failures == 1) {
                redis.expire(key, CREDENTIAL_TTL_SECONDS, TimeUnit.SECONDS);
            }
            if (failures != null && failures >= MAX_ACCEPTANCE_FAILURES) {
                throw acceptanceLimited();
            }
        } catch (DataAccessException exception) {
            throw unavailable(exception);
        }
    }

    private void deleteKey(String key) {
        if (!StringUtils.hasText(key)) return;
        try {
            redis.delete(key);
        } catch (DataAccessException ignored) {
            log.warn("[商户员工] Redis清理失败，业务数据库结果保持不变");
        }
    }

    private String responseCacheKey(Long tenantId, String idempotencyKey) {
        return RESPONSE_CACHE_PREFIX + tenantId + ":" + DigestUtil.sha256Hex(idempotencyKey).substring(0, 24);
    }

    private String failureKey(Long accountId) {
        return FAILURE_PREFIX + accountId;
    }

    private BusinessException invalidCredential() {
        return BusinessException.badRequest(
                "INVITATION_INVALID_OR_EXPIRED", "邀请凭证错误或已失效");
    }

    private BusinessException acceptanceLimited() {
        return new BusinessException(
                429, "INVITATION_ATTEMPTS_LIMITED", "尝试次数过多，请60秒后重试");
    }

    private BusinessException unavailable(DataAccessException exception) {
        return new BusinessException(
                503, "MERCHANT_INVITATION_SERVICE_UNAVAILABLE", "邀请服务暂不可用，请稍后重试", exception);
    }
}
