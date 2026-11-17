package com.roamly.merchant.service;

import com.roamly.merchant.repository.ReviewMediaChangeStore;
import com.roamly.merchant.client.ReviewMediaGateway;
import com.roamly.api.platform.ReviewMediaBindingSnapshot;
import com.roamly.api.platform.ReviewMediaOperationCommand;
import java.time.Duration;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/** 恢复merchant已提交但platform确认回执尚未落库的点评媒体变更。 */
@Slf4j
@Service
public class MerchantReviewMediaRecoveryService {
    static final int MAX_BATCH_SIZE = 20;
    static final Duration MINIMUM_AGE = Duration.ofSeconds(30);
    private final ReviewMediaChangeStore changes;
    private final ReviewMediaGateway media;

    public MerchantReviewMediaRecoveryService(ReviewMediaChangeStore changes, ReviewMediaGateway media) {
        this.changes = changes;
        this.media = media;
    }

    /** 有限恢复最新点评媒体变更；单条失败保留原Outbox和幂等键供下次重试。 */
    public RecoveryResult recoverBatch() {
        List<ReviewMediaChangeStore.RecoverableChange> pending =
                changes.findRecoverable(MAX_BATCH_SIZE, MINIMUM_AGE);
        int recovered = 0;
        int retained = 0;
        for (ReviewMediaChangeStore.RecoverableChange change : pending) {
            try {
                recover(change);
                recovered++;
            } catch (RuntimeException exception) {
                retained++;
                log.warn("[商户点评媒体] 后台恢复保留待重试，reviewId={}，eventId={}，failureType={}",
                        change.reviewId(), change.eventId(), exception.getClass().getSimpleName());
            }
        }
        return new RecoveryResult(pending.size(), recovered, retained);
    }

    private void recover(ReviewMediaChangeStore.RecoverableChange change) {
        var command = new ReviewMediaOperationCommand(change.reviewId().toString(), change.operationId());
        ReviewMediaBindingSnapshot snapshot = media.snapshotForRecovery(command);
        validate(change, snapshot);
        if ("PREPARED".equals(snapshot.state())) {
            snapshot = media.commitForRecovery("review-commit-" + change.eventId(), command);
            validate(change, snapshot);
        }
        if (!"COMMITTED".equals(snapshot.state())) {
            throw new IllegalStateException("点评媒体恢复状态不可确认");
        }
        changes.confirm(change.eventId(), change.operationId());
    }

    private void validate(ReviewMediaChangeStore.RecoverableChange change, ReviewMediaBindingSnapshot snapshot) {
        List<Long> actual = snapshot.media().stream().map(item -> Long.parseLong(item.id())).toList();
        if (!change.reviewId().toString().equals(snapshot.reviewId())
                || !change.operationId().equals(snapshot.operationId())
                || !change.mediaIds().equals(actual)) {
            throw new IllegalStateException("点评媒体恢复快照与本地事实不一致");
        }
    }

    /** 一轮有限恢复统计，不包含媒体详情或服务凭据。 */
    public record RecoveryResult(int processed, int recovered, int retained) {}
}
