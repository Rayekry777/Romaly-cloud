package com.roamly.merchant.service;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.roamly.merchant.entity.MerchantAccount;
import com.roamly.merchant.entity.MerchantApplication;
import com.roamly.merchant.enums.MerchantAccountStatus;
import com.roamly.merchant.enums.MerchantApplicationStatus;
import com.roamly.merchant.enums.MerchantRole;
import com.roamly.merchant.mapper.MerchantAccountMapper;
import com.roamly.merchant.mapper.MerchantApplicationMapper;
import com.roamly.merchant.client.ApplicationMediaGateway;
import com.roamly.merchant.repository.ApplicationSubmissionRecoveryStore;
import com.roamly.api.platform.ApplicationMediaCommand;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** 恢复已接受提交意图但尚未完成merchant本地推进的入驻申请。 */
@Slf4j
@Service
public class MerchantApplicationSubmissionRecoveryService {
    static final int MAX_BATCH_SIZE = 20;
    static final Duration MINIMUM_AGE = Duration.ofSeconds(30);
    private static final TypeReference<List<Long>> IDS_TYPE = new TypeReference<>() {};
    private final ApplicationSubmissionRecoveryStore intents;
    private final ApplicationMediaGateway media;
    private final MerchantApplicationMapper applications;
    private final MerchantAccountMapper accounts;
    private final TransactionTemplate transactions;
    private final JsonMapper json = JsonMapper.builder().build();

    public MerchantApplicationSubmissionRecoveryService(ApplicationSubmissionRecoveryStore intents,
            ApplicationMediaGateway media, MerchantApplicationMapper applications,
            MerchantAccountMapper accounts, PlatformTransactionManager transactionManager) {
        this.intents = intents;
        this.media = media;
        this.applications = applications;
        this.accounts = accounts;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    public RecoveryResult recoverBatch() {
        int recovered = 0;
        int cancelled = 0;
        int retained = 0;
        var pending = intents.findRecoverable(MAX_BATCH_SIZE, MINIMUM_AGE);
        for (var intent : pending) {
            try {
                Boolean completed = transactions.execute(status -> recover(intent));
                if (Boolean.TRUE.equals(completed)) recovered++;
                else cancelled++;
            } catch (RuntimeException exception) {
                retained++;
                log.warn("[商户入驻] 后台提交恢复保留待重试，applicationId={}，eventId={}，failureType={}",
                        intent.applicationId(), intent.eventId(), exception.getClass().getSimpleName());
            }
        }
        return new RecoveryResult(pending.size(), recovered, cancelled, retained);
    }

    /** 锁定merchant事实后调用platform并原子推进，避免草稿编辑与恢复交叉。 */
    boolean recover(ApplicationSubmissionRecoveryStore.RecoverableIntent intent) {
        MerchantApplication application = applications.selectByIdForUpdate(intent.applicationId());
        MerchantAccount account = accounts.selectByIdForUpdate(intent.accountId());
        if (application == null || account == null
                || !intent.accountId().equals(application.getMerchantAccountId())) {
            intents.cancel(intent.eventId(), "APPLICATION_NOT_RECOVERABLE");
            return false;
        }
        if (MerchantApplicationStatus.PENDING.name().equals(application.getStatus())
                && intent.externalKey().equals(application.getSubmissionIdempotencyKey())) {
            intents.confirm(intent.eventId(), intent.fingerprint());
            return true;
        }
        if (!MerchantApplicationStatus.DRAFT.name().equals(application.getStatus())
                || !MerchantAccountStatus.NOT_APPLIED.name().equals(account.getStatus())
                || !MerchantRole.VISITOR.name().equals(account.getRole()) || account.getShopId() != null
                || !intent.applicationVersion().equals(application.getVersion())
                || !matches(application, intent.command())) {
            intents.cancel(intent.eventId(), "APPLICATION_CHANGED");
            return false;
        }
        media.bindForRecovery(bindingKey(intent.applicationId(), intent.externalKey()), intent.command());
        LocalDateTime now = LocalDateTime.now();
        int applicationAffected = applications.update(null, new UpdateWrapper<MerchantApplication>()
                .eq("id", application.getId()).eq("status", MerchantApplicationStatus.DRAFT.name())
                .eq("version", application.getVersion())
                .set("status", MerchantApplicationStatus.PENDING.name())
                .set("submission_idempotency_key", intent.externalKey()).set("submitted_at", now)
                .setSql("version=version+1"));
        int accountAffected = accounts.update(null, new UpdateWrapper<MerchantAccount>()
                .eq("id", account.getId()).eq("status", MerchantAccountStatus.NOT_APPLIED.name())
                .set("status", MerchantAccountStatus.PENDING.name()).setSql("version=version+1"));
        if (applicationAffected != 1 || accountAffected != 1) {
            throw new IllegalStateException("入驻提交恢复并发冲突");
        }
        intents.confirm(intent.eventId(), intent.fingerprint());
        return true;
    }

    private boolean matches(MerchantApplication application, ApplicationMediaCommand command) {
        return Objects.equals(command.merchantAccountId(), application.getMerchantAccountId().toString())
                && Objects.equals(command.applicationId(), application.getId().toString())
                && Objects.equals(command.licenseMediaId(), application.getLicenseMediaId().toString())
                && Objects.equals(command.galleryMediaIds(), readIds(application.getGalleryMediaIdsJson()));
    }

    private List<String> readIds(String value) {
        if (value == null || value.isBlank()) return List.of();
        return json.readValue(value, IDS_TYPE).stream().map(String::valueOf).toList();
    }

    private String bindingKey(Long applicationId, String externalKey) {
        return MerchantApplicationServiceSupport.bindingKey(applicationId, externalKey);
    }

    public record RecoveryResult(int processed, int recovered, int cancelled, int retained) {}
}
