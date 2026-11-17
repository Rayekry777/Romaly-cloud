package com.roamly.trade.service;

import com.roamly.trade.repository.TradeExportRepository;
import com.roamly.trade.security.TradeAdminAuthorityService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.roamly.trade.exception.BusinessException;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;

/** 固定交易导出资源、实时权限、行数门禁和表格安全。 */
class TradeExportServiceTest {
    private final TradeAdminAuthorityService authority = mock(TradeAdminAuthorityService.class);
    private final TradeExportRepository repository = mock(TradeExportRepository.class);
    private final TradeExportService service = new TradeExportService(authority, repository);

    @Test void rejectsUnknownResourceBeforeAuthenticationOrDatabaseAccess() {
        var error = assertThrows(BusinessException.class, () -> service.export("refunds"));
        assertEquals("EXPORT_RESOURCE_INVALID", error.code());
        verifyNoInteractions(authority, repository);
    }

    @Test void exportsOrderWithPermissionAndFormulaProtection() throws Exception {
        when(repository.orders()).thenReturn(List.of(List.of(
                "81", "71", "61", "51", "=DANGEROUS", "2", "8800",
                "PAID", "2026-10-27T10:00", "2026-10-27T10:01")));

        var file = service.export("orders");

        verify(authority).current();
        assertEquals("roamly-orders.xlsx", file.fileName());
        String sheet = sheet(file.content());
        assertTrue(sheet.contains("创建时间"));
        assertTrue(sheet.contains("'=DANGEROUS"));
    }

    @Test void exportsRedemptionWithExpectedHeaders() throws Exception {
        when(repository.redemptions()).thenReturn(List.of(List.of(
                "91", "81", "61", "41", "1", "REVERSED",
                "2026-10-27T11:00", "2026-10-27T11:01", "test")));

        String sheet = sheet(service.export("redemptions").content());

        assertTrue(sheet.contains("merchantAccountId"));
        assertTrue(sheet.contains("reversalReason"));
        verify(authority).current();
    }

    @Test void rejectsMoreThanTenThousandRows() {
        when(repository.orders()).thenReturn(Collections.nCopies(10_001, List.of()));
        var error = assertThrows(BusinessException.class, () -> service.export("orders"));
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
