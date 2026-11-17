package com.roamly.support.transaction;

import com.roamly.support.event.SupportAuditEventStore;
import com.roamly.support.exception.SupportBusinessException;
import com.roamly.support.repository.SupportTicketRepository;
import com.roamly.support.utils.SupportIds;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.roamly.support.vo.CustomerServiceTicketVO;
import com.roamly.api.identity.AdminAuthority;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 只在support单库事务内推进转交事实、历史、系统消息和审计Outbox。 */
@Component
public class SupportTicketTransferTransaction {
    private static final Set<String> TRANSFERABLE = Set.of(
            "CLAIMED", "WAITING_CUSTOMER", "WAITING_MERCHANT", "WAITING_INTERNAL");
    private final SupportTicketRepository tickets;
    private final SupportAuditEventStore audits;
    private final IdentifierGenerator identifiers;
    private final Clock clock;

    public SupportTicketTransferTransaction(SupportTicketRepository tickets,
            SupportAuditEventStore audits, IdentifierGenerator identifiers, Clock clock) {
        this.tickets = tickets;
        this.audits = audits;
        this.identifiers = identifiers;
        this.clock = clock;
    }

    /** 目标管理员已在事务外权威校验；本方法不执行任何网络调用。 */
    @Transactional
    public CustomerServiceTicketVO execute(AdminAuthority operator, long ticketId,
            long targetAdminId, String reason) {
        long operatorId = SupportIds.parse(operator.id(), "adminId");
        SupportTicketRepository.AdminTicketState state = tickets.lockAdmin(ticketId);
        if (state == null) {
            throw SupportBusinessException.notFound(
                    "TICKET_NOT_FOUND", "客服工单不存在");
        }
        requireAssignee(state, operatorId, operator.role());
        if (state.assigneeAdminId() == targetAdminId) {
            throw SupportBusinessException.conflict(
                    "SAME_ASSIGNEE", "目标客服与当前客服相同");
        }
        if (!TRANSFERABLE.contains(state.status())) {
            throw SupportBusinessException.conflict(
                    "TICKET_NOT_TRANSFERABLE", "当前状态不能转交");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        tickets.completeTransfer(ticketId, state.version(), targetAdminId, now);
        tickets.insertTransfer(identifiers.nextId(this).longValue(), ticketId,
                state.assigneeAdminId(), targetAdminId, operatorId, reason.trim());
        tickets.insertSystemMessage(identifiers.nextId(this).longValue(), ticketId,
                operatorId, "工单已转交给其他客服");
        tickets.completeSystemMessage(ticketId, now);
        audits.append(operator, "CUSTOMER_SERVICE_TICKET_TRANSFERRED",
                ticketId, state.version() + 1L);
        CustomerServiceTicketVO view = tickets.findAdmin(operatorId, ticketId);
        if (view == null) {
            throw new IllegalStateException("Transferred support ticket disappeared");
        }
        return view;
    }

    private void requireAssignee(SupportTicketRepository.AdminTicketState state,
            long operatorId, String role) {
        if (state.assigneeAdminId() == null) {
            throw SupportBusinessException.conflict(
                    "TICKET_NOT_CLAIMED", "工单尚未认领");
        }
        if (state.assigneeAdminId() != operatorId
                && !"PLATFORM_ADMIN".equals(role)) {
            throw new SupportBusinessException(
                    403, "TICKET_ASSIGNEE_REQUIRED", "只有当前处理人可以回复该工单");
        }
    }
}
