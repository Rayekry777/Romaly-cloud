package com.roamly.platform.service;

import com.roamly.api.platform.AuditAppendCommand;
import com.roamly.api.platform.AuditReceipt;

/** 接收已认证生产服务的白名单操作审计事实，不参与生产端业务事务。 */
public interface AuditAppendService {
    /** 同调用方、命令类型及幂等键只能追加一次；内容冲突拒绝覆盖历史。 */
    AuditReceipt append(String caller, String key, AuditAppendCommand command);
}
