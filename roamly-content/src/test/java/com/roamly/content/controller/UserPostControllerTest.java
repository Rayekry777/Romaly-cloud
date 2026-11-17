package com.roamly.content.controller;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.roamly.content.result.PageResult;
import com.roamly.content.service.PostFeedService;
import com.roamly.content.vo.PostCardVO;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class UserPostControllerTest {
    private PostFeedService feeds;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        feeds = mock(PostFeedService.class);
        mvc = MockMvcBuilders.standaloneSetup(new UserPostController(feeds)).build();
    }

    @Test
    void returnsUserPageAndStringPostId() throws Exception {
        PostCardVO card = mock(PostCardVO.class);
        when(card.id()).thenReturn("9007199254740993");
        when(feeds.listUserPosts(7L, 2, 5)).thenReturn(new PageResult<>(List.of(card), 2, 5, 6));

        mvc.perform(get("/v1/users/7/posts?page=2&size=5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].id").value("9007199254740993"))
                .andExpect(jsonPath("$.data.total").value(6));

        verify(feeds).listUserPosts(7L, 2, 5);
    }

}
