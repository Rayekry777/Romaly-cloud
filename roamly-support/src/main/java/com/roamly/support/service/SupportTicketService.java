package com.roamly.support.service;

import com.roamly.support.result.PageResult;
import com.roamly.support.vo.CustomerServiceTicketVO;
import com.roamly.support.vo.CustomerServiceMessagePageVO;
import com.roamly.support.dto.CustomerServiceReplyDTO;
import com.roamly.support.dto.CustomerServiceCreateDTO;

/** 提供消费者、商户和客服端的工单业务能力。 */
public interface SupportTicketService {
    /** 创建消费者工单并校验所有可选关联资源。 */
    CustomerServiceTicketVO createForConsumer(CustomerServiceCreateDTO request);

    /** 分页查询当前消费者作为申请人的工单。 */
    PageResult<CustomerServiceTicketVO> listForConsumer(int page, int size);

    /** 查询当前消费者拥有的工单详情。 */
    CustomerServiceTicketVO getForConsumer(long ticketId);

    /** 分页查询当前商户账号作为申请人的工单。 */
    PageResult<CustomerServiceTicketVO> listForMerchant(int page, int size);

    /** 查询当前商户账号拥有的工单详情。 */
    CustomerServiceTicketVO getForMerchant(long ticketId);

    /** 创建当前商户账号拥有且绑定权威门店的客服工单。 */
    CustomerServiceTicketVO createForMerchant(CustomerServiceCreateDTO request);

    /** 游标读取当前商户工单的公开消息并推进已读位置。 */
    CustomerServiceMessagePageVO messagesForMerchant(
            long ticketId, Long beforeId, Long afterId, int limit);

    /** 追加当前商户账号公开回复并绑定其临时附件。 */
    CustomerServiceTicketVO replyForMerchant(
            long ticketId, CustomerServiceReplyDTO request);

    /** 游标读取当前消费者工单的公开消息并推进已读位置。 */
    CustomerServiceMessagePageVO messagesForConsumer(
            long ticketId, Long beforeId, Long afterId, int limit);

    /** 关闭当前消费者拥有且状态允许的工单。 */
    CustomerServiceTicketVO closeForConsumer(long ticketId);

    /** 在允许期限内重新打开当前消费者拥有的工单。 */
    CustomerServiceTicketVO reopenForConsumer(long ticketId);

    /** 追加当前消费者公开回复并绑定其临时附件。 */
    CustomerServiceTicketVO replyForConsumer(long ticketId, CustomerServiceReplyDTO request);
}
