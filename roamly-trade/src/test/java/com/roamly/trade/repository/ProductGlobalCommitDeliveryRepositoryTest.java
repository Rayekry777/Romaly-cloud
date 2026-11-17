package com.roamly.trade.repository;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** Guards the database-time lease and committed-event recovery SQL. */
class ProductGlobalCommitDeliveryRepositoryTest {
    @Test
    void usesDatabaseClockFencedClaimsAndOnlyReviewedProductBranchEvents() throws Exception {
        String source = Files.readString(Path.of("src/main/java/com/roamly/trade/repository/"
                + "ProductGlobalCommitDeliveryRepository.java"));

        assertTrue(source.contains("'OrderCreated','OrderClosed','PaymentSucceeded'"));
        assertTrue(source.contains("global_outcome='COMMITTED'"));
        assertTrue(source.contains("CURRENT_TIMESTAMP(6)"));
        assertTrue(source.contains("registerInGlobalBranch"));
        assertTrue(source.contains("VALUES (?,?,'PENDING',CURRENT_TIMESTAMP(6))"));
        assertTrue(source.contains("FOR UPDATE SKIP LOCKED"));
        assertTrue(source.contains("delivery_state='PROCESSING' AND lease_token=?"));
        assertTrue(!source.contains("Finished") && !source.contains("global_table"));
    }
}
