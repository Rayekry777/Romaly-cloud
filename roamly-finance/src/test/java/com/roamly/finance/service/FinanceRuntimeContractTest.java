package com.roamly.finance.service;

import com.roamly.finance.FinanceApplication;
import com.roamly.finance.config.FinanceWebConfiguration;
import com.roamly.finance.config.RocketMqFinanceRefundConfiguration;
import com.roamly.finance.job.FinanceSettlementGenerationJob;
import com.roamly.finance.repository.FinancePaymentRepository;
import com.roamly.finance.repository.FinanceRefundRepository;
import com.roamly.finance.repository.FinanceSettlementRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.roamly.clients.identity.IdentityClient;
import com.roamly.clients.merchant.MerchantClient;
import com.roamly.clients.trade.TradeFinanceClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.mock.env.MockEnvironment;

/** 固定finance运行边界、数据库归属和文档契约。 */
class FinanceRuntimeContractTest {
    @Test
    void applicationDoesNotRegisterPortsAsMyBatisMappers() {
        assertNotNull(FinanceApplication.class.getAnnotation(SpringBootApplication.class));
        assertFalse(FinanceApplication.class.isAnnotationPresent(
                org.mybatis.spring.annotation.MapperScan.class));
        EnableFeignClients clients = FinanceApplication.class.getAnnotation(
                EnableFeignClients.class);
        assertNotNull(clients);
        assertTrue(Arrays.asList(clients.clients()).contains(IdentityClient.class));
        assertTrue(Arrays.asList(clients.clients()).contains(MerchantClient.class));
        assertTrue(Arrays.asList(clients.clients()).contains(TradeFinanceClient.class));
        assertEquals("roamly-finance-refund-consumer",
                RocketMqFinanceRefundConfiguration.CONSUMER_GROUP);
    }

    @Test
    void runtimeConfigurationUsesDedicatedDatabaseAndSafeDefaults() throws Exception {
        String configuration = Files.readString(Path.of("src/main/resources/application.yml"));
        assertTrue(configuration.contains("name: roamly-finance"));
        assertTrue(configuration.contains("/roamly_finance?"));
        assertTrue(configuration.contains("username: roamly_finance"));
        assertTrue(configuration.contains("enabled: ${SEATA_ENABLED:false}"));
        assertTrue(configuration.contains("clean-disabled: true"));
        assertTrue(configuration.contains("RAY_INTERNAL_PAYMENT_TRUSTED_KEYS"));
        assertTrue(configuration.contains("RAY_INTERNAL_IDENTITY_ADMIN_KEY_ID"));
        assertTrue(configuration.contains("RAY_INTERNAL_IDENTITY_ADMIN_PRIVATE_KEY"));
        assertTrue(configuration.contains("RAY_INTERNAL_MERCHANT_SESSION_KEY_ID"));
        assertTrue(configuration.contains("RAY_INTERNAL_MERCHANT_SESSION_PRIVATE_KEY"));
        assertTrue(configuration.contains("RAY_INTERNAL_TRADE_FINANCE_KEY_ID"));
        assertTrue(configuration.contains("RAY_INTERNAL_TRADE_FINANCE_PRIVATE_KEY"));
        assertTrue(configuration.contains("enabled: ${XXL_JOB_ENABLED:false}"));
        assertTrue(configuration.contains("admin-addresses: ${XXL_JOB_ADMIN_ADDRESSES:}"));
        assertTrue(configuration.contains("address: ${XXL_JOB_EXECUTOR_ADDRESS:}"));
        assertTrue(configuration.contains("port: ${XXL_JOB_EXECUTOR_PORT:9995}"));
        assertFalse(configuration.contains("RAY_JOB_"));
        String migration = Files.readString(Path.of(
                "src/main/resources/db/migration/V3__single_completed_payment_per_order.sql"));
        assertTrue(migration.contains("PARTIALLY_REFUNDED"));
        assertTrue(migration.contains("uk_payment_transaction_completed_order"));
    }

    @Test
    void developmentOpenApiHasFinanceIdentityAndServiceSecurity() {
        var document = new FinanceWebConfiguration(new MockEnvironment()).financeOpenApi();
        assertEquals("Roamly finance API", document.getInfo().getTitle());
        assertEquals("/api", document.getServers().getFirst().getUrl());
        assertNotNull(document.getComponents().getSecuritySchemes().get("BearerAuth"));
        assertNotNull(document.getComponents().getSecuritySchemes().get("ServiceIdentity"));
    }

    @Test
    void completedPaymentLockAvoidsSeataUnsupportedJoinForUpdate() throws Exception {
        String repository = Files.readString(Path.of(
                "src/main/java/com/roamly/finance/repository/FinancePaymentRepository.java"));
        int methodStart = repository.indexOf("public PaymentFact findCompletedForUpdate");
        int methodEnd = repository.indexOf("/** 查询当前幂等键事实", methodStart);
        String lockQuery = repository.substring(methodStart, methodEnd);
        assertTrue(lockQuery.contains("FROM payment_transaction"));
        assertTrue(lockQuery.contains("FOR UPDATE"));
        assertFalse(lockQuery.contains("JOIN"));
        assertTrue(lockQuery.contains("findFrozenLedgerShopId(orderId)"));
    }

    @Test
    void refundDecisionChecksOtherActiveRowsWithCurrentLockingRead() throws Exception {
        String repository = Files.readString(Path.of(
                "src/main/java/com/roamly/finance/repository/FinanceRefundRepository.java"));
        int methodStart = repository.indexOf("public boolean hasOtherActiveRefund");
        int methodEnd = repository.indexOf("public int approve", methodStart);
        String currentRead = repository.substring(methodStart, methodEnd);
        assertTrue(currentRead.contains("ORDER BY id FOR UPDATE"));
        assertFalse(currentRead.contains("SELECT COUNT(*)"));
    }

    @Test
    void settlementQueriesHaveStableAdminPagingIndex() throws Exception {
        String migration = Files.readString(Path.of(
                "src/main/resources/db/migration/V7__settlement_batch_query_index.sql"));
        assertTrue(migration.contains("idx_settlement_batch_date_id"));
        assertTrue(migration.contains("`settlement_date`, `id`"));
        String repository = Files.readString(Path.of(
                "src/main/java/com/roamly/finance/repository/FinanceSettlementRepository.java"));
        assertTrue(repository.contains("ORDER BY settlement_date DESC,id DESC"));
        assertTrue(repository.contains("WHERE id=? AND shop_id=?"));
        assertFalse(repository.contains("roamly_trade"));
        assertFalse(repository.contains("roamly_merchant"));
    }

    @Test
    void settlementGenerationHasGlobalLedgerGuardAndDailySchedule() throws Exception {
        String migration = Files.readString(Path.of(
                "src/main/resources/db/migration/V8__settlement_execution_guard.sql"));
        assertTrue(migration.contains("UNIQUE INDEX `uk_settlement_item_ledger_entry`"));
        assertTrue(migration.contains("(`ledger_entry_id`)"));
        String job = Files.readString(Path.of(
                "src/main/java/com/roamly/finance/job/FinanceSettlementGenerationJob.java"));
        assertTrue(job.contains("@XxlJob(\"financeSettlementGeneration\")"));
        String provisioning = Files.readString(Path.of("../scripts/finance_xxl_job.py"));
        assertTrue(provisioning.contains("SETTLEMENT_SCHEDULE = '0 0 2 * * ? *'"));
        assertTrue(provisioning.contains("'SERIAL_EXECUTION'"));
    }
}
