package com.roamly.support.service.impl;

import com.roamly.support.service.SupportTicketService;
import com.roamly.support.utils.SupportIds;

import com.roamly.support.client.SupportRelatedContextGateway;
import com.roamly.support.exception.SupportBusinessException;
import com.roamly.support.repository.SupportTicketRepository;
import com.roamly.support.security.SupportConsumerAuthority;
import com.roamly.support.security.SupportMerchantAuthority;
import com.roamly.support.transaction.SupportTicketCreateTransaction;

import com.roamly.support.result.PageResult;
import com.roamly.support.vo.CustomerServiceTicketVO;
import com.roamly.support.vo.CustomerServiceMessagePageVO;
import com.roamly.support.dto.CustomerServiceReplyDTO;
import com.roamly.support.dto.CustomerServiceCreateDTO;
import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Locale;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 使用权威消费者、商户会话和support本地事实完成申请人工单能力。 */
@Service
public class SupportTicketServiceImpl implements SupportTicketService {
    private static final Logger log = LoggerFactory.getLogger(SupportTicketServiceImpl.class);
    private static final Set<String> CONSUMER_CLOSABLE = Set.of(
            "OPEN", "WAITING_CUSTOMER", "WAITING_MERCHANT",
            "WAITING_INTERNAL", "RESOLVED");
    private final SupportConsumerAuthority authority;
    private final SupportMerchantAuthority merchantAuthority;
    private final SupportTicketRepository tickets;
    private final IdentifierGenerator identifiers;
    private final Clock clock;
    private final SupportRelatedContextGateway relatedContext;
    private final SupportTicketCreateTransaction creates;

    public SupportTicketServiceImpl(SupportConsumerAuthority authority,
            SupportMerchantAuthority merchantAuthority,
            SupportTicketRepository tickets, IdentifierGenerator identifiers,
            Clock clock, SupportRelatedContextGateway relatedContext,
            SupportTicketCreateTransaction creates) {
        this.authority = authority;
        this.merchantAuthority = merchantAuthority;
        this.tickets = tickets;
        this.identifiers = identifiers;
        this.clock = clock;
        this.relatedContext = relatedContext;
        this.creates = creates;
    }

    /** 在开启本地事务前完成身份和跨服务权威归属校验。 */
    @Override
    public CustomerServiceTicketVO createForConsumer(CustomerServiceCreateDTO request) {
        long userId = SupportIds.parse(authority.require().id(), "userId");
        SupportRelatedContextGateway.RelatedIds related = relatedContext.resolve(
                userId, request.orderId(), request.voucherId(),
                request.refundId(), request.redemptionId());
        CustomerServiceTicketVO result = creates.create(userId, request, related);
        log.info("[平台客服] 消费者创建工单，ticketId={}，userId={}", result.id(), userId);
        return result;
    }

    /** 分页查询当前消费者作为申请人的工单。 */
    @Override
    public PageResult<CustomerServiceTicketVO> listForConsumer(int page, int size) {
        if (page < 1 || size < 1 || size > 100) {
            throw SupportBusinessException.badRequest(
                    "VALIDATION_FAILED", "请求参数校验失败");
        }
        long userId = SupportIds.parse(authority.require().id(), "userId");
        return tickets.listConsumer(userId, page, size);
    }

    /** 查询当前消费者拥有的工单详情并隐藏越权资源。 */
    @Override
    public CustomerServiceTicketVO getForConsumer(long ticketId) {
        long userId = SupportIds.parse(authority.require().id(), "userId");
        CustomerServiceTicketVO result = tickets.findConsumer(userId, ticketId);
        if (result == null) {
            throw SupportBusinessException.notFound(
                    "TICKET_NOT_FOUND", "客服工单不存在");
        }
        return result;
    }

    /** 分页查询当前已激活商户账号主动创建的工单。 */
    @Override
    public PageResult<CustomerServiceTicketVO> listForMerchant(int page, int size) {
        if (page < 1 || size < 1 || size > 100) {
            throw SupportBusinessException.badRequest(
                    "VALIDATION_FAILED", "请求参数校验失败");
        }
        long accountId = SupportIds.parse(
                merchantAuthority.require().id(), "merchantAccountId");
        return tickets.listMerchant(accountId, page, size);
    }

    /** 查询当前商户账号主动创建的工单并隐藏其他账号事实。 */
    @Override
    public CustomerServiceTicketVO getForMerchant(long ticketId) {
        long accountId = SupportIds.parse(
                merchantAuthority.require().id(), "merchantAccountId");
        CustomerServiceTicketVO result = tickets.findMerchant(accountId, ticketId);
        if (result == null) {
            throw SupportBusinessException.notFound(
                    "TICKET_NOT_FOUND", "客服工单不存在");
        }
        return result;
    }

