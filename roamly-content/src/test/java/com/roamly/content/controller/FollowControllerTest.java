package com.roamly.content.controller;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.roamly.content.exception.GlobalExceptionHandler;
import com.roamly.content.service.FollowService;
import com.roamly.content.vo.UserVO;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class FollowControllerTest {
    private final FollowService service = org.mockito.Mockito.mock(FollowService.class);
    private MockMvc mvc;

    @BeforeEach void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new FollowController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @Test void commandsAndStatusPreserveTheMonolithResponses() throws Exception {
        when(service.isFollowing(8L)).thenReturn(true);
        mvc.perform(put("/v1/users/me/following/8")).andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data").doesNotExist());
        mvc.perform(get("/v1/users/me/following/8")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.following").value(true));
        mvc.perform(delete("/v1/users/me/following/8")).andExpect(status().isNoContent());
    }

    @Test void commonFollowingReturnsStringIdsAndRejectsInvalidIds() throws Exception {
        when(service.listCommonFollowing(9L)).thenReturn(List.of(new UserVO("11", "旅人", null)));
        mvc.perform(get("/v1/users/9/common-following")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].id").value("11"));
        mvc.perform(get("/v1/users/0/common-following")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ID"));
    }
}
