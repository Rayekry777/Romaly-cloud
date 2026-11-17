package com.roamly.support.service;

import com.roamly.support.utils.SupportIds;

import com.roamly.support.exception.SupportBusinessException;
import com.roamly.support.repository.SupportTicketRepository;
import com.roamly.support.security.SupportAdminAuthority;
import com.roamly.support.security.SupportTransferTargetAuthority;
import com.roamly.support.transaction.SupportTicketTransferTransaction;

import com.roamly.support.dto.CustomerServiceTransferDTO;
import com.roamly.support.vo.CustomerServiceTicketVO;
import com.roamly.support.vo.CustomerServiceTransferVO;
import com.roamly.api.identity.AdminAuthority;
import java.util.List;
import org.springframework.stereotype.Service;

/** 编排事务外目标校验、support本地转交事务和只读历史。 */
@Service
public class SupportTransferService {
    private final SupportAdminAuthority authority;
    private final SupportTransferTargetAuthority targets;
    private final SupportTicketTransferTransaction transaction;
    private final SupportTicketRepository tickets;

    public SupportTransferService(SupportAdminAuthority authority,
            SupportTransferTargetAuthority targets,
            SupportTicketTransferTransaction transaction,
            SupportTicketRepository tickets) {
        this.authority = authority;
        this.targets = targets;
        this.transaction = transaction;
        this.tickets = tickets;
    }

    /** identity权威校验先于数据库事务，服务不可用时不会锁定或修改工单。 */
    public CustomerServiceTicketVO transfer(
            long ticketId, CustomerServiceTransferDTO request) {
        AdminAuthority operator = authority.requireManage();
        long targetId = SupportIds.parse(request.assigneeAdminId(), "assigneeAdminId");
        targets.requireEligible(targetId);
        return transaction.execute(operator, ticketId, targetId, request.reason());
    }

    /** 转交历史只读support自有追加事实，并按创建时间和ID正序返回。 */
    public List<CustomerServiceTransferVO> transfers(long ticketId) {
        authority.requireRead();
        if (!tickets.exists(ticketId)) {
            throw SupportBusinessException.notFound(
                    "TICKET_NOT_FOUND", "客服工单不存在");
        }
        return tickets.listTransfers(ticketId);
    }
}
