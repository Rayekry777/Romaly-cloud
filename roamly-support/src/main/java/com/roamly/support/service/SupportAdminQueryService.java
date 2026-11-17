package com.roamly.support.service;

import com.roamly.support.result.PageResult;
import com.roamly.support.vo.CustomerServiceMessagePageVO;
import com.roamly.support.vo.CustomerServiceTicketVO;

/** 管理端客服队列、详情和消息的只读用例。 */
public interface SupportAdminQueryService {
    PageResult<CustomerServiceTicketVO> list(String queue, String status,
            String applicantType, Long tagId, int page, int size);

    CustomerServiceTicketVO get(long ticketId);

    CustomerServiceMessagePageVO messages(
            long ticketId, Long beforeId, Long afterId, int limit);
}
