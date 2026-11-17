package com.roamly.content.service;

import com.roamly.content.result.PageResult;
import com.roamly.content.vo.UserVO;

/** Maintains post-like facts and their transactionally aligned redundant counts. */
public interface PostLikeService {
    /** Idempotently likes one visible post for the current consumer. */
    void like(Long postId);

    /** Idempotently removes the current consumer's like from one visible post. */
    void unlike(Long postId);

    /** Lists liker summaries in the original ascending fact order. */
    PageResult<UserVO> list(Long postId, int page, int size);
}
