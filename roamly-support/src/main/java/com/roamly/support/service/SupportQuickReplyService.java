package com.roamly.support.service;

import com.roamly.support.utils.SupportIds;

import com.roamly.support.exception.SupportBusinessException;
import com.roamly.support.repository.SupportTicketRepository;
import com.roamly.support.security.SupportAdminAuthority;
import com.roamly.support.transaction.SupportQuickReplyTransaction;

import com.roamly.support.dto.CustomerServiceQuickReplyDTO;
import com.roamly.support.vo.CustomerServiceQuickReplyVO;
import com.roamly.api.identity.AdminAuthority;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.stereotype.Service;

/** 编排快捷回复的实时管理员授权、角色边界和本地事务。 */
@Service
public class SupportQuickReplyService {
    private static final Set<String> SCOPES = Set.of("PERSONAL", "TEAM");
    private final SupportAdminAuthority authority;
    private final SupportTicketRepository repository;
    private final SupportQuickReplyTransaction transaction;

    public SupportQuickReplyService(SupportAdminAuthority authority,
            SupportTicketRepository repository,
            SupportQuickReplyTransaction transaction) {
        this.authority = authority;
        this.repository = repository;
        this.transaction = transaction;
    }

    /** 返回当前管理员个人模板和全部启用团队模板。 */
    public List<CustomerServiceQuickReplyVO> list() {
        AdminAuthority admin = authority.requireRead();
        return repository.listQuickReplies(
                SupportIds.parse(admin.id(), "adminId"));
    }

    /** 普通客服只可创建个人模板，平台管理员才可创建团队模板。 */
    public CustomerServiceQuickReplyVO create(CustomerServiceQuickReplyDTO request) {
        AdminAuthority admin = authority.requireManage();
        String scope = request.scope().trim().toUpperCase(Locale.ROOT);
        if (!SCOPES.contains(scope)) {
            throw SupportBusinessException.badRequest(
                    "INVALID_QUICK_REPLY_SCOPE", "快捷回复范围无效");
        }
        if ("TEAM".equals(scope) && !"PLATFORM_ADMIN".equals(admin.role())) {
            throw new SupportBusinessException(403,
                    "TEAM_QUICK_REPLY_FORBIDDEN", "只有平台管理员可以维护团队快捷回复");
        }
        int sortOrder = request.sortOrder() == null ? 100 : request.sortOrder();
        return transaction.create(admin, request.title().trim(),
                request.content().trim(), scope, sortOrder);
    }

    /** 个人模板只可由所有者删除，团队模板只可由平台管理员删除。 */
    public void delete(long id) {
        transaction.delete(authority.requireManage(), id);
    }
}
