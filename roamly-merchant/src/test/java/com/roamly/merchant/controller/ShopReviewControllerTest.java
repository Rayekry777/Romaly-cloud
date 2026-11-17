package com.roamly.merchant.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.roamly.merchant.exception.GlobalExceptionHandler;
import com.roamly.merchant.result.PageResult;
import com.roamly.merchant.service.ShopReviewService;
import com.roamly.merchant.vo.ShopReviewVO;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 固定点评公开路径、校验状态和字符串ID响应。 */
class ShopReviewControllerTest {
    private final ShopReviewService service = org.mockito.Mockito.mock(ShopReviewService.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        org.mockito.Mockito.reset(service);
        mvc = MockMvcBuilders.standaloneSetup(new ShopReviewController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @Test
    void listRejectsInvalidIdentifier() throws Exception {
        mvc.perform(get("/v1/shops/not-id/reviews"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_ID"));
    }

    @Test
    void createTrimsContentAndReturnsCreatedWithStringIds() throws Exception {
        var value = new ShopReviewVO("9007199254740993", "4", null, 5, "很好", List.of(), true,
                true, "NORMAL", LocalDateTime.now(), LocalDateTime.now());
        when(service.create(eq(4L), any())).thenReturn(value);
        mvc.perform(post("/v1/shops/4/reviews").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"score\":5,\"content\":\"  很好  \",\"mediaIds\":[]}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.id").value("9007199254740993"))
                .andExpect(jsonPath("$.data.content").value("很好"));
    }

    @Test
    void createRejectsInvalidScoreAndBlankContent() throws Exception {
        mvc.perform(post("/v1/shops/4/reviews").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"score\":6,\"content\":\"   \"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void deleteKeepsNoContentContract() throws Exception {
        mvc.perform(delete("/v1/shops/4/reviews/me")).andExpect(status().isNoContent());
        verify(service).delete(4L);
    }
}
