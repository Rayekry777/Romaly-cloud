package com.roamly.product.controller;

import com.roamly.product.service.ProductExportService;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 固定商品导出的二进制HTTP响应契约。 */
class ProductExportControllerTest {
    @Test void returnsAliasFilenameAndWorkbookBytes() throws Exception {
        var service = mock(ProductExportService.class);
        byte[] workbook = {1, 2, 3};
        when(service.export("vouchers")).thenReturn(
                new ProductExportService.ExportFile("roamly-vouchers.xlsx", workbook));
        var mvc = MockMvcBuilders.standaloneSetup(new ProductExportController(service)).build();

        mvc.perform(post("/v1/admin/vouchers/export"))
                .andExpect(status().isOk())
                .andExpect(content().contentType(
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .andExpect(content().bytes(workbook))
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=roamly-vouchers.xlsx"));
    }
}
