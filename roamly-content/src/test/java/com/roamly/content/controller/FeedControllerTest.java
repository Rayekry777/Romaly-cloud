package com.roamly.content.controller;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.roamly.content.service.PostFeedService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class FeedControllerTest {
    private PostFeedService feeds;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        feeds = mock(PostFeedService.class);
        mvc = MockMvcBuilders.standaloneSetup(new FeedController(feeds)).build();
    }

    @Test
    void recommendedRequiresCity() throws Exception {
        mvc.perform(get("/v1/feeds/recommended"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void recommendedDelegatesLocationAndOpaqueCursor() throws Exception {
        mvc.perform(get("/v1/feeds/recommended")
                        .param("cityCode", "330100")
                        .param("longitude", "101.749746")
                        .param("latitude", "36.742782")
                        .param("cursor", "123456")
                        .param("offset", "2")
                        .param("size", "10"))
                .andExpect(status().isOk());

        verify(feeds).listRecommendedFeed(
                "330100", 101.749746, 36.742782, 123456L, 2, 10);
    }

    @Test
    void followingDelegatesOpaqueCursor() throws Exception {
        mvc.perform(get("/v1/feeds/following")
                        .param("cursor", "1760000000000")
                        .param("offset", "2")
                        .param("size", "10"))
                .andExpect(status().isOk());

        verify(feeds).listFollowingFeed(1_760_000_000_000L, 2, 10);
    }
}
