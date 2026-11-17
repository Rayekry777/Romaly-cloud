package com.roamly.content.controller;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.roamly.content.result.CursorPageResult;
import com.roamly.content.service.PostFeedService;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ShopPostControllerTest {
    private PostFeedService feeds;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        feeds = mock(PostFeedService.class);
        mvc = MockMvcBuilders.standaloneSetup(new ShopPostController(feeds)).build();
    }

    @Test
    void forwardsStringShopIdAndCursorParameters() throws Exception {
        when(feeds.listShopPosts(4L, 1760000000000L, 2, 10))
                .thenReturn(new CursorPageResult<>(List.of(), 0, 0, false));

        mvc.perform(get("/v1/shops/4/posts").param("cursor", "1760000000000").param("offset", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items").isArray());

        verify(feeds).listShopPosts(4L, 1760000000000L, 2, 10);
    }
}
