package com.roamly.support.service.impl;

import com.roamly.support.utils.SupportIds;
import com.roamly.support.service.SupportAdminQueryService;

import com.roamly.support.exception.SupportBusinessException;
import com.roamly.support.repository.SupportTicketRepository;
import com.roamly.support.security.SupportAdminAuthority;

import com.roamly.support.result.PageResult;
import com.roamly.support.vo.CustomerServiceMessagePageVO;
import com.roamly.support.vo.CustomerServiceTicketVO;
import com.roamly.api.identity.AdminAuthority;
import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import java.util.Locale;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 保持单体筛选、可见性和管理员独立已读游标语义。 */
@Service
public class SupportAdminQueryServiceImpl implements SupportAdminQueryService {
    private static final Set<String> QUEUES = Set.of(
            "ALL", "UNCLAIMED", "MINE", "SLA_BREACHED", "HIGH_PRIORITY", "REFUND");
    private static final Set<String> STATUSES = Set.of(
            "OPEN", "CLAIMED", "WAITING_CUSTOMER", "WAITING_MERCHANT",
            "WAITING_INTERNAL", "RESOLVED", "CLOSED");
    private static final Set<String> APPLICANTS = Set.of("CONSUMER", "MERCHANT");
    private final SupportAdminAuthority authority;
    private final SupportTicketRepository tickets;
    private final IdentifierGenerator identifiers;

    public SupportAdminQueryServiceImpl(SupportAdminAuthority authority,
            SupportTicketRepository tickets, IdentifierGenerator identifiers) {
        this.authority = authority;
        this.tickets = tickets;
        this.identifiers = identifiers;
    }

    @Override
    public PageResult<CustomerServiceTicketVO> list(String queue, String status,
            String applicantType, Long tagId, int page, int size) {
        long adminId = adminId(authority.requireRead());
        String normalizedQueue = normalize(queue, "ALL");
        if (!QUEUES.contains(normalizedQueue)) {
            throw SupportBusinessException.badRequest(
                    "INVALID_CUSTOMER_SERVICE_QUEUE", "客服队列无效");
        }
        String normalizedStatus = normalize(status, null);
        if (normalizedStatus != null && !STATUSES.contains(normalizedStatus)) {
            throw SupportBusinessException.badRequest(
                    "INVALID_TICKET_STATUS", "工单状态无效");
        }
        String normalizedApplicant = normalize(applicantType, null);
        if (normalizedApplicant != null && !APPLICANTS.contains(normalizedApplicant)) {
            throw SupportBusinessException.badRequest(
                    "INVALID_APPLICANT_TYPE", "申请人类型无效");
        }
        return tickets.listAdmin(adminId, normalizedQueue, normalizedStatus,
                normalizedApplicant, tagId, page, size);
    }

    @Override
    public CustomerServiceTicketVO get(long ticketId) {
        long adminId = adminId(authority.requireRead());
        CustomerServiceTicketVO ticket = tickets.findAdmin(adminId, ticketId);
        if (ticket == null) {
            throw SupportBusinessException.notFound(
                    "TICKET_NOT_FOUND", "客服工单不存在");
        }
        return ticket;
    }

    @Override
    @Transactional
    public CustomerServiceMessagePageVO messages(
            long ticketId, Long beforeId, Long afterId, int limit) {
        long adminId = adminId(authority.requireRead());
        if (!tickets.exists(ticketId)) {
            throw SupportBusinessException.notFound(
                    "TICKET_NOT_FOUND", "客服工单不存在");
        }
        if (beforeId != null && afterId != null) {
            throw SupportBusinessException.badRequest(
                    "MESSAGE_CURSOR_CONFLICT",
                    "before_message_id 与 after_message_id 不能同时使用");
        }
        CustomerServiceMessagePageVO result = tickets.adminMessagePage(
                ticketId, beforeId, afterId, limit);
        if (!result.items().isEmpty()) {
            tickets.advanceAdminCursor(identifiers.nextId(this).longValue(),
                    ticketId, adminId, Long.parseLong(result.newestMessageId()));
        }
        return result;
    }

    private long adminId(AdminAuthority admin) {
        return SupportIds.parse(admin.id(), "adminId");
    }

    private String normalize(String value, String fallback) {
        return value == null || value.isBlank()
                ? fallback : value.trim().toUpperCase(Locale.ROOT);
    }
}
