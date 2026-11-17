package com.roamly.support.transaction;

import com.roamly.support.event.SupportAuditEventStore;
import com.roamly.support.exception.SupportBusinessException;
import com.roamly.support.repository.SupportTicketRepository;
import com.roamly.support.utils.SupportIds;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.roamly.support.vo.CustomerServiceTicketVO;
import com.roamly.api.identity.AdminAuthority;
import java.util.List;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 在support单库事务内原子替换标签关系并写入审计Outbox。 */
@Component
public class SupportTicketTagTransaction {
    private final SupportTicketRepository tickets;
    private final SupportAuditEventStore audits;
    private final IdentifierGenerator identifiers;

    public SupportTicketTagTransaction(SupportTicketRepository tickets,
            SupportAuditEventStore audits, IdentifierGenerator identifiers) {
        this.tickets = tickets;
        this.audits = audits;
        this.identifiers = identifiers;
    }

    /** 标签变化不改变单体工单版本；关系与审计事件仍同事务提交。 */
    @Transactional
    public CustomerServiceTicketVO execute(AdminAuthority operator, long ticketId,
            List<Long> tagIds) {
        long operatorId = SupportIds.parse(operator.id(), "adminId");
        SupportTicketRepository.AdminTicketState state = tickets.lockAdmin(ticketId);
        if (state == null) {
            throw SupportBusinessException.notFound(
                    "TICKET_NOT_FOUND", "客服工单不存在");
        }
        if (tickets.countEnabledTags(tagIds) != tagIds.size()) {
            throw SupportBusinessException.badRequest(
                    "INVALID_TAG", "客服标签不存在或已停用");
        }
        tickets.deleteTicketTags(ticketId);
        for (long tagId : tagIds) {
            tickets.insertTicketTag(identifiers.nextId(this).longValue(),
                    ticketId, tagId, operatorId);
        }
        audits.append(operator, "CUSTOMER_SERVICE_TAGS_REPLACED",
                ticketId, state.version());
        CustomerServiceTicketVO view = tickets.findAdmin(operatorId, ticketId);
        if (view == null) {
            throw new IllegalStateException("Tagged support ticket disappeared");
        }
        return view;
    }
}
