package com.roamly.support.transaction;

import com.roamly.support.event.SupportAuditEventStore;
import com.roamly.support.exception.SupportBusinessException;
import com.roamly.support.repository.SupportTicketRepository;
import com.roamly.support.utils.SupportIds;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.roamly.support.vo.CustomerServiceQuickReplyVO;
import com.roamly.api.identity.AdminAuthority;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 在support单库事务内保存快捷回复状态和对应审计Outbox。 */
@Component
public class SupportQuickReplyTransaction {
    private final SupportTicketRepository repository;
    private final SupportAuditEventStore audits;
    private final IdentifierGenerator identifiers;

    public SupportQuickReplyTransaction(SupportTicketRepository repository,
            SupportAuditEventStore audits, IdentifierGenerator identifiers) {
        this.repository = repository;
        this.audits = audits;
        this.identifiers = identifiers;
    }

    /** 创建启用模板；团队模板不记录个人所有者。 */
    @Transactional
    public CustomerServiceQuickReplyVO create(AdminAuthority admin, String title,
            String content, String scope, int sortOrder) {
        long adminId = SupportIds.parse(admin.id(), "adminId");
        long id = identifiers.nextId(this).longValue();
        Long ownerId = "PERSONAL".equals(scope) ? adminId : null;
        repository.insertQuickReply(
                id, title, content, scope, ownerId, sortOrder);
        audits.appendQuickReply(admin, "CUSTOMER_SERVICE_QUICK_REPLY_CREATED",
                id, scope, 1L);
        return new CustomerServiceQuickReplyVO(Long.toString(id), title, content,
                scope, SupportIds.format(ownerId), sortOrder);
    }

    /** 锁定模板后执行所有者或平台管理员权限检查，再软删除。 */
    @Transactional
    public void delete(AdminAuthority admin, long id) {
        long adminId = SupportIds.parse(admin.id(), "adminId");
        SupportTicketRepository.QuickReplyRow item = repository.lockQuickReply(id);
        if (item == null || !item.enabled()) {
            throw SupportBusinessException.notFound(
                    "QUICK_REPLY_NOT_FOUND", "快捷回复不存在");
        }
        boolean teamAdmin = "TEAM".equals(item.scope())
                && "PLATFORM_ADMIN".equals(admin.role());
        boolean owner = "PERSONAL".equals(item.scope())
                && item.ownerAdminId() != null && item.ownerAdminId() == adminId;
        if (!teamAdmin && !owner) {
            throw new SupportBusinessException(
                    403, "QUICK_REPLY_FORBIDDEN", "无权删除该快捷回复");
        }
        repository.disableQuickReply(id);
        audits.appendQuickReply(admin, "CUSTOMER_SERVICE_QUICK_REPLY_DELETED",
                id, item.scope(), 2L);
    }
}
