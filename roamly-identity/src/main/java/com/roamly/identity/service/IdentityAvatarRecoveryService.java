package com.roamly.identity.service;

import com.roamly.identity.repository.IdentityAvatarChangeStore;
import com.roamly.identity.security.IdentityAvatarMediaAuthority;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/** 领取到期头像意图：未提交只取消，已提交只确认，固定操作幂等恢复。 */
@Slf4j @Service
public class IdentityAvatarRecoveryService {
    private final IdentityAvatarChangeStore changes;
    private final IdentityAvatarMediaAuthority media;
    public IdentityAvatarRecoveryService(IdentityAvatarChangeStore changes,IdentityAvatarMediaAuthority media) { this.changes=changes;this.media=media; }
    /** 一次最多100候选，记录有限计数供调度中心判定重试。 */
    public RecoveryResult recoverBatch() {
        int processed=0,completed=0,retained=0;
        for(String id:changes.recoveryCandidates()) {
            var claimed=changes.claim(id);
            if(claimed.isEmpty()) continue;
            var change=claimed.get();processed++;
            try {
                if("LOCAL_COMMITTED".equals(change.stage())) { media.commit(change);changes.finish(change,true); }
                else if("ABORTING".equals(change.stage())) { media.rollback(change);changes.finish(change,false); }
                else throw IdentityAvatarChangeStore.unavailable();
                completed++;
            } catch(RuntimeException failure) {
                retained++;log.warn("[消费者头像恢复] 操作保留重试，operationId={}，stage={}",id,change.stage());
            }
        }
        return new RecoveryResult(processed,completed,retained);
    }
    /** 不含账号或媒体内容的恢复统计。 */
    public record RecoveryResult(int processed,int completed,int retained) {}
}
