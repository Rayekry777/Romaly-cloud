package com.roamly.finance.service;

import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.repository.FinanceExportRepository;
import com.roamly.finance.security.FinanceAdminAuthorityService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;

/** 固定finance三类导出资源、权限、行数门禁和表格安全。 */
class FinanceAdminExportServiceTest {
    private final FinanceAdminAuthorityService admins = mock(FinanceAdminAuthorityService.class);
    private final FinanceExportRepository repository = mock(FinanceExportRepository.class);
    private final FinanceAdminExportService service =
            new FinanceAdminExportService(admins, repository);

    @Test void rejectsUnknownResourceBeforeAuthenticationOrDatabaseAccess() {
        var error = assertThrows(FinanceBusinessException.class,
                () -> service.export("orders"));
        assertEquals("EXPORT_RESOURCE_INVALID", error.code());
        verifyNoInteractions(admins, repository);
    }

    @Test void usesResourcePermissionAndReturnsCompatibleWorkbook() throws Exception {
        when(repository.ledger()).thenReturn(List.of(List.of(
                "91", "31", "71", "REDEMPTION_RECOGNIZED", "CREDIT", "8800",
                "2026-10-27 12:00:00")));

        var file = service.export("ledger-entries");

        verify(admins).current("COMMISSION_MANAGE");
        verify(repository).ledger();
        verify(repository, never()).refunds();
        assertEquals("roamly-ledger-entries.xlsx", file.fileName());
        assertEquals('P', file.content()[0]);
        assertEquals('K', file.content()[1]);
        String sheet = sheet(file.content());
        assertTrue(sheet.contains("门店 ID"));
        assertTrue(sheet.contains("REDEMPTION_RECOGNIZED"));
    }

    @Test void protectsFormulaCellsAndUsesSettlementPermission() throws Exception {
        when(repository.settlements()).thenReturn(List.of(List.of(
                "92", "32", "2026-10-27", "900", "FAILED", "=CMD", "")));

        var file = service.export("settlement");

        verify(admins).current("SETTLEMENT_MANAGE");
        assertEquals("roamly-settlement.xlsx", file.fileName());
        assertTrue(sheet(file.content()).contains("'=CMD"));
    }

    @Test void rejectsMoreThanTenThousandRows() {
        when(repository.refunds()).thenReturn(Collections.nCopies(10_001, List.of()));

        var error = assertThrows(FinanceBusinessException.class,
                () -> service.export("refunds"));

        verify(admins).current("REFUND_MANAGE");
        assertEquals("EXPORT_TOO_LARGE", error.code());
    }

    private String sheet(byte[] workbook) throws Exception {
        try (var zip = new ZipInputStream(new ByteArrayInputStream(workbook))) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                if ("xl/worksheets/sheet1.xml".equals(entry.getName())) {
                    return new String(zip.readAllBytes(), StandardCharsets.UTF_8);
                }
            }
        }
        throw new AssertionError("Workbook sheet missing");
    }
}
