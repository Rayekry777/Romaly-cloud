package com.ray.controller;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ray.handler.GlobalExceptionHandler;
import com.ray.service.ContentSectionService;
import com.ray.vo.SectionDetailVO;
import com.ray.vo.SectionVO;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ContentSectionControllerTest {
    private final ContentSectionService service = org.mockito.Mockito.mock(ContentSectionService.class);
    private MockMvc mvc;
    @BeforeEach void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new ContentSectionController(service), new SectionFollowController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @Test void listAndDetailPreserveEnvelopeAndStringIds() throws Exception {
        when(service.listEnabledSections(false)).thenReturn(List.of(
                new SectionVO("1", "ROAM_DAILY", "漫游日常", null, false, false)));
        when(service.getEnabledSection(1L)).thenReturn(new SectionDetailVO(
                "1", "ROAM_DAILY", "漫游日常", null, false, false, "记录日常生活与城市漫游", null));
        mvc.perform(get("/v1/sections")).andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data[0].id").value("1"))
                .andExpect(jsonPath("$.data[0].followedByMe").value(false));
        mvc.perform(get("/v1/sections/1")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.description").value("记录日常生活与城市漫游"));
    }

    @Test void rejectsNonPositiveStringId() throws Exception {
        mvc.perform(get("/v1/sections/0")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ID"));
    }

    @Test void followCommandsPreserveNoContentContract() throws Exception {
        mvc.perform(put("/v1/users/me/section-follows/1")).andExpect(status().isNoContent());
        mvc.perform(delete("/v1/users/me/section-follows/1")).andExpect(status().isNoContent());
    }
}
