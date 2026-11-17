package com.roamly.product.service;

import com.roamly.product.repository.ProductExportRepository;
import com.roamly.product.security.ProductAdminAuthorityService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.roamly.product.exception.BusinessException;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;

/** 固定商品导出资源、实时权限、行数门禁和表格安全。 */
class ProductExportServiceTest {
    private final ProductAdminAuthorityService authority = mock(ProductAdminAuthorityService.class);
    private final ProductExportRepository repository = mock(ProductExportRepository.class);
    private final ProductExportService service = new ProductExportService(authority, repository);

    @Test void rejectsUnknownResourceBeforeAuthenticationOrDatabaseAccess() {
        var error = assertThrows(BusinessException.class, () -> service.export("orders"));
        assertEquals("EXPORT_RESOURCE_INVALID", error.code());
        verifyNoInteractions(authority, repository);
    }

    @Test void exportsAliasWithPermissionAndFormulaProtection() throws Exception {
        when(repository.exportRows()).thenReturn(List.of(List.of(
                "81", "71", "PACKAGE", "=DANGEROUS", "8800", "10", "8",
                "2", "APPROVED", "ON_SALE")));

        var file = service.export("voucher-products");

        verify(authority).current();
        assertEquals("roamly-voucher-products.xlsx", file.fileName());
        String sheet = sheet(file.content());
        assertTrue(sheet.contains("门店 ID"));
        assertTrue(sheet.contains("'=DANGEROUS"));
    }

    @Test void rejectsMoreThanTenThousandRows() {
        when(repository.exportRows()).thenReturn(Collections.nCopies(10_001, List.of()));
        var error = assertThrows(BusinessException.class,
                () -> service.export("voucher_products"));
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
