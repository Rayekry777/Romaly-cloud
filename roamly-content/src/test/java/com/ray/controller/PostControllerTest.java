package com.ray.controller;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ray.handler.GlobalExceptionHandler;
import com.ray.service.PostService;
import com.ray.vo.PostDetailVO;
import com.ray.vo.UserVO;
import java.time.LocalDateTime;
import java.util.List;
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
}
