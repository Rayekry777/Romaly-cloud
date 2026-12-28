package com.roamly.platform.service;

import com.roamly.platform.config.S3StorageProperties;
import com.roamly.platform.entity.BusinessMediaAsset;
import com.roamly.platform.entity.ConsumerMediaAsset;
import com.roamly.platform.exception.ObjectStorageException;
import com.roamly.platform.repository.BusinessMediaRepository;
import com.roamly.platform.repository.ConsumerMediaRepository;
import com.roamly.platform.storage.ObjectStoragePort;

import java.time.Clock;
import java.time.LocalDateTime;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** 分批推进过期媒体状态，并在数据库事务外清理私有对象。 */
@Slf4j
@Service
@ConditionalOnProperty(prefix = "ray.storage", name = "enabled", havingValue = "true")
public class PlatformMediaCleanupService {
    private final BusinessMediaRepository businessMedia;
    private final ConsumerMediaRepository consumerMedia;
    private final ObjectStoragePort storage;
    private final Clock clock;
    private final int batchSize;

    public PlatformMediaCleanupService(BusinessMediaRepository businessMedia,
            ConsumerMediaRepository consumerMedia, ObjectStoragePort storage, Clock clock,
            S3StorageProperties properties) {
        this.businessMedia = businessMedia;
        this.consumerMedia = consumerMedia;
        this.storage = storage;
        this.clock = clock;
        batchSize = properties.getCleanupBatchSize();
        if (batchSize < 1 || batchSize > 1000) {
            throw new IllegalArgumentException("媒体清理批次必须在1到1000之间");
        }
    }

    /** 执行一轮有限清理；对象删除失败保留重试标记，并汇总给调度中心。 */
    public CleanupResult cleanupOnce() {
        LocalDateTime now = LocalDateTime.now(clock);
        int markedBusiness = 0;
        for (BusinessMediaAsset asset : businessMedia.findExpiredTemporary(now, batchSize)) {
            if (businessMedia.markExpiredTemporary(asset.id(), now)) markedBusiness++;
        }
        int markedConsumer = 0;
        for (ConsumerMediaAsset asset : consumerMedia.findExpiredTemporary(now, batchSize)) {
            if (consumerMedia.markExpiredTemporary(asset.id(), now)) markedConsumer++;
        }

        int deletedBusiness = 0;
        int failedBusiness = 0;
        for (BusinessMediaAsset asset : businessMedia.findPendingObjectCleanup(batchSize)) {
            try {
                storage.delete(asset.objectKey());
                businessMedia.confirmObjectDeleted(asset.id());
                deletedBusiness++;
            } catch (ObjectStorageException exception) {
                failedBusiness++;
                log.warn("[平台媒体清理] 经营媒体对象删除失败，mediaId={}", asset.id());
            }
        }

        int deletedConsumer = 0;
        int failedConsumer = 0;
        for (ConsumerMediaAsset asset : consumerMedia.findPendingObjectCleanup(batchSize)) {
            try {
                if (consumerObjectKey(asset).contains("/curated-")) continue;
                storage.delete(consumerObjectKey(asset));
                consumerMedia.confirmObjectDeleted(asset.id());
                deletedConsumer++;
            } catch (ObjectStorageException | IllegalStateException exception) {
                failedConsumer++;
                log.warn("[平台媒体清理] 消费者媒体对象删除失败，mediaId={}", asset.id());
            }
        }

        var result = new CleanupResult(markedBusiness, deletedBusiness, failedBusiness,
                markedConsumer, deletedConsumer, failedConsumer);
        log.info("[平台媒体清理] 执行完成，经营媒体标记={}，经营对象删除={}，经营对象失败={}，消费者媒体标记={}，消费者对象删除={}，消费者对象失败={}",
                result.markedBusiness(), result.deletedBusiness(), result.failedBusiness(),
                result.markedConsumer(), result.deletedConsumer(), result.failedConsumer());
        return result;
    }

    private String consumerObjectKey(ConsumerMediaAsset asset) {
        if (asset.storagePath() == null || !asset.storagePath().startsWith("/media/")) {
            throw new IllegalStateException("消费者媒体路径无效");
        }
        return asset.storagePath().substring("/media/".length());
    }

    /** 一轮清理的有限统计，不包含对象键或任何凭据。 */
    public record CleanupResult(int markedBusiness, int deletedBusiness, int failedBusiness,
            int markedConsumer, int deletedConsumer, int failedConsumer) {
        public int failures() { return failedBusiness + failedConsumer; }
    }
}
