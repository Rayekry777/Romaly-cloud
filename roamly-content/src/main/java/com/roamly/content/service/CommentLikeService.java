package com.roamly.content.service;

/** Maintains comment-like facts and their aligned redundant counts. */
public interface CommentLikeService {
    /** Idempotently likes one normal comment for the current consumer. */
    void like(Long commentId);

    /** Idempotently removes the current consumer's like from one normal comment. */
    void unlike(Long commentId);
}
