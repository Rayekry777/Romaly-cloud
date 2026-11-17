package com.roamly.platform.service.impl;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.roamly.api.platform.AuditAppendCommand;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;

/** 限制support只能追加已迁移的管理员客服审计事实。 */
class SupportAuditActionPolicyTest {
    @Test
    void allowsOnlyAdministratorCustomerServiceActions() {
        assertTrue(AuditAppendServiceImpl.supportActionAllowed(command(
                "ADMIN", "CUSTOMER_SERVICE_TICKET_CLAIMED", "CUSTOMER_SERVICE_TICKET")));
        assertTrue(AuditAppendServiceImpl.supportActionAllowed(command(
                "ADMIN", "CUSTOMER_SERVICE_REPLY_CREATED", "CUSTOMER_SERVICE_TICKET")));
        assertTrue(AuditAppendServiceImpl.supportActionAllowed(command(
                "ADMIN", "CUSTOMER_SERVICE_INTERNAL_NOTE_CREATED", "CUSTOMER_SERVICE_TICKET")));
        assertTrue(AuditAppendServiceImpl.supportActionAllowed(command(
                "ADMIN", "CUSTOMER_SERVICE_STATUS_CHANGED", "CUSTOMER_SERVICE_TICKET")));
        assertTrue(AuditAppendServiceImpl.supportActionAllowed(command(
                "ADMIN", "CUSTOMER_SERVICE_TICKET_TRANSFERRED", "CUSTOMER_SERVICE_TICKET")));
        assertTrue(AuditAppendServiceImpl.supportActionAllowed(command(
                "ADMIN", "CUSTOMER_SERVICE_TAGS_REPLACED", "CUSTOMER_SERVICE_TICKET")));
        assertTrue(AuditAppendServiceImpl.supportActionAllowed(command(
                "ADMIN", "CUSTOMER_SERVICE_QUICK_REPLY_CREATED",
                "CUSTOMER_SERVICE_QUICK_REPLY")));
        assertTrue(AuditAppendServiceImpl.supportActionAllowed(command(
                "ADMIN", "CUSTOMER_SERVICE_QUICK_REPLY_DELETED",
                "CUSTOMER_SERVICE_QUICK_REPLY")));
        assertFalse(AuditAppendServiceImpl.supportActionAllowed(command(
                "MERCHANT", "CUSTOMER_SERVICE_REPLY_CREATED", "CUSTOMER_SERVICE_TICKET")));
        assertFalse(AuditAppendServiceImpl.supportActionAllowed(command(
                "ADMIN", "CUSTOMER_SERVICE_REPLY_CREATED", "VOUCHER_PRODUCT")));
        assertFalse(AuditAppendServiceImpl.supportActionAllowed(command(
                "ADMIN", "CUSTOMER_SERVICE_QUICK_REPLY_CREATED", "CUSTOMER_SERVICE_TICKET")));
        assertFalse(AuditAppendServiceImpl.supportActionAllowed(command(
                "ADMIN", "CUSTOMER_SERVICE_TAGS_REPLACED",
                "CUSTOMER_SERVICE_QUICK_REPLY")));
    }

    @Test
    void quickReplyObjectPassesSharedAuditCommandValidation() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            assertTrue(validator.validate(command(
                    "ADMIN", "CUSTOMER_SERVICE_QUICK_REPLY_CREATED",
                    "CUSTOMER_SERVICE_QUICK_REPLY")).isEmpty());
            assertFalse(validator.validate(command(
                    "ADMIN", "CUSTOMER_SERVICE_QUICK_REPLY_CREATED",
                    "CUSTOMER_SERVICE_UNKNOWN")).isEmpty());
        }
    }

    private AuditAppendCommand command(String actor, String action, String object) {
        return new AuditAppendCommand(actor, "7", action, object, "31",
                "SUCCEEDED", null, "support-audit-test");
    }
}
