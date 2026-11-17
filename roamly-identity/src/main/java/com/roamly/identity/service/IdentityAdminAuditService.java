package com.roamly.identity.service;

import com.roamly.identity.event.IdentityAuditWriter;

import com.roamly.api.platform.AuditAppendCommand;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.*;

/** 保留单体afterCompletion规则，将管理员审计转为独立持久化投递事实。 */
@Slf4j
@Service
public class IdentityAdminAuditService {
    private final IdentityAuditWriter writer;
    public IdentityAdminAuditService(IdentityAuditWriter writer) { this.writer=writer; }

    /** 无事务立即保存；回滚把成功改为失败，审计保存异常不得影响业务响应。 */
    public void record(Long actorId,String action,String objectType,String objectId,String result,String reason) {
        var command=new AuditAppendCommand("ADMIN",actorId==null?null:actorId.toString(),action,objectType,objectId,result,
            reason==null || reason.length()<=500 ? reason:reason.substring(0,500),null);
        if(!TransactionSynchronizationManager.isActualTransactionActive() || !TransactionSynchronizationManager.isSynchronizationActive()) {
            storeSafely(command);return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) {
                if(status==STATUS_COMMITTED) storeSafely(command);
                else storeSafely(new AuditAppendCommand(command.actorType(),command.actorId(),command.action(),command.objectType(),
                    command.objectId(),"FAILED","SUCCEEDED".equals(command.result())?"业务事务已回滚":command.reason(),command.traceId()));
            }
        });
    }
    private void storeSafely(AuditAppendCommand command) {
        try { writer.store(command); }
        catch(RuntimeException exception) {
            // 原异常可能含SQL参数，输出类型和固定动作足够定位，避免暴露审计正文。
            log.error("[管理审计] 待投递事实保存失败，action={}，exceptionType={}",command.action(),exception.getClass().getSimpleName());
        }
    }
}
