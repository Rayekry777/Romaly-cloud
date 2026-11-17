package com.roamly.content.controller;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.roamly.content.exception.GlobalExceptionHandler;
import com.roamly.content.dto.PostUpdateDTO;
import com.roamly.content.dto.PostCreateDTO;
import com.roamly.content.service.PostService;
import com.roamly.content.vo.PostDetailVO;
import com.roamly.content.vo.UserVO;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.http.MediaType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class PostControllerTest {
    private final PostService service = org.mockito.Mockito.mock(PostService.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new PostController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @Test
    void deletePreservesNoContentAndStringIdContract() throws Exception {
        mvc.perform(delete("/v1/posts/8")).andExpect(status().isNoContent());
        verify(service).delete(8L);
    }

    @Test
    void deleteRejectsInvalidPostId() throws Exception {
        mvc.perform(delete("/v1/posts/0")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ID"));
    }

    @Test
    void detailPreservesEnvelopeAndStringId() throws Exception {
        when(service.get(9_007_199_254_740_993L)).thenReturn(new PostDetailVO(
                "9007199254740993", new UserVO("7", "作者", ""), null,
                null, "正文", List.of(), false, null,
                LocalDateTime.of(2026, 10, 1, 12, 0), 0, 0,
                false, false, false, false, "HOT"));

        mvc.perform(get("/v1/posts/9007199254740993"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.id").value("9007199254740993"))
                .andExpect(jsonPath("$.data.defaultCommentSort").value("HOT"));
    }

    @Test
    void updatePreservesEnvelopeAndValidatesCompleteReplacement() throws Exception {
        var detail = new PostDetailVO("8", new UserVO("7", "作者", ""), null,
                null, "更新正文", List.of(), false, null,
                LocalDateTime.of(2026, 10, 20, 12, 0), 0, 0,
                false, false, true, true, "HOT");
        when(service.update(org.mockito.ArgumentMatchers.eq(8L), org.mockito.ArgumentMatchers.any(PostUpdateDTO.class)))
                .thenReturn(detail);

        mvc.perform(put("/v1/posts/8").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\" \",\"content\":\"更新正文\",\"mediaIds\":[],\"shopVisit\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value("8"))
                .andExpect(jsonPath("$.data.content").value("更新正文"));

        mvc.perform(put("/v1/posts/8").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\" \",\"shopVisit\":false}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void createPreservesCreatedEnvelopeStringIdAndValidation() throws Exception {
        when(service.create(org.mockito.ArgumentMatchers.any(PostCreateDTO.class)))
                .thenReturn(9_007_199_254_740_993L);

        mvc.perform(post("/v1/posts").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"今天散步\",\"mediaIds\":[],\"shopVisit\":false}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.id").value("9007199254740993"));

        mvc.perform(post("/v1/posts").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\" \",\"shopVisit\":false}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }
}
