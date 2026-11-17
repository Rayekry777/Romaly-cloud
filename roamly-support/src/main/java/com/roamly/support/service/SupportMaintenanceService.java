package com.roamly.support.service;

import com.roamly.support.repository.SupportTicketRepository;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 在support自有库内执行客服SLA标记和空闲关闭维护。 */
@Slf4j
@Service
public class SupportMaintenanceService {
    private final SupportTicketRepository tickets;

    public SupportMaintenanceService(SupportTicketRepository tickets) {
        this.tickets = tickets;
    }

    /** 标记全部已到期且未终结的工单，不改变其状态或版本。 */
    @Transactional
    public int refreshSlaBreaches() {
        int count = tickets.refreshSlaBreaches();
        if (count > 0) log.info("[平台客服] 刷新SLA超时标志，count={}", count);
        return count;
    }

    /** 关闭超过七天无活动的可关闭工单并设置重开期限。 */
    @Transactional
    public int closeIdleTickets() {
        int count = tickets.closeIdleTickets();
        if (count > 0) log.info("[平台客服] 自动关闭空闲工单，count={}", count);
        return count;
    }
}
