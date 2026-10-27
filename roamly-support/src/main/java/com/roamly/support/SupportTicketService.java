package com.roamly.support;

import com.ray.result.PageResult;
import com.ray.vo.CustomerServiceTicketVO;
import com.ray.vo.CustomerServiceMessagePageVO;

/** 提供消费者、商户和客服端的工单业务能力。 */
public interface SupportTicketService {
    /** 分页查询当前消费者作为申请人的工单。 */
    PageResult<CustomerServiceTicketVO> listForConsumer(int page, int size);

    /** 查询当前消费者拥有的工单详情。 */
    CustomerServiceTicketVO getForConsumer(long ticketId);

    /** 游标读取当前消费者工单的公开消息并推进已读位置。 */
    CustomerServiceMessagePageVO messagesForConsumer(
            long ticketId, Long beforeId, Long afterId, int limit);
}
