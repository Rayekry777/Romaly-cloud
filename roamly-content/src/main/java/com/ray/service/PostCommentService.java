package com.ray.service;

import com.ray.result.CursorPageResult;
import com.ray.vo.CommentThreadVO;
import com.ray.vo.CommentVO;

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
}
