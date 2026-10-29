package com.roamly.support;

import com.ray.dto.CustomerServiceTagUpdateDTO;
import com.ray.vo.CustomerServiceTagVO;
import com.ray.vo.CustomerServiceTicketVO;
import com.roamly.api.identity.AdminAuthority;
import java.util.LinkedHashSet;
import java.util.List;
import org.springframework.stereotype.Service;

/** 提供标签字典读取和工单标签完整替换编排。 */
@Service
public class SupportTagService {
    private final SupportAdminAuthority authority;
    private final SupportTicketRepository tickets;
    private final SupportTicketTagTransaction transaction;

    public SupportTagService(SupportAdminAuthority authority,
            SupportTicketRepository tickets,
            SupportTicketTagTransaction transaction) {
        this.authority = authority;
        this.tickets = tickets;
        this.transaction = transaction;
    }

    /** 只返回当前启用的标签，并保持单体按ID正序。 */
    public List<CustomerServiceTagVO> tags() {
        authority.requireRead();
        return tickets.listEnabledTags();
    }

    /** 先完成写权限校验和字符串ID归一，再进入support本地事务。 */
    public CustomerServiceTicketVO replace(long ticketId,
            CustomerServiceTagUpdateDTO request) {
        AdminAuthority operator = authority.requireManage();
        LinkedHashSet<Long> identifiers = new LinkedHashSet<>();
        for (String value : request.tagIds()) {
            identifiers.add(SupportIds.parse(value, "tagIds"));
        }
        if (identifiers.size() != request.tagIds().size()) {
            throw SupportBusinessException.badRequest(
                    "DUPLICATE_TAG", "工单标签不能重复");
        }
        return transaction.execute(operator, ticketId, List.copyOf(identifiers));
    }
}