    /** 在开启本地事务前完成商户身份和跨服务门店归属校验。 */
    @Override
    public CustomerServiceTicketVO createForMerchant(CustomerServiceCreateDTO request) {
        var merchant = merchantAuthority.require();
        long accountId = SupportIds.parse(merchant.id(), "merchantAccountId");
        long shopId = SupportIds.parse(merchant.shopId(), "shopId");
        SupportRelatedContextGateway.RelatedIds related = relatedContext.resolveMerchant(
                shopId, request.orderId(), request.voucherId(),
                request.refundId(), request.redemptionId());
        CustomerServiceTicketVO result = creates.createMerchant(
                accountId, shopId, request, related);
        log.info("[平台客服] 商户创建工单，ticketId={}，merchantAccountId={}",
                result.id(), accountId);
        return result;
    }

    /** 游标读取商户公开消息，并单调推进当前账号的独立已读位置。 */
    @Override
    @Transactional
    public CustomerServiceMessagePageVO messagesForMerchant(
            long ticketId, Long beforeId, Long afterId, int limit) {
        long accountId = SupportIds.parse(
                merchantAuthority.require().id(), "merchantAccountId");
        if (!tickets.ownedByMerchant(accountId, ticketId)) {
            throw SupportBusinessException.notFound(
                    "TICKET_NOT_FOUND", "客服工单不存在");
        }
        if (beforeId != null && afterId != null) {
            throw SupportBusinessException.badRequest(
                    "MESSAGE_CURSOR_CONFLICT",
                    "before_message_id 与 after_message_id 不能同时使用");
        }
        CustomerServiceMessagePageVO result = tickets.merchantMessagePage(
                ticketId, beforeId, afterId, limit);
        if (!result.items().isEmpty()) {
            long newest = Long.parseLong(result.newestMessageId());
            tickets.advanceMerchantCursor(
                    identifiers.nextId(this).longValue(), ticketId, accountId, newest);
        }
        return result;
    }

    /** 追加商户公开回复，并保持单体等待商户状态和附件绑定语义。 */
    @Override
    @Transactional
    public CustomerServiceTicketVO replyForMerchant(
            long ticketId, CustomerServiceReplyDTO request) {
        long accountId = SupportIds.parse(
                merchantAuthority.require().id(), "merchantAccountId");
        SupportTicketRepository.TicketState state = tickets.lockMerchant(
                accountId, ticketId);
        if (state == null) {
            throw SupportBusinessException.notFound(
                    "TICKET_NOT_FOUND", "客服工单不存在");
        }
        String current = status(state.status());
        if ("CLOSED".equals(current)) {
            throw SupportBusinessException.conflict(
                    "TICKET_CLOSED", "已关闭工单不能继续修改");
        }
        String target = current;
        if (Set.of("WAITING_MERCHANT", "RESOLVED").contains(current)) {
            if (state.assigneeAdminId() == null) {
                throw SupportBusinessException.conflict(
                        "TICKET_NOT_CLAIMED", "工单尚未认领");
            }
            target = "CLAIMED";
        } else if (!Set.of("OPEN", "CLAIMED").contains(current)) {
            throw SupportBusinessException.conflict(
                    "TICKET_STATE_CONFLICT", "当前工单状态不能由申请人回复");
        }
        String type = request.messageType() == null || request.messageType().isBlank()
                ? "TEXT" : request.messageType().trim().toUpperCase(Locale.ROOT);
        if (!Set.of("TEXT", "IMAGE", "ATTACHMENT", "SYSTEM").contains(type)) {
            throw SupportBusinessException.badRequest(
                    "INVALID_MESSAGE_TYPE", "消息类型无效");
        }
        List<Long> attachments = attachmentIds(request.attachmentIds());
        LocalDateTime now = LocalDateTime.now(clock);
        long messageId = identifiers.nextId(this).longValue();
        tickets.insertMerchantMessage(
                messageId, ticketId, accountId, request.content().trim(), type);
        tickets.bindMerchantAttachments(
                ticketId, messageId, accountId, attachments, now);
        tickets.completeMerchantReply(ticketId, state.version(), target, now);
        log.info("[平台客服] 商户回复工单，ticketId={}，messageId={}，merchantAccountId={}",
                ticketId, messageId, accountId);
        return tickets.findMerchant(accountId, ticketId);
    }

    /** 游标读取公开消息，并使用单调更新避免并发旧请求回退已读位置。 */
    @Override
    @Transactional
    public CustomerServiceMessagePageVO messagesForConsumer(
            long ticketId, Long beforeId, Long afterId, int limit) {
        long userId = SupportIds.parse(authority.require().id(), "userId");
        if (!tickets.ownedByConsumer(userId, ticketId)) {
            throw SupportBusinessException.notFound(
                    "TICKET_NOT_FOUND", "客服工单不存在");
        }
        if (beforeId != null && afterId != null) {
            throw SupportBusinessException.badRequest(
                    "MESSAGE_CURSOR_CONFLICT",
                    "before_message_id 与 after_message_id 不能同时使用");
        }
        CustomerServiceMessagePageVO result = tickets.messagePage(
                ticketId, beforeId, afterId, limit);
        if (!result.items().isEmpty()) {
            long newest = Long.parseLong(result.newestMessageId());
            tickets.advanceConsumerCursor(
                    identifiers.nextId(this).longValue(), ticketId, userId, newest);
        }
        return result;
    }

