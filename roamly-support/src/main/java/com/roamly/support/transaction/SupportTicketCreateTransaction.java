package com.roamly.support.transaction;

import com.roamly.support.client.SupportRelatedContextGateway;
import com.roamly.support.exception.SupportBusinessException;
import com.roamly.support.repository.SupportTicketRepository;
import com.roamly.support.utils.SupportIds;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.roamly.support.dto.CustomerServiceCreateDTO;
import com.roamly.support.vo.CustomerServiceTicketVO;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 在support单库短事务中创建工单、首条消息并绑定临时附件。 */
@Service
public class SupportTicketCreateTransaction {
    private static final Set<String> TYPES = Set.of(
            "REFUND", "REDEMPTION", "ORDER", "SETTLEMENT", "GENERAL");
    private final SupportTicketRepository tickets;
    private final IdentifierGenerator identifiers;
    private final Clock clock;

    public SupportTicketCreateTransaction(SupportTicketRepository tickets,
            IdentifierGenerator identifiers, Clock clock) {
        this.tickets = tickets;
        this.identifiers = identifiers;
        this.clock = clock;
    }

    /** 使用已经过跨服务校验的ID原子创建消费者工单。 */
    @Transactional
    public CustomerServiceTicketVO create(long userId, CustomerServiceCreateDTO request,
            SupportRelatedContextGateway.RelatedIds related) {
        String type = request.type().trim().toUpperCase(Locale.ROOT);
        if (!TYPES.contains(type)) {
            throw SupportBusinessException.badRequest("INVALID_TICKET_TYPE", "工单类型无效");
        }
        List<Long> attachments = attachmentIds(request.attachmentIds());
        String description = trimToNull(request.description());
        if (description == null && !attachments.isEmpty()) {
            throw SupportBusinessException.badRequest(
                    "ATTACHMENT_REQUIRES_MESSAGE", "附件必须随问题描述一起提交");
        }
        long ticketId = identifiers.nextId(this).longValue();
        LocalDateTime now = LocalDateTime.now(clock);
        tickets.insertConsumerTicket(ticketId, ticketNumber(ticketId), type, userId,
                related, request.subject().trim(), description, now);
        if (description != null) {
            long messageId = identifiers.nextId(this).longValue();
            tickets.insertConsumerMessage(messageId, ticketId, userId, description,
                    attachments.isEmpty() ? "TEXT" : "ATTACHMENT");
            tickets.bindConsumerAttachments(
                    ticketId, messageId, userId, attachments, now);
        }
        return tickets.findConsumer(userId, ticketId);
    }

    /** 使用已经过跨服务校验的ID原子创建商户账号工单。 */
    @Transactional
    public CustomerServiceTicketVO createMerchant(long accountId, long shopId,
            CustomerServiceCreateDTO request,
            SupportRelatedContextGateway.RelatedIds related) {
        String type = request.type().trim().toUpperCase(Locale.ROOT);
        if (!TYPES.contains(type)) {
            throw SupportBusinessException.badRequest("INVALID_TICKET_TYPE", "工单类型无效");
        }
        List<Long> attachments = attachmentIds(request.attachmentIds());
        String description = trimToNull(request.description());
        if (description == null && !attachments.isEmpty()) {
            throw SupportBusinessException.badRequest(
                    "ATTACHMENT_REQUIRES_MESSAGE", "附件必须随问题描述一起提交");
        }
        long ticketId = identifiers.nextId(this).longValue();
        LocalDateTime now = LocalDateTime.now(clock);
        tickets.insertMerchantTicket(ticketId, ticketNumber(ticketId), type,
                accountId, shopId, related, request.subject().trim(), description, now);
        if (description != null) {
            long messageId = identifiers.nextId(this).longValue();
            tickets.insertMerchantMessage(messageId, ticketId, accountId, description,
                    attachments.isEmpty() ? "TEXT" : "ATTACHMENT");
            tickets.bindMerchantAttachments(
                    ticketId, messageId, accountId, attachments, now);
        }
        return tickets.findMerchant(accountId, ticketId);
    }

    private List<Long> attachmentIds(List<String> values) {
        List<Long> result = new ArrayList<>(values.size());
        Set<Long> unique = new HashSet<>();
        for (String value : values) {
            long id = SupportIds.parse(value, "attachmentIds");
            if (!unique.add(id)) {
                throw SupportBusinessException.badRequest(
                        "DUPLICATE_ATTACHMENT", "附件不能重复绑定");
            }
            result.add(id);
        }
        return List.copyOf(result);
    }

    private String ticketNumber(long id) {
        return "CS" + String.format("%014d", id % 100_000_000_000_000L);
    }

    private String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
