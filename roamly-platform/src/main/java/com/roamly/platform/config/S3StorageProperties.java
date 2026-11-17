package com.roamly.platform.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** 启用媒体子项时绑定必填S3参数，凭据只来自环境变量。 */
@Component
@ConfigurationProperties(prefix = "ray.storage")
@ConditionalOnProperty(prefix = "ray.storage", name = "enabled", havingValue = "true")
public class S3StorageProperties {
    private long temporaryRetentionHours = 24;
    private int cleanupBatchSize = 100;
    private final S3 s3 = new S3();

    public long getTemporaryRetentionHours() {
        return temporaryRetentionHours;
    }

    public void setTemporaryRetentionHours(long value) {
        temporaryRetentionHours = value;
    }

    public int getCleanupBatchSize() {
        return cleanupBatchSize;
    }

    public void setCleanupBatchSize(int value) {
        cleanupBatchSize = value;
    }

    public S3 getS3() {
        return s3;
    }

    public static class S3 {
        private String endpoint;
        private String region;
        private String bucket;
        private String accessKey;
        private String secretKey;

        public String getEndpoint() { return endpoint; }
        public void setEndpoint(String value) { endpoint = value; }
        public String getRegion() { return region; }
        public void setRegion(String value) { region = value; }
        public String getBucket() { return bucket; }
        public void setBucket(String value) { bucket = value; }
        public String getAccessKey() { return accessKey; }
        public void setAccessKey(String value) { accessKey = value; }
        public String getSecretKey() { return secretKey; }
        public void setSecretKey(String value) { secretKey = value; }
    }
}
