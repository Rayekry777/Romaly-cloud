package com.roamly.merchant.service;

import com.roamly.merchant.repository.MerchantApplicationExportRepository;
import com.roamly.merchant.security.AdminAuthorityService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.roamly.merchant.exception.BusinessException;
import com.roamly.api.identity.AdminAuthority;
import jakarta.servlet.http.HttpServletRequest;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;

/** 固定申请导出资源、实时权限、行数门禁和表格安全。 */
class MerchantApplicationExportServiceTest {
    private final AdminAuthorityService authority = mock(AdminAuthorityService.class);
    private final MerchantApplicationExportRepository repository =
            mock(MerchantApplicationExportRepository.class);
    private final HttpServletRequest request = mock(HttpServletRequest.class);
    private final MerchantApplicationExportService service =
            new MerchantApplicationExportService(authority, repository);

    @Test void rejectsUnknownResourceBeforeAuthenticationOrDatabaseAccess() {
        var error = assertThrows(BusinessException.class,
                () -> service.export("orders", request));
        assertEquals("EXPORT_RESOURCE_INVALID", error.code());
        verifyNoInteractions(authority, repository, request);
    }

    @Test void exportsAliasWithAuthorityAndFormulaProtection() throws Exception {
        var admin = new AdminAuthority("91", "MERCHANT_REVIEWER",
                List.of("MERCHANT_APPLICATION_REVIEW"));
        when(authority.authorize(request, "MERCHANT_APPLICATION_REVIEW")).thenReturn(admin);
        when(repository.exportRows()).thenReturn(List.of(List.of(
                "81", "71", "PENDING", "=DANGEROUS", "330100",
                "2026-10-27 16:00:00", "")));

        var file = service.export("applications", request);

        verify(authority).authorize(request, "MERCHANT_APPLICATION_REVIEW");
        assertEquals("roamly-applications.xlsx", file.fileName());
        String sheet = sheet(file.content());
        assertTrue(sheet.contains("merchantAccountId"));
        assertTrue(sheet.contains("'=DANGEROUS"));
    }

    @Test void reusesInterceptorAuthorityWithoutSecondIdentityCall() {
        var admin = new AdminAuthority("91", "MERCHANT_REVIEWER",
                List.of("MERCHANT_APPLICATION_REVIEW"));
        when(request.getAttribute(AdminAuthorityService.ATTRIBUTE)).thenReturn(admin);
        when(repository.exportRows()).thenReturn(List.of());

        service.export("merchant-applications", request);

        verifyNoInteractions(authority);
        verify(repository).exportRows();
    }

    @Test void rejectsAdministratorWithoutReviewPermission() {
        when(authority.authorize(request, "MERCHANT_APPLICATION_REVIEW")).thenReturn(
                new AdminAuthority("91", "FINANCE", List.of("DASHBOARD_READ")));

        var error = assertThrows(BusinessException.class,
                () -> service.export("merchant_applications", request));

        assertEquals("ADMIN_FORBIDDEN", error.code());
        verifyNoInteractions(repository);
    }

    @Test void rejectsMissingAuthorityWithoutReadingApplications() {
        when(authority.authorize(request, "MERCHANT_APPLICATION_REVIEW")).thenReturn(null);

        var error = assertThrows(BusinessException.class,
                () -> service.export("applications", request));

        assertEquals("ADMIN_FORBIDDEN", error.code());
        verifyNoInteractions(repository);
    }

    @Test void rejectsMoreThanTenThousandRows() {
        when(authority.authorize(request, "MERCHANT_APPLICATION_REVIEW")).thenReturn(
                new AdminAuthority("91", "MERCHANT_REVIEWER",
                        List.of("MERCHANT_APPLICATION_REVIEW")));
        when(repository.exportRows()).thenReturn(Collections.nCopies(10_001, List.of()));

        var error = assertThrows(BusinessException.class,
                () -> service.export("merchant_applications", request));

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
