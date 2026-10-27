package com.roamly.support;

import com.ray.result.PageResult;
import com.ray.vo.CustomerServiceTicketVO;

/** 提供消费者、商户和客服端的工单业务能力。 */
public interface SupportTicketService {
    /** 分页查询当前消费者作为申请人的工单。 */
    PageResult<CustomerServiceTicketVO> listForConsumer(int page, int size);

    /** 查询当前消费者拥有的工单详情。 */
    CustomerServiceTicketVO getForConsumer(long ticketId);
}
