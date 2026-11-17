package com.roamly.content.controller;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.roamly.content.exception.GlobalExceptionHandler;
import com.roamly.content.result.CursorPageResult;
import com.roamly.content.service.PostCommentService;
import com.roamly.content.vo.CommentThreadVO;
import com.roamly.content.vo.CommentVO;
import com.roamly.content.vo.UserVO;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class PostCommentControllerTest {
    private final PostCommentService service = org.mockito.Mockito.mock(PostCommentService.class);
    private MockMvc mvc;

    @BeforeEach void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new PostCommentController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @Test void listsThreadsAndRepliesWithTheStableCursorEnvelope() throws Exception {
        CommentVO comment = comment("11", "内容");
        when(service.listThreads(9L, "HOT", null, 0, 10)).thenReturn(new CursorPageResult<>(
                List.of(new CommentThreadVO(comment, List.of(), 0, false, 0, 0)), 88, 1, true));
        when(service.listReplies(11L, 88L, 1, 20)).thenReturn(
                new CursorPageResult<>(List.of(comment), 99, 1, false));

        mvc.perform(get("/v1/posts/9/comments"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].root.id").value("11"))
                .andExpect(jsonPath("$.data.nextCursor").value(88))
                .andExpect(jsonPath("$.data.hasMore").value(true));
        mvc.perform(get("/v1/comments/11/replies?cursor=88&offset=1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].id").value("11"))
                .andExpect(jsonPath("$.data.nextCursor").value(99));
    }

    @Test void createsRootAndReplyWithCreatedStatus() throws Exception {
        when(service.createRoot(9L, "评论")).thenReturn(comment("11", "评论"));
        when(service.createReply(11L, "回复")).thenReturn(comment("12", "回复"));

        mvc.perform(post("/v1/posts/9/comments").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"评论\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.id").value("11"));
        mvc.perform(post("/v1/comments/11/replies").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"回复\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.id").value("12"));
    }

    @Test void rejectsInvalidBodiesIdsAndPageBounds() throws Exception {
        mvc.perform(post("/v1/posts/9/comments").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"   \"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(post("/v1/comments/11/replies").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"" + "a".repeat(1001) + "\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(get("/v1/posts/0/comments"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_ID"));
        mvc.perform(get("/v1/posts/9/comments?size=21"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(get("/v1/comments/11/replies?offset=1001"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test void deletesWithNoContent() throws Exception {
        mvc.perform(delete("/v1/comments/11")).andExpect(status().isNoContent());
        verify(service).delete(11L);
    }

    private CommentVO comment(String id, String content) {
        return new CommentVO(id, id, new UserVO("7", "旅人", null), null, content,
                false, false, 0, false, true, LocalDateTime.parse("2026-10-19T10:00:00"));
    }
}
