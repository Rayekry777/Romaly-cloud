package com.roamly.content.controller;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.roamly.content.exception.GlobalExceptionHandler;
import com.roamly.content.result.PageResult;
import com.roamly.content.service.PostLikeService;
import com.roamly.content.vo.UserVO;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class PostLikeControllerTest {
    private final PostLikeService service = org.mockito.Mockito.mock(PostLikeService.class);
    private MockMvc mvc;

    @BeforeEach void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new PostLikeController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @Test void commandsPreserveNoContentAndValidateIds() throws Exception {
        mvc.perform(put("/v1/posts/8/like")).andExpect(status().isNoContent());
        mvc.perform(delete("/v1/posts/8/like")).andExpect(status().isNoContent());
        mvc.perform(put("/v1/posts/0/like")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ID"));
    }

    @Test void listPreservesPageEnvelopeStringIdsAndBounds() throws Exception {
        when(service.list(8L, 2, 5)).thenReturn(new PageResult<>(
                List.of(new UserVO("11", "旅人", null)), 2, 5, 6));
        mvc.perform(get("/v1/posts/8/likes?page=2&size=5")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].id").value("11"))
                .andExpect(jsonPath("$.data.page").value(2))
                .andExpect(jsonPath("$.data.total").value(6));
        mvc.perform(get("/v1/posts/8/likes?page=0")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(get("/v1/posts/8/likes?size=101")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }
}
