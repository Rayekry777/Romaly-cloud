package com.roamly.support;

import com.ray.result.PageResult;
import com.ray.vo.CustomerServiceTicketVO;
import org.springframework.stereotype.Service;

/** 使用identity权威会话和support本地事实完成消费者工单只读查询。 */
@Service
public class SupportTicketServiceImpl implements SupportTicketService {
    private final SupportConsumerAuthority authority;
    private final SupportTicketRepository tickets;

    public SupportTicketServiceImpl(SupportConsumerAuthority authority,
            SupportTicketRepository tickets) {
        this.authority = authority;
        this.tickets = tickets;
    }

    /** 分页查询当前消费者作为申请人的工单。 */
    @Override
    public PageResult<CustomerServiceTicketVO> listForConsumer(int page, int size) {
        if (page < 1 || size < 1 || size > 100) {
            throw SupportBusinessException.badRequest(
                    "VALIDATION_FAILED", "请求参数校验失败");
        }
        long userId = SupportIds.parse(authority.require().id(), "userId");
        return tickets.listConsumer(userId, page, size);
    }

    /** 查询当前消费者拥有的工单详情并隐藏越权资源。 */
    @Override
    public CustomerServiceTicketVO getForConsumer(long ticketId) {
        long userId = SupportIds.parse(authority.require().id(), "userId");
        CustomerServiceTicketVO result = tickets.findConsumer(userId, ticketId);
        if (result == null) {
            throw SupportBusinessException.notFound(
                    "TICKET_NOT_FOUND", "客服工单不存在");
        }
        return result;
    }
}
