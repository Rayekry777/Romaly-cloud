package com.roamly.platform.storage;

import com.roamly.platform.config.S3StorageProperties;
import com.roamly.platform.exception.ObjectStorageException;

import jakarta.annotation.PreDestroy;
import java.net.URI;
import java.time.Duration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

/** 使用AWS SDK标准S3协议访问SeaweedFS私有桶。 */
@Component
@ConditionalOnProperty(prefix = "ray.storage", name = "enabled", havingValue = "true")
public class S3ObjectStorageAdapter implements ObjectStoragePort {
    private final S3Client client;
    private final String bucket;

    @Autowired
    public S3ObjectStorageAdapter(S3StorageProperties properties) {
        var config = properties.getS3();
        bucket = required(config.getBucket(), "S3 bucket未配置");
        client = S3Client.builder()
                .endpointOverride(URI.create(required(config.getEndpoint(), "S3 endpoint未配置")))
                .region(Region.of(required(config.getRegion(), "S3 region未配置")))
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(
                        required(config.getAccessKey(), "S3 access key未配置"),
                        required(config.getSecretKey(), "S3 secret key未配置"))))
                .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
                .overrideConfiguration(ClientOverrideConfiguration.builder()
                        .apiCallAttemptTimeout(Duration.ofSeconds(5))
                        .apiCallTimeout(Duration.ofSeconds(10))
                        .build())
                .build();
    }

    S3ObjectStorageAdapter(S3Client client, String bucket) {
        this.client = client;
        this.bucket = required(bucket, "S3 bucket未配置");
    }

    @Override
    public java.util.List<String> inventory(int limit) {
        var result=new java.util.ArrayList<String>();
        var request=software.amazon.awssdk.services.s3.model.ListObjectsV2Request.builder()
                .bucket(bucket).maxKeys(Math.min(1000,limit)).build();
        for(var page:client.listObjectsV2Paginator(request)) {
            for(var object:page.contents()) {
                result.add(object.key());
                if(result.size()>=limit) return result;
            }
        }
        return result;
    }

    @Override
    public String bucketName() {
        return bucket;
    }

    @Override
    public void put(String objectKey, String contentType, byte[] content) {
        try {
            client.putObject(PutObjectRequest.builder().bucket(bucket).key(objectKey)
                    .contentType(contentType).build(), RequestBody.fromBytes(content));
        } catch (RuntimeException exception) {
            throw new ObjectStorageException("经营媒体写入失败", exception);
        }
    }

    @Override
    public StoredObject get(String objectKey) {
        try {
            var response = client.getObjectAsBytes(
                    GetObjectRequest.builder().bucket(bucket).key(objectKey).build());
            return new StoredObject(response.asByteArray(), response.response().contentType());
        } catch (RuntimeException exception) {
            throw new ObjectStorageException("经营媒体读取失败", exception);
        }
    }

    @Override
    public void delete(String objectKey) {
        try {
            client.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(objectKey).build());
        } catch (RuntimeException exception) {
            throw new ObjectStorageException("经营媒体删除失败", exception);
        }
    }

    @PreDestroy
    public void close() {
        client.close();
    }

    private static String required(String value, String message) {
        if (value == null || value.isBlank()) throw new IllegalStateException(message);
        return value;
    }
}
