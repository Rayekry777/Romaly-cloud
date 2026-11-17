package com.roamly.platform.service.impl;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.roamly.api.platform.AuditAppendCommand;
import org.junit.jupiter.api.Test;

class TradeAuditActionPolicyTest {
    @Test
    void allowsOnlyMerchantRedemptionNoteAudit() {
        assertTrue(AuditAppendServiceImpl.tradeActionAllowed(command(
                "MERCHANT", "REDEMPTION_NOTE_UPDATED", "VOUCHER_REDEMPTION")));
        assertFalse(AuditAppendServiceImpl.tradeActionAllowed(command(
                "ADMIN", "REDEMPTION_NOTE_UPDATED", "VOUCHER_REDEMPTION")));
        assertFalse(AuditAppendServiceImpl.tradeActionAllowed(command(
                "MERCHANT", "REDEMPTION_REVERSED", "VOUCHER_REDEMPTION")));
        assertFalse(AuditAppendServiceImpl.tradeActionAllowed(command(
                "MERCHANT", "REDEMPTION_NOTE_UPDATED", "USER_VOUCHER")));
    }

    private static AuditAppendCommand command(String actorType, String action, String objectType) {
        return new AuditAppendCommand(actorType, "7", action, objectType,
                "91", "SUCCEEDED", null, "trace-trade");
    }
}
