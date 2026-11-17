package com.roamly.merchant.controller;

import com.roamly.merchant.service.MerchantApplicationExportService;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 固定入驻申请导出的二进制HTTP响应契约。 */
class MerchantApplicationExportControllerTest {
    @Test void returnsAliasFilenameAndWorkbookBytes() throws Exception {
        var service = mock(MerchantApplicationExportService.class);
        byte[] workbook = {1, 2, 3};
        when(service.export(org.mockito.ArgumentMatchers.eq("applications"),
                org.mockito.ArgumentMatchers.any())).thenReturn(
                new MerchantApplicationExportService.ExportFile(
                        "roamly-applications.xlsx", workbook));
        var mvc = MockMvcBuilders.standaloneSetup(
                new MerchantApplicationExportController(service)).build();

        mvc.perform(post("/v1/admin/applications/export"))
                .andExpect(status().isOk())
                .andExpect(content().contentType(
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .andExpect(content().bytes(workbook))
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=roamly-applications.xlsx"));
    }
}
