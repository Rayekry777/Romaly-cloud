package com.roamly.support.service.impl;

import com.roamly.support.utils.SupportIds;
import com.roamly.support.service.SupportAdminCommandService;

import com.roamly.support.event.SupportAuditEventStore;
import com.roamly.support.exception.SupportBusinessException;
import com.roamly.support.repository.SupportTicketRepository;
import com.roamly.support.security.SupportAdminAuthority;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.roamly.support.dto.CustomerServiceReplyDTO;
import com.roamly.support.dto.CustomerServiceStatusDTO;
import com.roamly.support.enums.CustomerServiceTicketStatus;
import com.roamly.support.vo.CustomerServiceTicketVO;
import com.roamly.api.identity.AdminAuthority;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 使用support本地事务完成管理端客服写操作和审计Outbox。 */
@Service
public class SupportAdminCommandServiceImpl implements SupportAdminCommandService {
    private static final Logger log = LoggerFactory.getLogger(
            SupportAdminCommandServiceImpl.class);
    private static final Set<String> MESSAGE_TYPES = Set.of(
            "TEXT", "IMAGE", "ATTACHMENT", "SYSTEM");
    private static final Map<CustomerServiceTicketStatus,
            Set<CustomerServiceTicketStatus>> TRANSITIONS = transitions();
    private final SupportAdminAuthority authority;
    private final SupportTicketRepository tickets;
    private final SupportAuditEventStore audits;
    private final IdentifierGenerator identifiers;
    private final Clock clock;

    public SupportAdminCommandServiceImpl(SupportAdminAuthority authority,
            SupportTicketRepository tickets, SupportAuditEventStore audits,
            IdentifierGenerator identifiers, Clock clock) {
        this.authority = authority;
        this.tickets = tickets;
        this.audits = audits;
        this.identifiers = identifiers;
        this.clock = clock;
    }

    /** 条件更新是并发认领的最终数据库栅栏。 */
    @Override
    @Transactional
    public CustomerServiceTicketVO claim(long ticketId) {
        AdminAuthority admin = authority.requireManage();
        long adminId = SupportIds.parse(admin.id(), "adminId");
        LocalDateTime now = LocalDateTime.now(clock);
        if (!tickets.claimOpenTicket(ticketId, adminId)) {
            if (!tickets.exists(ticketId)) {
                throw SupportBusinessException.notFound(
                        "TICKET_NOT_FOUND", "客服工单不存在");
            }
            throw SupportBusinessException.conflict(
                    "TICKET_ALREADY_CLAIMED", "工单已被认领或当前状态不可认领");
        }
        long messageId = identifiers.nextId(this).longValue();
        tickets.insertSystemMessage(messageId, ticketId, adminId,
                "工单已被客服认领");
        tickets.completeClaimMessage(ticketId, now);
        int version = tickets.currentVersion(ticketId);
        audits.append(admin, "CUSTOMER_SERVICE_TICKET_CLAIMED", ticketId, version);
        log.info("[平台客服] 工单认领成功，ticketId={}，adminId={}", ticketId, adminId);
        return requireTicket(adminId, ticketId);
    }

    @Override
    @Transactional
    public CustomerServiceTicketVO reply(long ticketId, CustomerServiceReplyDTO request) {
        return writeMessage(ticketId, request, false);
    }

    @Override
    @Transactional
    public CustomerServiceTicketVO internalNote(
            long ticketId, CustomerServiceReplyDTO request) {
        return writeMessage(ticketId, request, true);
    }

    /** 工单锁、版本条件更新、系统消息与审计Outbox使用同一本地事务。 */
    @Override
    @Transactional
    public CustomerServiceTicketVO updateStatus(
            long ticketId, CustomerServiceStatusDTO request) {
        AdminAuthority admin = authority.requireManage();
        long adminId = SupportIds.parse(admin.id(), "adminId");
        SupportTicketRepository.AdminTicketState state = tickets.lockAdmin(ticketId);
        if (state == null) {
            throw SupportBusinessException.notFound(
                    "TICKET_NOT_FOUND", "客服工单不存在");
        }
        CustomerServiceTicketStatus from = ticketStatus(state.status());
        CustomerServiceTicketStatus to = request.status();
        requireTransition(from, to);
        if (from != CustomerServiceTicketStatus.OPEN) {
            requireAssignee(state, adminId, admin.role());
        }
        Long claimAssignee = from == CustomerServiceTicketStatus.OPEN
                && to == CustomerServiceTicketStatus.CLAIMED ? adminId : null;
        LocalDateTime now = LocalDateTime.now(clock);
        tickets.completeAdminStatusTransition(
                ticketId, state.version(), to.name(), claimAssignee, now);
        long messageId = identifiers.nextId(this).longValue();
        tickets.insertSystemMessage(messageId, ticketId, adminId,
                "工单状态由 " + from.name() + " 变更为 " + to.name());
        tickets.completeSystemMessage(ticketId, now);
        audits.append(admin, "CUSTOMER_SERVICE_STATUS_CHANGED",
                ticketId, state.version() + 1L);
        log.info("[平台客服] 工单状态变更，ticketId={}，from={}，to={}，adminId={}",
                ticketId, from, to, adminId);
        return requireTicket(adminId, ticketId);
    }

