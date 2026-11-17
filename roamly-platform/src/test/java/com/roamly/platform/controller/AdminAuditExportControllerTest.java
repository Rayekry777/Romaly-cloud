package com.roamly.platform.controller;

import com.roamly.platform.exception.GlobalExceptionHandler;
import com.roamly.platform.service.AdminAuditExportService;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 固定审计导出的二进制HTTP响应契约。 */
class AdminAuditExportControllerTest {
    @Test void returnsXlsxWithAliasAttachmentName() throws Exception {
        var service = mock(AdminAuditExportService.class);
        when(service.export(eq("audit_logs"), any()))
                .thenReturn(new AdminAuditExportService.ExportFile(
                        "roamly-audit_logs.xlsx", new byte[]{1, 2}));
        var mvc = MockMvcBuilders.standaloneSetup(new AdminAuditExportController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();

        mvc.perform(post("/v1/admin/audit_logs/export"))
                .andExpect(status().isOk())
                .andExpect(content().contentType(
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=roamly-audit_logs.xlsx"))
                .andExpect(content().bytes(new byte[]{1, 2}));
    }
}
