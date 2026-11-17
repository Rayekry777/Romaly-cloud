package com.roamly.content.service;

import com.roamly.content.vo.UserVO;
import java.util.List;

/** Maintains content-owned consumer follow facts. */
public interface FollowService {
    void follow(Long targetUserId);
    void unfollow(Long targetUserId);
    boolean isFollowing(Long targetUserId);
    List<UserVO> listCommonFollowing(Long otherUserId);
}
