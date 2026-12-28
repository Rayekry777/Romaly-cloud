package com.roamly.support.service;

import com.roamly.support.SupportApplication;
import com.roamly.support.config.SupportIdentifierConfiguration;
import com.roamly.support.config.SupportWebConfiguration;
import com.roamly.support.controller.SupportDocumentationController;
import com.roamly.support.job.SupportAuditDeliveryJob;
import com.roamly.support.job.SupportAuditSchedule;
import com.roamly.support.job.SupportMaintenanceJob;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Arrays;
import com.roamly.clients.identity.ConsumerIdentityClient;
import com.roamly.clients.identity.IdentityClient;
import com.roamly.clients.merchant.MerchantClient;
import com.roamly.clients.platform.SupportMediaClient;
import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.baomidou.mybatisplus.core.incrementer.DefaultIdentifierGenerator;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.mock.env.MockEnvironment;

/** 固定support首个运行基线，不把迁移文件误报为业务接口实现。 */
class SupportRuntimeContractTest {
    @Test
    void applicationOwnsOnlyTheSupportRuntime() {
        assertNotNull(SupportApplication.class.getAnnotation(SpringBootApplication.class));
        assertFalse(SupportApplication.class.isAnnotationPresent(
                org.mybatis.spring.annotation.MapperScan.class));
        EnableFeignClients clients = SupportApplication.class.getAnnotation(
                EnableFeignClients.class);
        assertNotNull(clients);
        assertTrue(Arrays.asList(clients.clients()).contains(ConsumerIdentityClient.class));
        assertTrue(Arrays.asList(clients.clients()).contains(IdentityClient.class));
        assertTrue(Arrays.asList(clients.clients()).contains(MerchantClient.class));
        assertTrue(Arrays.asList(clients.clients()).contains(SupportMediaClient.class));
    }

    @Test
    void runtimeUsesDedicatedDatabaseAndSafeMigrationDefaults() throws Exception {
        String configuration = Files.readString(Path.of("src/main/resources/application.yml"));
        assertTrue(configuration.contains("name: roamly-support"));
        assertTrue(configuration.contains("/roamly_support?"));
        assertTrue(configuration.contains("username: roamly_support"));
        assertTrue(configuration.contains("password: ${SUPPORT_DB_PASSWORD}"));
        assertTrue(configuration.contains("clean-disabled: true"));
        assertTrue(configuration.contains("enabled: false"));
        assertTrue(configuration.contains("RAY_INTERNAL_CONSUMER_IDENTITY_KEY_ID"));
        assertTrue(configuration.contains("RAY_INTERNAL_CONSUMER_IDENTITY_PRIVATE_KEY"));
        assertTrue(configuration.contains("RAY_INTERNAL_ADMIN_IDENTITY_KEY_ID"));
        assertTrue(configuration.contains("RAY_INTERNAL_ADMIN_IDENTITY_PRIVATE_KEY"));
        assertTrue(configuration.contains("identityClient:"));
        assertTrue(configuration.contains("RAY_INTERNAL_MERCHANT_SESSION_KEY_ID"));
        assertTrue(configuration.contains("RAY_INTERNAL_MERCHANT_SESSION_PRIVATE_KEY"));
        assertTrue(configuration.contains("RAY_INTERNAL_SUPPORT_MEDIA_KEY_ID"));
        assertTrue(configuration.contains("RAY_INTERNAL_SUPPORT_MEDIA_PRIVATE_KEY"));
        assertTrue(configuration.contains("max-file-size: 10MB"));
        assertTrue(configuration.contains("supportMediaClient:"));
        assertTrue(configuration.contains("enabled: ${XXL_JOB_ENABLED:false}"));
        assertTrue(configuration.contains("admin-addresses: ${XXL_JOB_ADMIN_ADDRESSES:}"));
        assertTrue(configuration.contains("port: ${XXL_JOB_EXECUTOR_PORT:9994}"));
        assertFalse(configuration.contains("localhost"));
    }

    @Test
    void developmentDocumentationHasStableIdentityAndDiscovery() {
        var document = new SupportWebConfiguration(new MockEnvironment()).supportOpenApi();
        assertEquals("Roamly support API", document.getInfo().getTitle());
        assertEquals("/api", document.getServers().getFirst().getUrl());
        assertNotNull(document.getComponents().getSecuritySchemes().get("BearerAuth"));
        assertNotNull(document.getComponents().getSecuritySchemes().get("ServiceIdentity"));
        Map<String, Object> discovery = new SupportDocumentationController().configuration();
        assertEquals(1, ((java.util.List<?>) discovery.get("urls")).size());
    }

    @Test
    void runtimeSchemaIncludesAttachmentCleanupAndSubscriptionNonce() throws Exception {
        Path migration = Path.of("src/main/resources/db/migration");
        try (var files = Files.list(migration)) {
            assertEquals(java.util.Set.of(
                    "V1__owned_business_baseline.sql",
                    "V2__reliable_event_storage.sql",
                    "V3__attachment_cleanup.sql",
                    "V4__subscription_nonce.sql"),
                    files.map(path -> path.getFileName().toString())
                            .collect(java.util.stream.Collectors.toSet()));
        }
    }

    @Test
    void providesPositiveLongIdentifierGenerator() {
        new ApplicationContextRunner()
                .withUserConfiguration(SupportIdentifierConfiguration.class)
                .run(context -> {
                    IdentifierGenerator generator = context.getBean(IdentifierGenerator.class);
                    assertTrue(generator instanceof DefaultIdentifierGenerator);
                    assertTrue(generator.nextId(this).longValue() > 0);
                });
    }

    @Test
    void supportUsesXxlJobHandlersWithoutDuplicateLocalSchedule() throws Exception {
        String job = Files.readString(Path.of(
                "src/main/java/com/roamly/support/job/SupportMaintenanceJob.java"));
        String auditJob = Files.readString(Path.of(
                "src/main/java/com/roamly/support/job/SupportAuditDeliveryJob.java"));
        String auditFallback = Files.readString(Path.of(
                "src/main/java/com/roamly/support/job/SupportAuditSchedule.java"));
        assertTrue(job.contains("@XxlJob(\"supportSlaRefresh\")"));
        assertTrue(job.contains("@XxlJob(\"supportIdleClose\")"));
        assertFalse(job.contains("@Scheduled"));
        assertTrue(auditJob.contains("@XxlJob(\"supportAuditDelivery\")"));
        assertTrue(auditJob.contains("and ${ray.job.enabled:false}"));
        assertTrue(auditFallback.contains("and !${ray.job.enabled:false}"));
    }
}
