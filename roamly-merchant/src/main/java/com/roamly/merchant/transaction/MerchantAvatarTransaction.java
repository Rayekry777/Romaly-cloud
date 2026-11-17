package com.roamly.merchant.transaction;

import com.roamly.merchant.repository.MerchantAvatarChangeStore;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.roamly.merchant.entity.MerchantAccount;
import com.roamly.merchant.exception.BusinessException;
import com.roamly.merchant.mapper.MerchantAccountMapper;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 原子更新merchant头像引用并追加可恢复的领域事实。 */
@Service
public class MerchantAvatarTransaction {
    private final MerchantAccountMapper accounts;
    private final MerchantAvatarChangeStore changes;

    public MerchantAvatarTransaction(MerchantAccountMapper accounts, MerchantAvatarChangeStore changes) {
        this.accounts = accounts;
        this.changes = changes;
    }

    /** 仅在当前头像仍等于准备阶段快照时提交新引用和Outbox。 */
    @Transactional
    public MerchantAccount commit(Long accountId, Long expectedPreviousMediaId, Long mediaId,
            String eventId, String traceId) {
        MerchantAccount account = accounts.selectByIdForUpdate(accountId);
        if (account == null) {
            throw BusinessException.notFound("MERCHANT_ACCOUNT_NOT_FOUND", "商户账号不存在");
        }
        if (mediaId.equals(account.getAvatarMediaId())) {
            if (changes.find(eventId, accountId, mediaId).isEmpty()) {
                throw BusinessException.conflict("MERCHANT_ACCOUNT_CONFLICT", "账号头像已发生变化");
            }
            return account;
        }
        if (!Objects.equals(expectedPreviousMediaId, account.getAvatarMediaId())) {
            throw BusinessException.conflict("MERCHANT_ACCOUNT_CONFLICT", "账号头像已发生变化");
        }
        int currentVersion = account.getVersion() == null ? 0 : account.getVersion();
        var update = Wrappers.<MerchantAccount>lambdaUpdate()
                .eq(MerchantAccount::getId, accountId)
                .eq(MerchantAccount::getVersion, account.getVersion());
        if (expectedPreviousMediaId == null) update.isNull(MerchantAccount::getAvatarMediaId);
        else update.eq(MerchantAccount::getAvatarMediaId, expectedPreviousMediaId);
        update.set(MerchantAccount::getAvatarMediaId, mediaId)
                .set(MerchantAccount::getVersion, currentVersion + 1);
        if (accounts.update(null, update) != 1) {
            throw BusinessException.conflict("MERCHANT_ACCOUNT_CONFLICT", "账号头像已发生变化");
        }
        changes.append(eventId, accountId, mediaId, expectedPreviousMediaId, currentVersion + 1, traceId);
        account.setAvatarMediaId(mediaId).setVersion(currentVersion + 1);
        return account;
    }
}
