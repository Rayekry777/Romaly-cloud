package com.roamly.support;

import com.ray.result.PageResult;
import com.ray.vo.CustomerServiceTicketVO;
import com.ray.vo.CustomerServiceMessagePageVO;
import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 使用identity权威会话和support本地事实完成消费者工单只读查询。 */
@Service
public class SupportTicketServiceImpl implements SupportTicketService {
    private final SupportConsumerAuthority authority;
    private final SupportTicketRepository tickets;
    private final IdentifierGenerator identifiers;

    public SupportTicketServiceImpl(SupportConsumerAuthority authority,
            SupportTicketRepository tickets, IdentifierGenerator identifiers) {
        this.authority = authority;
        this.tickets = tickets;
        this.identifiers = identifiers;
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

    /** 游标读取公开消息，并使用单调更新避免并发旧请求回退已读位置。 */
    @Override
    @Transactional
    public CustomerServiceMessagePageVO messagesForConsumer(
            long ticketId, Long beforeId, Long afterId, int limit) {
        long userId = SupportIds.parse(authority.require().id(), "userId");
        if (!tickets.ownedByConsumer(userId, ticketId)) {
            throw SupportBusinessException.notFound(
                    "TICKET_NOT_FOUND", "客服工单不存在");
        }
        if (beforeId != null && afterId != null) {
            throw SupportBusinessException.badRequest(
                    "MESSAGE_CURSOR_CONFLICT",
                    "before_message_id 与 after_message_id 不能同时使用");
        }
        CustomerServiceMessagePageVO result = tickets.messagePage(
                ticketId, beforeId, afterId, limit);
        if (!result.items().isEmpty()) {
            long newest = Long.parseLong(result.newestMessageId());
            tickets.advanceConsumerCursor(
                    identifiers.nextId(this).longValue(), ticketId, userId, newest);
        }
        return result;
    }
}
