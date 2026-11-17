package com.roamly.content.controller;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.roamly.content.exception.GlobalExceptionHandler;
import com.roamly.content.service.CommentLikeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class CommentLikeControllerTest {
    private final CommentLikeService service = org.mockito.Mockito.mock(CommentLikeService.class);
    private MockMvc mvc;

    @BeforeEach void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new CommentLikeController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @Test void commandsPreserveNoContentContract() throws Exception {
        mvc.perform(put("/v1/comments/8/like")).andExpect(status().isNoContent());
        mvc.perform(delete("/v1/comments/8/like")).andExpect(status().isNoContent());
    }

    @Test void invalidCommentIdUsesStableError() throws Exception {
        mvc.perform(put("/v1/comments/0/like")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ID"));
    }
}
