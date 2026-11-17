package com.roamly.finance.controller;

import com.roamly.finance.exception.FinanceExceptionHandler;
import com.roamly.finance.service.FinanceAdminExportService;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 固定管理端导出二进制响应契约。 */
class FinanceExportControllerTest {
    @Test void returnsXlsxWithStableAttachmentName() throws Exception {
        var service = mock(FinanceAdminExportService.class);
        when(service.export("ledger")).thenReturn(
                new FinanceAdminExportService.ExportFile("roamly-ledger.xlsx", new byte[]{1, 2}));
        MockMvc mvc = mvc(service);

        mvc.perform(post("/v1/admin/ledger/export"))
                .andExpect(status().isOk())
                .andExpect(content().contentType(
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=roamly-ledger.xlsx"))
                .andExpect(content().bytes(new byte[]{1, 2}));
    }

    private MockMvc mvc(FinanceAdminExportService service) {
        return MockMvcBuilders.standaloneSetup(new FinanceExportController(service))
                .setControllerAdvice(new FinanceExceptionHandler()).build();
    }
}
