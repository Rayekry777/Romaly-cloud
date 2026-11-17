package com.roamly.content.service;

import com.roamly.content.result.CursorPageResult;
import com.roamly.content.vo.CommentThreadVO;
import com.roamly.content.vo.CommentVO;
import com.roamly.content.vo.HighlightCommentVO;
import java.util.List;
import java.util.Map;

/** Provides root comments, replies and author-owned logical deletion. */
public interface PostCommentService {
    /** Lists root discussion threads using the stable HOT or LATEST cursor contract. */
    CursorPageResult<CommentThreadVO> listThreads(Long postId, String sort, Long cursor, int offset, int size);

    /** Creates one root comment and increments the post count atomically. */
    CommentVO createRoot(Long postId, String content);

    /** Lists visible replies in ascending creation order. */
    CursorPageResult<CommentVO> listReplies(Long commentId, Long cursor, int offset, int size);

    /** Creates one reply and updates the root and post counters atomically. */
    CommentVO createReply(Long commentId, String content);

    /** Logically deletes a comment owned by the current consumer. */
    void delete(Long commentId);

    /** 批量返回每条动态满足门槛且排序最高的根评论摘要。 */
    Map<Long, HighlightCommentVO> findHighlights(List<Long> postIds);
}