    private CustomerServiceTicketVO writeMessage(long ticketId,
            CustomerServiceReplyDTO request, boolean internal) {
        AdminAuthority admin = authority.requireManage();
        long adminId = SupportIds.parse(admin.id(), "adminId");
        SupportTicketRepository.AdminTicketState state = tickets.lockAdmin(ticketId);
        if (state == null) {
            throw SupportBusinessException.notFound(
                    "TICKET_NOT_FOUND", "客服工单不存在");
        }
        requireAssignee(state, adminId, admin.role());
        if ("CLOSED".equals(state.status())) {
            throw SupportBusinessException.conflict(
                    "TICKET_CLOSED", "已关闭工单不能继续修改");
        }
        String messageType = messageType(request.messageType());
        List<Long> attachments = attachmentIds(request.attachmentIds());
        LocalDateTime now = LocalDateTime.now(clock);
        long messageId = identifiers.nextId(this).longValue();
        tickets.insertAdminMessage(messageId, ticketId, adminId,
                internal ? "INTERNAL" : "PUBLIC", request.content().trim(), messageType);
        tickets.bindAdminAttachments(ticketId, messageId, adminId, attachments, now);
        if (internal) {
            tickets.completeAdminInternalNote(ticketId, state.version(), now);
        } else {
            String target = "MERCHANT".equals(state.applicantType())
                    ? "WAITING_MERCHANT" : "WAITING_CUSTOMER";
            requirePublicReplyTransition(state.status(), target);
            tickets.completeAdminPublicReply(
                    ticketId, state.version(), target, now);
        }
        audits.append(admin, internal
                ? "CUSTOMER_SERVICE_INTERNAL_NOTE_CREATED"
                : "CUSTOMER_SERVICE_REPLY_CREATED", ticketId, state.version() + 1L);
        log.info("[平台客服] 管理员{}工单，ticketId={}，messageId={}，adminId={}",
                internal ? "添加内部备注" : "公开回复",
                ticketId, messageId, adminId);
        return requireTicket(adminId, ticketId);
    }

    private void requireAssignee(SupportTicketRepository.AdminTicketState state,
            long adminId, String role) {
        if (state.assigneeAdminId() == null) {
            throw SupportBusinessException.conflict(
                    "TICKET_NOT_CLAIMED", "工单尚未认领");
        }
        if (state.assigneeAdminId() != adminId && !"PLATFORM_ADMIN".equals(role)) {
            throw new SupportBusinessException(
                    403, "TICKET_ASSIGNEE_REQUIRED", "只有当前处理人可以回复该工单");
        }
    }

    private void requirePublicReplyTransition(String from, String target) {
        if (!"CLAIMED".equals(from)) {
            throw SupportBusinessException.conflict(
                    "INVALID_TICKET_TRANSITION",
                    "不允许从 " + from + " 切换到 " + target);
        }
    }

    private void requireTransition(CustomerServiceTicketStatus from,
            CustomerServiceTicketStatus to) {
        if (from == to || !TRANSITIONS.getOrDefault(from, Set.of()).contains(to)) {
            throw SupportBusinessException.conflict(
                    "INVALID_TICKET_TRANSITION",
                    "不允许从 " + from.name() + " 切换到 " + to.name());
        }
    }

    private CustomerServiceTicketStatus ticketStatus(String value) {
        try {
            return CustomerServiceTicketStatus.valueOf(value);
        } catch (RuntimeException exception) {
            throw SupportBusinessException.badRequest(
                    "INVALID_TICKET_STATUS", "工单状态无效");
        }
    }

    private static Map<CustomerServiceTicketStatus,
            Set<CustomerServiceTicketStatus>> transitions() {
        Map<CustomerServiceTicketStatus, Set<CustomerServiceTicketStatus>> result =
                new EnumMap<>(CustomerServiceTicketStatus.class);
        result.put(CustomerServiceTicketStatus.OPEN,
                Set.of(CustomerServiceTicketStatus.CLAIMED,
                        CustomerServiceTicketStatus.CLOSED));
        result.put(CustomerServiceTicketStatus.CLAIMED,
                Set.of(CustomerServiceTicketStatus.WAITING_CUSTOMER,
                        CustomerServiceTicketStatus.WAITING_MERCHANT,
                        CustomerServiceTicketStatus.WAITING_INTERNAL,
                        CustomerServiceTicketStatus.RESOLVED));
        result.put(CustomerServiceTicketStatus.WAITING_CUSTOMER,
                Set.of(CustomerServiceTicketStatus.CLAIMED,
                        CustomerServiceTicketStatus.CLOSED));
        result.put(CustomerServiceTicketStatus.WAITING_MERCHANT,
                Set.of(CustomerServiceTicketStatus.CLAIMED,
                        CustomerServiceTicketStatus.CLOSED));
        result.put(CustomerServiceTicketStatus.WAITING_INTERNAL,
                Set.of(CustomerServiceTicketStatus.CLAIMED,
                        CustomerServiceTicketStatus.CLOSED));
        result.put(CustomerServiceTicketStatus.RESOLVED,
                Set.of(CustomerServiceTicketStatus.CLOSED,
                        CustomerServiceTicketStatus.CLAIMED));
        result.put(CustomerServiceTicketStatus.CLOSED, Set.of());
        return Map.copyOf(result);
    }

    private String messageType(String value) {
        String normalized = value == null || value.isBlank()
                ? "TEXT" : value.trim().toUpperCase(Locale.ROOT);
        if (!MESSAGE_TYPES.contains(normalized)) {
            throw SupportBusinessException.badRequest(
                    "INVALID_MESSAGE_TYPE", "消息类型无效");
        }
        return normalized;
    }

    private List<Long> attachmentIds(List<String> values) {
        if (values.size() > 9) {
            throw SupportBusinessException.badRequest(
                    "TOO_MANY_ATTACHMENTS", "每条消息最多绑定9个附件");
        }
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

    private CustomerServiceTicketVO requireTicket(long adminId, long ticketId) {
        CustomerServiceTicketVO result = tickets.findAdmin(adminId, ticketId);
        if (result == null) {
            throw new IllegalStateException("Committed support ticket cannot be read");
        }
        return result;
    }
}
