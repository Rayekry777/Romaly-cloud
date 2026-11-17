package com.roamly.identity.service;

import com.roamly.identity.repository.IdentityAvatarChangeStore;
import com.roamly.identity.security.IdentityAvatarMediaAuthority;

import com.roamly.identity.dto.AvatarUpdateDTO;
import com.roamly.identity.security.CurrentUserProvider;
import com.roamly.identity.vo.CurrentUserProfileVO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/** 编排消费者头像持久意图、本地提交与媒体确认，不持锁跨HTTP。 */
@Slf4j @Service
public class IdentityAvatarService {
    private final CurrentUserProvider current;
    private final UserProfileService profiles;
    private final IdentityAvatarChangeStore changes;
    private final IdentityAvatarMediaAuthority media;
    public IdentityAvatarService(CurrentUserProvider current,UserProfileService profiles,IdentityAvatarChangeStore changes,IdentityAvatarMediaAuthority media) {
        this.current=current;this.profiles=profiles;this.changes=changes;this.media=media;
    }
    /** 只有本地用户与platform绑定均确认后返回；新公开重复提交仍按临时媒体校验。 */
    public CurrentUserProfileVO update(AvatarUpdateDTO request) {
        var change=changes.begin(current.requireUserId(),request.mediaId());
        try {
            var prepared=media.prepare(change);
            change=changes.commitLocal(change,prepared.storagePath());
            media.commit(change);
            // active意图尚未释放，下一头像请求不能抢先改变本次成功响应中的icon。
            var result=profiles.currentProfile();
            changes.finish(change,true);
            return result;
        } catch(RuntimeException failure) {
            cancelIfUncommitted(change);
            try { changes.retrySoon(change); }
            catch(RuntimeException unavailable) { log.warn("[消费者头像] 恢复租约释放失败，operationId={}",change.operationId()); }
            throw failure;
        }
    }
    private void cancelIfUncommitted(IdentityAvatarChangeStore.Change change) {
        try {
            var pending=changes.abort(change);
            if(pending.isPresent()) { media.rollback(pending.get());changes.finish(pending.get(),false); }
        } catch(RuntimeException retained) { log.warn("[消费者头像] 未完成操作保留恢复，operationId={}",change.operationId()); }
    }
}