    /** 严格按单体状态白名单关闭本人工单并建立七天重开期限。 */
    @Override
    @Transactional
    public CustomerServiceTicketVO closeForConsumer(long ticketId) {
        long userId = SupportIds.parse(authority.require().id(), "userId");
        SupportTicketRepository.TicketState state = locked(userId, ticketId);
        String current = status(state.status());
        if (!CONSUMER_CLOSABLE.contains(current)) {
            throw SupportBusinessException.conflict(
                    "INVALID_TICKET_TRANSITION",
                    "不允许从 " + current + " 切换到 CLOSED");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        tickets.closeLocked(ticketId, state.version(), now);
        log.info("[平台客服] 消费者关闭工单，ticketId={}，userId={}", ticketId, userId);
        return tickets.findConsumer(userId, ticketId);
    }

    /** 已解决工单可重开；已关闭工单仅在七天窗口内重开。 */
    @Override
    @Transactional
    public CustomerServiceTicketVO reopenForConsumer(long ticketId) {
        long userId = SupportIds.parse(authority.require().id(), "userId");
        SupportTicketRepository.TicketState state = locked(userId, ticketId);
        String current = status(state.status());
        if (!Set.of("RESOLVED", "CLOSED").contains(current)) {
            throw SupportBusinessException.conflict(
                    "TICKET_NOT_REOPENABLE", "当前工单状态不能重新打开");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        if ("CLOSED".equals(current) && (state.reopenDeadline() == null
                || state.reopenDeadline().isBefore(now))) {
            throw SupportBusinessException.conflict(
                    "TICKET_REOPEN_EXPIRED", "工单重新打开期限已过，请创建新工单");
        }
        String target = state.assigneeAdminId() == null ? "OPEN" : "CLAIMED";
        tickets.reopenLocked(ticketId, state.version(), target, now);
        log.info("[平台客服] 消费者重新打开工单，ticketId={}，from={}，to={}，userId={}",
                ticketId, current, target, userId);
        return tickets.findConsumer(userId, ticketId);
    }

    /** 追加消费者公开回复，并严格保持单体状态唤醒和附件绑定语义。 */
    @Override
    @Transactional
    public CustomerServiceTicketVO replyForConsumer(
            long ticketId, CustomerServiceReplyDTO request) {
        long userId = SupportIds.parse(authority.require().id(), "userId");
        SupportTicketRepository.TicketState state = locked(userId, ticketId);
        String current = status(state.status());
        if ("CLOSED".equals(current)) {
            throw SupportBusinessException.conflict(
                    "TICKET_CLOSED", "已关闭工单不能继续修改");
        }
        String target = current;
        if (Set.of("WAITING_CUSTOMER", "RESOLVED").contains(current)) {
            if (state.assigneeAdminId() == null) {
                throw SupportBusinessException.conflict(
                        "TICKET_NOT_CLAIMED", "工单尚未认领");
            }
            target = "CLAIMED";
        } else if (!Set.of("OPEN", "CLAIMED").contains(current)) {
            throw SupportBusinessException.conflict(
                    "TICKET_STATE_CONFLICT", "当前工单状态不能由申请人回复");
        }
        String type = request.messageType() == null || request.messageType().isBlank()
                ? "TEXT" : request.messageType().trim().toUpperCase(Locale.ROOT);
        if (!Set.of("TEXT", "IMAGE", "ATTACHMENT", "SYSTEM").contains(type)) {
            throw SupportBusinessException.badRequest(
                    "INVALID_MESSAGE_TYPE", "消息类型无效");
        }
        List<Long> attachments = attachmentIds(request.attachmentIds());
        LocalDateTime now = LocalDateTime.now(clock);
        long messageId = identifiers.nextId(this).longValue();
        tickets.insertConsumerMessage(
                messageId, ticketId, userId, request.content().trim(), type);
        tickets.bindConsumerAttachments(ticketId, messageId, userId, attachments, now);
        tickets.completeConsumerReply(ticketId, state.version(), target, now);
        log.info("[平台客服] 消费者回复工单，ticketId={}，messageId={}，userId={}",
                ticketId, messageId, userId);
        return tickets.findConsumer(userId, ticketId);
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

    private SupportTicketRepository.TicketState locked(long userId, long ticketId) {
        SupportTicketRepository.TicketState state = tickets.lockConsumer(userId, ticketId);
        if (state == null) {
            throw SupportBusinessException.notFound(
                    "TICKET_NOT_FOUND", "客服工单不存在");
        }
        return state;
    }

    private String status(String value) {
        String normalized = value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("OPEN", "CLAIMED", "WAITING_CUSTOMER", "WAITING_MERCHANT",
                "WAITING_INTERNAL", "RESOLVED", "CLOSED").contains(normalized)) {
            throw SupportBusinessException.badRequest(
                    "INVALID_TICKET_STATUS", "工单状态无效");
        }
        return normalized;
    }
}
