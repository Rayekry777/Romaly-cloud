package com.roamly.support.service;

import com.roamly.support.dto.CustomerServiceReplyDTO;
import com.roamly.support.dto.CustomerServiceStatusDTO;
import com.roamly.support.vo.CustomerServiceTicketVO;

/** 管理员客服认领、公开回复和内部备注命令。 */
public interface SupportAdminCommandService {
    /** 仅允许一名管理员原子认领开放工单。 */
    CustomerServiceTicketVO claim(long ticketId);

    /** 向申请人公开回复，并进入对应等待状态。 */
    CustomerServiceTicketVO reply(long ticketId, CustomerServiceReplyDTO request);

    /** 记录只对管理员可见的内部备注，不改变工单状态。 */
    CustomerServiceTicketVO internalNote(long ticketId, CustomerServiceReplyDTO request);

    /** 按单体状态机推进工单，OPEN进入CLAIMED时自动绑定当前管理员。 */
    CustomerServiceTicketVO updateStatus(long ticketId, CustomerServiceStatusDTO request);
}
