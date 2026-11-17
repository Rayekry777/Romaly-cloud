package com.roamly.platform.service.impl;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.roamly.api.platform.AuditAppendCommand;
import org.junit.jupiter.api.Test;

class ProductAuditActionPolicyTest {
    @Test
    void separatesMerchantAndAdministratorProductActions() {
        assertTrue(AuditAppendServiceImpl.productActionAllowed(command(
                "MERCHANT", "MERCHANT_VOUCHER_SUBMITTED", "VOUCHER_PRODUCT")));
        assertTrue(AuditAppendServiceImpl.productActionAllowed(command(
                "MERCHANT", "MERCHANT_VOUCHER_OFF_SALE", "VOUCHER_PRODUCT")));
        assertTrue(AuditAppendServiceImpl.productActionAllowed(command(
                "MERCHANT", "MERCHANT_VOUCHER_DRAFT_DELETED", "VOUCHER_PRODUCT")));
        assertTrue(AuditAppendServiceImpl.productActionAllowed(command(
                "MERCHANT", "MERCHANT_VOUCHER_DRAFT_COPIED", "VOUCHER_PRODUCT")));
        assertTrue(AuditAppendServiceImpl.productActionAllowed(command(
                "ADMIN", "VOUCHER_PLATFORM_SUBSIDY_UPDATED", "VOUCHER_PRODUCT")));
        assertTrue(AuditAppendServiceImpl.productActionAllowed(command(
                "ADMIN", "VOUCHER_APPROVED", "VOUCHER_PRODUCT")));
        assertTrue(AuditAppendServiceImpl.productActionAllowed(command(
                "ADMIN", "VOUCHER_REJECTED", "VOUCHER_PRODUCT")));
        assertFalse(AuditAppendServiceImpl.productActionAllowed(command(
                "MERCHANT", "VOUCHER_PLATFORM_SUBSIDY_UPDATED", "VOUCHER_PRODUCT")));
        assertFalse(AuditAppendServiceImpl.productActionAllowed(command(
                "ADMIN", "MERCHANT_VOUCHER_SUBMITTED", "VOUCHER_PRODUCT")));
        assertFalse(AuditAppendServiceImpl.productActionAllowed(command(
                "ADMIN", "MERCHANT_VOUCHER_OFF_SALE", "VOUCHER_PRODUCT")));
        assertFalse(AuditAppendServiceImpl.productActionAllowed(command(
                "ADMIN", "MERCHANT_VOUCHER_DRAFT_DELETED", "VOUCHER_PRODUCT")));
        assertFalse(AuditAppendServiceImpl.productActionAllowed(command(
                "ADMIN", "VOUCHER_PLATFORM_SUBSIDY_UPDATED", "SHOP")));
    }

    private AuditAppendCommand command(String actorType, String action, String objectType) {
        return new AuditAppendCommand(actorType, "7", action, objectType, "31",
                "SUCCEEDED", null, "request-product-audit");
    }
}
