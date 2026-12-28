package com.roamly.support.repository;

import com.roamly.support.client.SupportRelatedContextGateway;
import com.roamly.support.exception.SupportBusinessException;
import com.roamly.support.utils.SupportIds;

import com.roamly.support.result.PageResult;
import com.roamly.support.vo.CustomerServiceAttachmentVO;
import com.roamly.support.vo.CustomerServiceMessageVO;
import com.roamly.support.vo.CustomerServiceMessagePageVO;
import com.roamly.support.vo.CustomerServiceQuickReplyVO;
import com.roamly.support.vo.CustomerServiceTagVO;
import com.roamly.support.vo.CustomerServiceTicketVO;
import com.roamly.support.vo.CustomerServiceTransferVO;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 读取support自有工单资料，并在本地事务中维护游标和工单生命周期。 */
@Repository
public class SupportTicketRepository {
    private static final String TICKET_COLUMNS = """
            id,ticket_no,type,status,priority,applicant_type,applicant_id,
            related_user_id,related_shop_id,order_id,voucher_id,refund_id,redemption_id,
            subject,description,assignee_admin_id,first_response_time,last_response_time,
            waiting_customer_since,waiting_merchant_since,resolved_time,closed_time,
            sla_deadline,sla_breached,has_internal_note,last_message_time,create_time,update_time
            """;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    public SupportTicketRepository(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** 插入消费者工单主事实；关联资源已在事务外由权威服务校验。 */
    public void insertConsumerTicket(long id, String ticketNo, String type, long userId,
            SupportRelatedContextGateway.RelatedIds related, String subject,
            String description, LocalDateTime now) {
        int inserted = jdbc.update("""
                INSERT INTO customer_service_ticket(
                    id,ticket_no,type,status,priority,applicant_type,applicant_id,
                    related_user_id,user_id,order_id,voucher_id,refund_id,redemption_id,
                    subject,description,created_by_type,created_by_id,last_message_time,
                    sla_deadline,sla_breached,has_internal_note,version)
                VALUES (?,?,?,'OPEN','NORMAL','CONSUMER',?,?,?, ?,?,?,?, ?,?,
                        'CONSUMER',?,?,?,0,0,0)
                """, id, ticketNo, type, userId, userId, userId,
                related.orderId(), related.voucherId(), related.refundId(), related.redemptionId(),
                subject, description, userId, now, now.plusHours(4));
        requireSingleMutation(inserted);
    }

    /** 插入商户账号工单主事实；关联资源已在事务外由权威服务校验。 */
    public void insertMerchantTicket(long id, String ticketNo, String type,
            long accountId, long shopId,
            SupportRelatedContextGateway.RelatedIds related, String subject,
            String description, LocalDateTime now) {
        int inserted = jdbc.update("""
                INSERT INTO customer_service_ticket(
                    id,ticket_no,type,status,priority,applicant_type,applicant_id,
                    related_shop_id,shop_id,order_id,voucher_id,refund_id,redemption_id,
                    subject,description,created_by_type,created_by_id,last_message_time,
                    sla_deadline,sla_breached,has_internal_note,version)
                VALUES (?,?,?,'OPEN','NORMAL','MERCHANT',?,?,?, ?,?,?,?, ?,?,
                        'MERCHANT',?,?,?,0,0,0)
                """, id, ticketNo, type, accountId, shopId, shopId,
                related.orderId(), related.voucherId(), related.refundId(), related.redemptionId(),
                subject, description, accountId, now, now.plusHours(4));
        requireSingleMutation(inserted);
    }

    /** 分页读取当前消费者作为申请人的工单，不读取其他服务数据库。 */
    public PageResult<CustomerServiceTicketVO> listConsumer(
            long userId, int page, int size) {
        return listApplicant("CONSUMER", userId, page, size);
    }

    /** 分页读取当前商户账号作为申请人的工单，不按门店扩大权限。 */
    public PageResult<CustomerServiceTicketVO> listMerchant(
            long accountId, int page, int size) {
        return listApplicant("MERCHANT", accountId, page, size);
    }

    /** 按单体固定队列、筛选和优先级顺序读取管理端工单。 */
    public PageResult<CustomerServiceTicketVO> listAdmin(long adminId, String queue,
            String status, String applicantType, Long tagId, int page, int size) {
        AdminFilter filter = adminFilter(adminId, queue, status, applicantType, tagId);
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM customer_service_ticket t"
                + filter.joins() + filter.where(), Long.class, filter.arguments().toArray());
        long offset = Math.multiplyExact((long) page - 1L, size);
        List<Object> arguments = new ArrayList<>(filter.arguments());
        arguments.add(size);
        arguments.add(offset);
        List<TicketRow> rows = jdbc.query("SELECT " + prefixedTicketColumns()
                + " FROM customer_service_ticket t" + filter.joins() + filter.where()
                + " ORDER BY t.sla_breached DESC,"
                + " CASE t.priority WHEN 'URGENT' THEN 0 WHEN 'HIGH' THEN 1"
                + " WHEN 'NORMAL' THEN 2 ELSE 3 END ASC,"
                + " t.sla_deadline ASC,t.last_message_time DESC LIMIT ? OFFSET ?",
                this::ticketRow, arguments.toArray());
        List<CustomerServiceTicketVO> items = rows.stream()
                .map(row -> view(row, "ADMIN", adminId, false)).toList();
        return new PageResult<>(items, page, size, total == null ? 0 : total);
    }

    private AdminFilter adminFilter(long adminId, String queue, String status,
            String applicantType, Long tagId) {
        StringBuilder joins = new StringBuilder();
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> arguments = new ArrayList<>();
        if (tagId != null) {
            joins.append(" JOIN customer_service_ticket_tag tt ON tt.ticket_id=t.id");
            where.append(" AND tt.tag_id=?");
            arguments.add(tagId);
        }
        switch (queue) {
            case "ALL" -> { }
            case "UNCLAIMED" -> where.append(" AND t.status='OPEN' AND t.assignee_admin_id IS NULL");
            case "MINE" -> {
                where.append(" AND t.assignee_admin_id=? AND t.status<>'CLOSED'");
                arguments.add(adminId);
            }
            case "SLA_BREACHED" -> where.append(
                    " AND t.sla_breached=1 AND t.status NOT IN ('RESOLVED','CLOSED')");
            case "HIGH_PRIORITY" -> where.append(
                    " AND t.priority IN ('URGENT','HIGH') AND t.status NOT IN ('RESOLVED','CLOSED')");
            case "REFUND" -> where.append(" AND (t.type='REFUND' OR t.refund_id IS NOT NULL)");
            default -> throw new IllegalArgumentException("Unsupported admin queue");
        }
        if (status != null) {
            where.append(" AND t.status=?");
            arguments.add(status);
        }
        if (applicantType != null) {
            where.append(" AND t.applicant_type=?");
            arguments.add(applicantType);
        }
        return new AdminFilter(joins.toString(), where.toString(), List.copyOf(arguments));
    }

    private String prefixedTicketColumns() {
        return TICKET_COLUMNS.lines().map(String::trim).filter(value -> !value.isEmpty())
                .flatMap(value -> java.util.Arrays.stream(value.split(",")))
                .map(String::trim).map(value -> "t." + value)
                .collect(java.util.stream.Collectors.joining(","));
    }

    private PageResult<CustomerServiceTicketVO> listApplicant(
            String applicantType, long applicantId, int page, int size) {
        Long total = jdbc.queryForObject("""
                SELECT COUNT(*) FROM customer_service_ticket
                WHERE applicant_type=? AND applicant_id=?
                """, Long.class, applicantType, applicantId);
        long offset = Math.multiplyExact((long) page - 1L, size);
        List<TicketRow> rows = jdbc.query("""
                SELECT %s FROM customer_service_ticket
                WHERE applicant_type=? AND applicant_id=?
                ORDER BY last_message_time DESC,id DESC LIMIT ? OFFSET ?
                """.formatted(TICKET_COLUMNS), this::ticketRow,
                applicantType, applicantId, size, offset);
        List<CustomerServiceTicketVO> items = rows.stream()
                .map(row -> view(row, applicantType, applicantId, false)).toList();
        return new PageResult<>(items, page, size, total == null ? 0 : total);
    }

    /** 读取当前消费者拥有的工单详情；越权与不存在均返回空。 */
    public CustomerServiceTicketVO findConsumer(long userId, long ticketId) {
        return findApplicant("CONSUMER", userId, ticketId);
    }

    /** 读取当前商户账号拥有的工单详情，不按门店共享工单。 */
    public CustomerServiceTicketVO findMerchant(long accountId, long ticketId) {
        return findApplicant("MERCHANT", accountId, ticketId);
    }

    private CustomerServiceTicketVO findApplicant(
            String applicantType, long applicantId, long ticketId) {
        List<TicketRow> rows = jdbc.query("""
                SELECT %s FROM customer_service_ticket
                WHERE id=? AND applicant_type=? AND applicant_id=? LIMIT 1
                """.formatted(TICKET_COLUMNS), this::ticketRow,
                ticketId, applicantType, applicantId);
        return rows.isEmpty() ? null
                : view(rows.getFirst(), applicantType, applicantId, true);
    }

    /** 管理端按主键读取任意工单，并包含内部消息和管理员未读数。 */
    public CustomerServiceTicketVO findAdmin(long adminId, long ticketId) {
        List<TicketRow> rows = jdbc.query("SELECT " + TICKET_COLUMNS
                        + " FROM customer_service_ticket WHERE id=? LIMIT 1",
                this::ticketRow, ticketId);
        return rows.isEmpty() ? null : view(rows.getFirst(), "ADMIN", adminId, true);
    }

    /** 判断客服工单是否存在，不泄露其他服务事实。 */
    public boolean exists(long ticketId) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM customer_service_ticket WHERE id=?",
                Long.class, ticketId);
        return count != null && count == 1;
    }

    /** 仅把未分配的开放工单原子推进为已认领。 */
    public boolean claimOpenTicket(long ticketId, long adminId) {
        return jdbc.update("""
                UPDATE customer_service_ticket
                SET assignee_admin_id=?,status='CLAIMED',
                    update_time=CURRENT_TIMESTAMP,version=version+1
                WHERE id=? AND assignee_admin_id IS NULL AND status='OPEN'
                """, adminId, ticketId) == 1;
    }

    /** 读取认领后的当前版本，供审计事件标识聚合顺序。 */
    public int currentVersion(long ticketId) {
        Integer value = jdbc.queryForObject(
                "SELECT version FROM customer_service_ticket WHERE id=?",
                Integer.class, ticketId);
        if (value == null) throw new IllegalStateException("Support ticket version missing");
        return value;
    }

    /** 写入只对管理员可见的系统消息。 */
    public void insertSystemMessage(long messageId, long ticketId,
            long operatorAdminId, String content) {
        int inserted = jdbc.update("""
                INSERT INTO customer_service_message(
                    id,ticket_id,sender_type,sender_id,visibility,message_type,content)
                VALUES (?,?,'SYSTEM',?,'INTERNAL','SYSTEM',?)
                """, messageId, ticketId, operatorAdminId, content);
        requireSingleMutation(inserted);
    }

    /** 对齐单体认领系统消息带来的内部备注和最后消息事实。 */
    public void completeClaimMessage(long ticketId, LocalDateTime now) {
        completeSystemMessage(ticketId, now);
    }

    /** 对齐单体系统消息对内部备注与最后消息时间的影响。 */
    public void completeSystemMessage(long ticketId, LocalDateTime now) {
        int updated = jdbc.update("""
                UPDATE customer_service_ticket
                SET has_internal_note=1,last_message_time=?,update_time=?
                WHERE id=?
                """, now, now, ticketId);
        requireSingleMutation(updated);
    }

    /** 在已加锁工单上推进人工状态，并同步维护等待、解决与关闭时间事实。 */
    public void completeAdminStatusTransition(long ticketId, int version,
            String target, Long claimAssignee, LocalDateTime now) {
        int updated = jdbc.update("""
                UPDATE customer_service_ticket
                SET status=?,assignee_admin_id=COALESCE(?,assignee_admin_id),
                    waiting_customer_since=CASE WHEN ?='WAITING_CUSTOMER' THEN ? ELSE NULL END,
                    waiting_merchant_since=CASE WHEN ?='WAITING_MERCHANT' THEN ? ELSE NULL END,
                    resolved_time=CASE WHEN ?='RESOLVED' THEN ?
                        WHEN ?='CLAIMED' THEN NULL ELSE resolved_time END,
                    closed_time=CASE WHEN ?='CLOSED' THEN ?
                        WHEN ?='CLAIMED' THEN NULL ELSE closed_time END,
                    reopen_deadline=CASE WHEN ?='CLOSED' THEN ?
                        WHEN ?='CLAIMED' THEN NULL ELSE reopen_deadline END,
                    update_time=?,version=version+1
                WHERE id=? AND version=?
                """, target, claimAssignee,
                target, now, target, now,
                target, now, target,
                target, now, target,
                target, now.plusDays(7), target,
                now, ticketId, version);
        requireSingleMutation(updated);
    }

    /** 归一为已认领状态并切换受理人，不覆盖任何历史转交记录。 */
    public void completeTransfer(long ticketId, int version,
            long targetAdminId, LocalDateTime now) {
        int updated = jdbc.update("""
                UPDATE customer_service_ticket
                SET assignee_admin_id=?,status='CLAIMED',
                    waiting_customer_since=NULL,waiting_merchant_since=NULL,
                    update_time=?,version=version+1
                WHERE id=? AND version=?
                """, targetAdminId, now, ticketId, version);
        requireSingleMutation(updated);
    }

    /** 追加原受理人、目标受理人、操作人和原因，记录只追加不更新。 */
    public void insertTransfer(long id, long ticketId, long fromAdminId,
            long toAdminId, long operatorAdminId, String reason) {
        int inserted = jdbc.update("""
                INSERT INTO customer_service_transfer(
                    id,ticket_id,from_admin_id,to_admin_id,operator_admin_id,reason)
                VALUES (?,?,?,?,?,?)
                """, id, ticketId, fromAdminId, toAdminId, operatorAdminId, reason);
        requireSingleMutation(inserted);
    }

    /** 按单体的创建时间、ID正序返回全部转交历史。 */
    public List<CustomerServiceTransferVO> listTransfers(long ticketId) {
        return jdbc.query("""
                SELECT id,ticket_id,from_admin_id,to_admin_id,operator_admin_id,
                       reason,create_time
                FROM customer_service_transfer
                WHERE ticket_id=? ORDER BY create_time,id
                """, (row, index) -> new CustomerServiceTransferVO(
                        Long.toString(row.getLong("id")),
                        Long.toString(row.getLong("ticket_id")),
                        Long.toString(row.getLong("from_admin_id")),
                        Long.toString(row.getLong("to_admin_id")),
                        Long.toString(row.getLong("operator_admin_id")),
                        row.getString("reason"), localTime(row, "create_time")), ticketId);
    }

    /** 返回启用标签字典，顺序与单体一致。 */
    public List<CustomerServiceTagVO> listEnabledTags() {
        return jdbc.query("""
                SELECT id,code,name,color FROM customer_service_tag
                WHERE enabled=1 ORDER BY id
                """, (row, index) -> new CustomerServiceTagVO(
                        Long.toString(row.getLong("id")), row.getString("code"),
                        row.getString("name"), row.getString("color")));
    }

    /** 统计请求集合中仍启用的标签，用于在删除旧关系前完整校验。 */
    public int countEnabledTags(List<Long> tagIds) {
        if (tagIds.isEmpty()) {
            return 0;
        }
        String placeholders = String.join(",", Collections.nCopies(tagIds.size(), "?"));
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM customer_service_tag"
                + " WHERE enabled=1 AND id IN (" + placeholders + ")",
                Long.class, tagIds.toArray());
        return Math.toIntExact(count == null ? 0 : count);
    }

    /** 删除工单当前标签关系；调用方负责事务和工单行锁。 */
    public void deleteTicketTags(long ticketId) {
        jdbc.update("DELETE FROM customer_service_ticket_tag WHERE ticket_id=?", ticketId);
    }

    /** 按请求顺序追加新的工单标签关系。 */
    public void insertTicketTag(long id, long ticketId, long tagId, long adminId) {
        int inserted = jdbc.update("""
                INSERT INTO customer_service_ticket_tag(
                    id,ticket_id,tag_id,created_by_admin_id)
                VALUES (?,?,?,?)
                """, id, ticketId, tagId, adminId);
        requireSingleMutation(inserted);
    }

    /** 返回团队模板和当前管理员个人模板，保持排序值与ID正序。 */
    public List<CustomerServiceQuickReplyVO> listQuickReplies(long adminId) {
        return jdbc.query("""
                SELECT id,title,content,scope,owner_admin_id,sort_order
                FROM customer_service_quick_reply
                WHERE enabled=1 AND (scope='TEAM'
                    OR (scope='PERSONAL' AND owner_admin_id=?))
                ORDER BY sort_order,id
                """, (row, index) -> new CustomerServiceQuickReplyVO(
                        Long.toString(row.getLong("id")), row.getString("title"),
                        row.getString("content"), row.getString("scope"),
                        SupportIds.format(nullableLong(row, "owner_admin_id")),
                        row.getInt("sort_order")), adminId);
    }

    /** 插入启用快捷回复模板。 */
    public void insertQuickReply(long id, String title, String content,
            String scope, Long ownerAdminId, int sortOrder) {
        int inserted = jdbc.update("""
                INSERT INTO customer_service_quick_reply(
                    id,title,content,scope,owner_admin_id,enabled,sort_order)
                VALUES (?,?,?,?,?,1,?)
                """, id, title, content, scope, ownerAdminId, sortOrder);
        requireSingleMutation(inserted);
    }

    /** 锁定快捷回复的删除授权最小事实。 */
    public QuickReplyRow lockQuickReply(long id) {
        List<QuickReplyRow> rows = jdbc.query("""
                SELECT scope,owner_admin_id,enabled
                FROM customer_service_quick_reply WHERE id=? FOR UPDATE
                """, (row, index) -> new QuickReplyRow(
                        row.getString("scope"), nullableLong(row, "owner_admin_id"),
                        row.getBoolean("enabled")), id);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 软删除快捷回复，已锁定行必须恰好修改一次。 */
    public void disableQuickReply(long id) {
        requireSingleMutation(jdbc.update("""
                UPDATE customer_service_quick_reply SET enabled=0 WHERE id=? AND enabled=1
                """, id));
    }

    /** 标记全部已过截止时间且尚未终结的工单为SLA超时。 */
    public int refreshSlaBreaches() {
        return jdbc.update("""
                UPDATE customer_service_ticket SET sla_breached=1
                WHERE sla_breached=0 AND sla_deadline<CURRENT_TIMESTAMP
                  AND status NOT IN ('RESOLVED','CLOSED')
                """);
    }

    /** 关闭已解决或等待申请人超过七天的工单，并建立七天重开窗口。 */
    public int closeIdleTickets() {
        return jdbc.update("""
                UPDATE customer_service_ticket
                SET status='CLOSED',closed_time=CURRENT_TIMESTAMP,
                    reopen_deadline=DATE_ADD(CURRENT_TIMESTAMP,INTERVAL 7 DAY),
                    version=version+1
                WHERE status IN ('RESOLVED','WAITING_CUSTOMER','WAITING_MERCHANT')
                  AND (last_message_time<=DATE_SUB(CURRENT_TIMESTAMP,INTERVAL 7 DAY)
                    OR update_time<=DATE_SUB(CURRENT_TIMESTAMP,INTERVAL 7 DAY))
                """);
    }

    /** 锁定管理端回复所需的工单最小状态。 */
    public AdminTicketState lockAdmin(long ticketId) {
        List<AdminTicketState> rows = jdbc.query("""
                SELECT status,applicant_type,assignee_admin_id,version
                FROM customer_service_ticket WHERE id=? FOR UPDATE
                """, (row, index) -> new AdminTicketState(
                        row.getString("status"), row.getString("applicant_type"),
                        nullableLong(row, "assignee_admin_id"), row.getInt("version")),
                ticketId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 写入管理员公开回复或内部备注。 */
    public void insertAdminMessage(long messageId, long ticketId, long adminId,
            String visibility, String content, String messageType) {
        int inserted = jdbc.update("""
                INSERT INTO customer_service_message(
                    id,ticket_id,sender_type,sender_id,visibility,message_type,content)
                VALUES (?,?,'ADMIN',?,?,?,?)
                """, messageId, ticketId, adminId, visibility, messageType, content);
        requireSingleMutation(inserted);
    }

    /** 原子绑定当前管理员在同一工单上传且仍有效的临时附件。 */
    public void bindAdminAttachments(long ticketId, long messageId, long adminId,
            List<Long> attachmentIds, LocalDateTime now) {
        for (Long attachmentId : attachmentIds) {
            int updated = jdbc.update("""
                    UPDATE customer_service_attachment
                    SET message_id=?,status='BOUND',bound_at=?,expires_at=NULL
                    WHERE id=? AND ticket_id=? AND status='TEMPORARY'
                      AND uploader_type='ADMIN' AND uploader_id=? AND expires_at>?
                    """, messageId, now, attachmentId, ticketId, adminId, now);
            if (updated != 1) {
                throw SupportBusinessException.conflict(
                        "ATTACHMENT_BIND_CONFLICT", "附件不存在、已过期或已绑定");
            }
        }
    }

    /** 内部备注只更新备注标志、最后消息时间和聚合版本。 */
    public void completeAdminInternalNote(long ticketId, int version,
            LocalDateTime now) {
        int updated = jdbc.update("""
                UPDATE customer_service_ticket
                SET has_internal_note=1,last_message_time=?,update_time=?,version=version+1
                WHERE id=? AND version=?
                """, now, now, ticketId, version);
        requireSingleMutation(updated);
    }

    /** 公开回复推进申请人等待状态并固定首次响应时间。 */
    public void completeAdminPublicReply(long ticketId, int version,
            String target, LocalDateTime now) {
        int updated = jdbc.update("""
                UPDATE customer_service_ticket
                SET status=?,first_response_time=COALESCE(first_response_time,?),
                    last_response_time=?,last_message_time=?,
                    waiting_customer_since=CASE WHEN ?='WAITING_CUSTOMER' THEN ? ELSE NULL END,
                    waiting_merchant_since=CASE WHEN ?='WAITING_MERCHANT' THEN ? ELSE NULL END,
                    update_time=?,version=version+1
                WHERE id=? AND version=?
                """, target, now, now, now,
                target, now, target, now, now, ticketId, version);
        requireSingleMutation(updated);
    }

    /** 判断工单是否严格属于当前消费者申请人。 */
    public boolean ownedByConsumer(long userId, long ticketId) {
        Long count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM customer_service_ticket
                WHERE id=? AND applicant_type='CONSUMER' AND applicant_id=?
                """, Long.class, ticketId, userId);
        return count != null && count == 1;
    }

    /** 判断工单是否严格属于当前商户申请账号。 */
    public boolean ownedByMerchant(long accountId, long ticketId) {
        Long count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM customer_service_ticket
                WHERE id=? AND applicant_type='MERCHANT' AND applicant_id=?
                """, Long.class, ticketId, accountId);
        return count != null && count == 1;
    }

    /** 保存platform已成功写入对象后的临时附件元数据。 */
    public void insertTemporaryAttachment(long id, long ticketId,
            String uploaderType, long uploaderId, String objectKey, String bucketName,
            String originalFilename, String mimeType, long byteSize) {
        int inserted = jdbc.update("""
                INSERT INTO customer_service_attachment(
                    id,ticket_id,status,uploader_type,uploader_id,object_key,bucket_name,
                    original_filename,mime_type,byte_size,expires_at)
                VALUES (?,?,'TEMPORARY',?,?,?,?,?,?,?,
                        DATE_ADD(CURRENT_TIMESTAMP,INTERVAL 24 HOUR))
                """, id, ticketId, uploaderType, uploaderId, objectKey, bucketName,
                originalFilename, mimeType, byteSize);
        requireSingleMutation(inserted);
    }

    /** 读取指定工单内的附件及其绑定消息可见性。 */
    public AttachmentRow findAttachment(long ticketId, long attachmentId) {
        List<AttachmentRow> rows = jdbc.query("""
                SELECT a.id,a.ticket_id,a.message_id,a.status,a.uploader_type,a.uploader_id,
                       a.object_key,a.bucket_name,a.original_filename,a.mime_type,a.byte_size,
                       m.visibility AS message_visibility
                FROM customer_service_attachment a
                LEFT JOIN customer_service_message m ON m.id=a.message_id AND m.ticket_id=a.ticket_id
                WHERE a.id=? AND a.ticket_id=?
                  AND ((a.status='TEMPORARY' AND a.expires_at>CURRENT_TIMESTAMP AND a.message_id IS NULL)
                       OR (a.status='BOUND' AND m.id IS NOT NULL)) LIMIT 1
                """, (row, index) -> new AttachmentRow(
                        row.getLong("id"), row.getLong("ticket_id"),
                        nullableLong(row, "message_id"), row.getString("status"),
                        row.getString("uploader_type"), nullableLong(row, "uploader_id"),
                        row.getString("object_key"), row.getString("bucket_name"),
                        row.getString("original_filename"), row.getString("mime_type"),
                        row.getLong("byte_size"), row.getString("message_visibility")),
                attachmentId, ticketId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 只把当前上传者拥有的临时附件推进为已删除。 */
    public boolean markTemporaryAttachmentDeleted(long ticketId, long attachmentId,
            String uploaderType, long uploaderId) {
        return jdbc.update("""
                UPDATE customer_service_attachment
                SET status='DELETED',deleted_at=CURRENT_TIMESTAMP,cleanup_after=CURRENT_TIMESTAMP
                WHERE id=? AND ticket_id=? AND status='TEMPORARY' AND message_id IS NULL AND bound_at IS NULL
                  AND uploader_type=? AND uploader_id=?
                """, attachmentId, ticketId, uploaderType, uploaderId) == 1;
    }

    /** 锁定当前消费者拥有的工单状态；越权与不存在均返回空。 */
    public TicketState lockConsumer(long userId, long ticketId) {
        List<TicketState> rows = jdbc.query("""
                SELECT status,assignee_admin_id,reopen_deadline,version
                FROM customer_service_ticket
                WHERE id=? AND applicant_type='CONSUMER' AND applicant_id=?
                FOR UPDATE
                """, (row, index) -> new TicketState(
                        row.getString("status"), nullableLong(row, "assignee_admin_id"),
                        localTime(row, "reopen_deadline"), row.getInt("version")),
                ticketId, userId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 锁定当前商户账号拥有的工单状态；越权与不存在均返回空。 */
    public TicketState lockMerchant(long accountId, long ticketId) {
        List<TicketState> rows = jdbc.query("""
                SELECT status,assignee_admin_id,reopen_deadline,version
                FROM customer_service_ticket
                WHERE id=? AND applicant_type='MERCHANT' AND applicant_id=?
                FOR UPDATE
                """, (row, index) -> new TicketState(
                        row.getString("status"), nullableLong(row, "assignee_admin_id"),
                        localTime(row, "reopen_deadline"), row.getInt("version")),
                ticketId, accountId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 将已锁定工单关闭并建立七天重开窗口。 */
    public void closeLocked(long ticketId, int version, LocalDateTime now) {
        int updated = jdbc.update("""
                UPDATE customer_service_ticket
                SET status='CLOSED',waiting_customer_since=NULL,
                    waiting_merchant_since=NULL,closed_time=?,reopen_deadline=?,
                    update_time=?,version=version+1
                WHERE id=? AND version=?
                """, now, now.plusDays(7), now, ticketId, version);
        requireSingleMutation(updated);
    }

    /** 将已解决或有效关闭窗口内的工单重新打开。 */
    public void reopenLocked(long ticketId, int version, String target,
            LocalDateTime now) {
        int updated = jdbc.update("""
                UPDATE customer_service_ticket
                SET status=?,resolved_time=NULL,closed_time=NULL,reopen_deadline=NULL,
                    waiting_customer_since=NULL,waiting_merchant_since=NULL,
                    sla_deadline=?,sla_breached=0,update_time=?,version=version+1
                WHERE id=? AND version=?
                """, target, now.plusHours(4), now, ticketId, version);
        requireSingleMutation(updated);
    }

    /** 写入消费者公开消息。 */
    public void insertConsumerMessage(long messageId, long ticketId, long userId,
            String content, String messageType) {
        jdbc.update("""
                INSERT INTO customer_service_message(
                    id,ticket_id,sender_type,sender_id,visibility,message_type,content)
                VALUES (?,?,'CONSUMER',?,'PUBLIC',?,?)
                """, messageId, ticketId, userId, messageType, content);
    }

    /** 写入商户账号公开消息。 */
    public void insertMerchantMessage(long messageId, long ticketId, long accountId,
            String content, String messageType) {
        jdbc.update("""
                INSERT INTO customer_service_message(
                    id,ticket_id,sender_type,sender_id,visibility,message_type,content)
                VALUES (?,?,'MERCHANT',?,'PUBLIC',?,?)
                """, messageId, ticketId, accountId, messageType, content);
    }

    /** 原子绑定当前消费者在同一工单上传且仍有效的临时附件。 */
    public void bindConsumerAttachments(long ticketId, long messageId, long userId,
            List<Long> attachmentIds, LocalDateTime now) {
        for (Long attachmentId : attachmentIds) {
            int updated = jdbc.update("""
                    UPDATE customer_service_attachment
                    SET message_id=?,status='BOUND',bound_at=?,expires_at=NULL
                    WHERE id=? AND ticket_id=? AND status='TEMPORARY'
                      AND uploader_type='CONSUMER' AND uploader_id=? AND expires_at>?
                    """, messageId, now, attachmentId, ticketId, userId, now);
            if (updated != 1) {
                throw SupportBusinessException.conflict(
                        "ATTACHMENT_BIND_CONFLICT", "附件不存在、已过期或已绑定");
            }
        }
    }

    /** 原子绑定当前商户账号在同一工单上传且仍有效的临时附件。 */
    public void bindMerchantAttachments(long ticketId, long messageId, long accountId,
            List<Long> attachmentIds, LocalDateTime now) {
        for (Long attachmentId : attachmentIds) {
            int updated = jdbc.update("""
                    UPDATE customer_service_attachment
                    SET message_id=?,status='BOUND',bound_at=?,expires_at=NULL
                    WHERE id=? AND ticket_id=? AND status='TEMPORARY'
                      AND uploader_type='MERCHANT' AND uploader_id=? AND expires_at>?
                    """, messageId, now, attachmentId, ticketId, accountId, now);
            if (updated != 1) {
                throw SupportBusinessException.conflict(
                        "ATTACHMENT_BIND_CONFLICT", "附件不存在、已过期或已绑定");
            }
        }
    }

    /** 完成回复后的工单状态、等待字段、最后消息时间和版本推进。 */
    public void completeConsumerReply(long ticketId, int version, String target,
            LocalDateTime now) {
        int updated = jdbc.update("""
                UPDATE customer_service_ticket
                SET status=?,resolved_time=CASE WHEN ?='CLAIMED' THEN NULL ELSE resolved_time END,
                    last_message_time=?,waiting_customer_since=NULL,
                    waiting_merchant_since=NULL,update_time=?,version=version+1
                WHERE id=? AND version=?
                """, target, target, now, now, ticketId, version);
        requireSingleMutation(updated);
    }

    /** 完成商户回复后的工单状态、等待字段、最后消息时间和版本推进。 */
    public void completeMerchantReply(long ticketId, int version, String target,
            LocalDateTime now) {
        int updated = jdbc.update("""
                UPDATE customer_service_ticket
                SET status=?,resolved_time=CASE WHEN ?='CLAIMED' THEN NULL ELSE resolved_time END,
                    last_message_time=?,waiting_customer_since=NULL,
                    waiting_merchant_since=NULL,update_time=?,version=version+1
                WHERE id=? AND version=?
                """, target, target, now, now, ticketId, version);
        requireSingleMutation(updated);
    }

    /** 按单体游标语义读取公开消息，最终始终按ID正序返回。 */
    public CustomerServiceMessagePageVO messagePage(
            long ticketId, Long beforeId, Long afterId, int limit) {
        return messagePage(ticketId, beforeId, afterId, limit, "CONSUMER");
    }

    private CustomerServiceMessagePageVO messagePage(
            long ticketId, Long beforeId, Long afterId, int limit,
            String readerType) {
        String cursor = beforeId != null ? " AND id<?"
                : afterId != null ? " AND id>?" : "";
        String visibility = "ADMIN".equals(readerType)
                ? "" : " AND visibility='PUBLIC'";
        boolean ascending = afterId != null;
        List<Object> arguments = new ArrayList<>();
        arguments.add(ticketId);
        if (beforeId != null) {
            arguments.add(beforeId);
        } else if (afterId != null) {
            arguments.add(afterId);
        }
        arguments.add(limit + 1);
        List<MessageRow> fetched = new ArrayList<>(jdbc.query("""
                SELECT id,ticket_id,sender_type,sender_id,visibility,message_type,
                       content,create_time
                FROM customer_service_message
                WHERE ticket_id=?%s%s
                ORDER BY id %s LIMIT ?
                """.formatted(visibility, cursor, ascending ? "ASC" : "DESC"),
                this::messageRow, arguments.toArray()));
        boolean hasMore = fetched.size() > limit;
        if (hasMore) {
            fetched.removeLast();
        }
        if (!ascending) {
            Collections.reverse(fetched);
        }
        List<CustomerServiceMessageVO> items = fetched.stream()
                .map(message -> messageView(message, ticketId, readerType)).toList();
        return new CustomerServiceMessagePageVO(items,
                fetched.isEmpty() ? null : Long.toString(fetched.getFirst().id()),
                fetched.isEmpty() ? null : Long.toString(fetched.getLast().id()),
                hasMore);
    }

    /** 按单体游标语义读取商户公开消息。 */
    public CustomerServiceMessagePageVO merchantMessagePage(
            long ticketId, Long beforeId, Long afterId, int limit) {
        return messagePage(ticketId, beforeId, afterId, limit, "MERCHANT");
    }

    /** 管理员读取公开、内部备注和系统消息。 */
    public CustomerServiceMessagePageVO adminMessagePage(
            long ticketId, Long beforeId, Long afterId, int limit) {
        return messagePage(ticketId, beforeId, afterId, limit, "ADMIN");
    }

    /** 幂等单调推进消费者已读游标，旧并发请求不能覆盖新位置。 */
    public void advanceConsumerCursor(
            long id, long ticketId, long userId, long messageId) {
        jdbc.update("""
                INSERT INTO customer_service_read_cursor(
                    id,ticket_id,reader_type,reader_id,last_read_message_id)
                VALUES (?,?,'CONSUMER',?,?)
                ON DUPLICATE KEY UPDATE
                    last_read_message_id=GREATEST(
                        last_read_message_id,VALUES(last_read_message_id)),
                    update_time=CURRENT_TIMESTAMP
                """, id, ticketId, userId, messageId);
    }

    /** 幂等单调推进商户账号已读游标。 */
    public void advanceMerchantCursor(
            long id, long ticketId, long accountId, long messageId) {
        jdbc.update("""
                INSERT INTO customer_service_read_cursor(
                    id,ticket_id,reader_type,reader_id,last_read_message_id)
                VALUES (?,?,'MERCHANT',?,?)
                ON DUPLICATE KEY UPDATE
                    last_read_message_id=GREATEST(
                        last_read_message_id,VALUES(last_read_message_id)),
                    update_time=CURRENT_TIMESTAMP
                """, id, ticketId, accountId, messageId);
    }

    /** 幂等单调推进当前管理员的独立已读游标。 */
    public void advanceAdminCursor(
            long id, long ticketId, long adminId, long messageId) {
        jdbc.update("""
                INSERT INTO customer_service_read_cursor(
                    id,ticket_id,reader_type,reader_id,last_read_message_id)
                VALUES (?,?,'ADMIN',?,?)
                ON DUPLICATE KEY UPDATE
                    last_read_message_id=GREATEST(
                        last_read_message_id,VALUES(last_read_message_id)),
                    update_time=CURRENT_TIMESTAMP
                """, id, ticketId, adminId, messageId);
    }

    private CustomerServiceTicketVO view(TicketRow ticket, String readerType, long readerId,
            boolean includeMessages) {
        List<CustomerServiceMessageVO> messages = includeMessages
                ? latestMessages(ticket.id(), readerType) : List.of();
        boolean breached = ticket.slaBreached()
                || (ticket.slaDeadline() != null
                && ticket.slaDeadline().isBefore(LocalDateTime.now(clock))
                && !List.of("RESOLVED", "CLOSED").contains(ticket.status()));
        return new CustomerServiceTicketVO(
                Long.toString(ticket.id()), ticket.ticketNo(), ticket.type(),
                ticket.status(), ticket.priority(), ticket.applicantType(),
                Long.toString(ticket.applicantId()), SupportIds.format(ticket.relatedUserId()),
                SupportIds.format(ticket.relatedShopId()), SupportIds.format(ticket.orderId()),
                SupportIds.format(ticket.voucherId()), SupportIds.format(ticket.refundId()),
                SupportIds.format(ticket.redemptionId()), ticket.subject(), ticket.description(),
                SupportIds.format(ticket.assigneeAdminId()), ticket.firstResponseTime(),
                ticket.lastResponseTime(), ticket.waitingCustomerSince(),
                ticket.waitingMerchantSince(), ticket.resolvedTime(), ticket.closedTime(),
                ticket.slaDeadline(), breached, ticket.hasInternalNote(),
                unread(ticket.id(), readerType, readerId),
                ticket.lastMessageTime(), ticket.createTime(),
                ticket.updateTime(), tags(ticket.id()), messages);
    }

    private int unread(long ticketId, String readerType, long readerId) {
        List<Long> cursors = jdbc.query("""
                SELECT last_read_message_id FROM customer_service_read_cursor
                WHERE ticket_id=? AND reader_type=? AND reader_id=? LIMIT 1
                """, (row, index) -> row.getLong(1),
                ticketId, readerType, readerId);
        String cursorClause = cursors.isEmpty() ? "" : " AND id>?";
        Object[] arguments = cursors.isEmpty()
                ? new Object[] {ticketId, readerType, readerId}
                : new Object[] {ticketId, readerType, readerId, cursors.getFirst()};
        String visibility = "ADMIN".equals(readerType) ? "" : " AND visibility='PUBLIC'";
        Long count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM customer_service_message
                WHERE ticket_id=?%s
                  AND (sender_type<>? OR sender_id<>?)%s
                """.formatted(visibility, cursorClause), Long.class, arguments);
        return Math.toIntExact(count == null ? 0 : count);
    }

    private List<CustomerServiceTagVO> tags(long ticketId) {
        return jdbc.query("""
                SELECT t.id,t.code,t.name,t.color
                FROM customer_service_ticket_tag tt
                JOIN customer_service_tag t ON t.id=tt.tag_id
                WHERE tt.ticket_id=? ORDER BY tt.id
                """, (row, index) -> new CustomerServiceTagVO(
                        Long.toString(row.getLong("id")), row.getString("code"),
                        row.getString("name"), row.getString("color")), ticketId);
    }

    private List<CustomerServiceMessageVO> latestMessages(
            long ticketId, String readerType) {
        String visibility = "ADMIN".equals(readerType) ? "" : " AND visibility='PUBLIC'";
        List<MessageRow> fetched = new ArrayList<>(jdbc.query("""
                SELECT id,ticket_id,sender_type,sender_id,visibility,message_type,
                       content,create_time
                FROM customer_service_message
                WHERE ticket_id=?%s
                ORDER BY id DESC LIMIT 20
                """.formatted(visibility), this::messageRow, ticketId));
        Collections.reverse(fetched);
        return fetched.stream()
                .map(message -> messageView(message, ticketId, readerType)).toList();
    }

    private CustomerServiceMessageVO messageView(
            MessageRow message, long ticketId, String readerType) {
        return new CustomerServiceMessageVO(
                Long.toString(message.id()), Long.toString(message.ticketId()),
                message.senderType(), SupportIds.format(message.senderId()),
                message.visibility(), message.messageType(), message.content(),
                message.createTime(), attachments(message.id(), ticketId, readerType));
    }

    private List<CustomerServiceAttachmentVO> attachments(
            long messageId, long ticketId, String readerType) {
        return jdbc.query("""
                SELECT id,ticket_id,message_id,status,original_filename,mime_type,byte_size
                FROM customer_service_attachment
                WHERE message_id=? AND status='BOUND' ORDER BY id
                """, (row, index) -> {
                    long id = row.getLong("id");
                    return new CustomerServiceAttachmentVO(
                            Long.toString(id), Long.toString(row.getLong("ticket_id")),
                            Long.toString(row.getLong("message_id")), row.getString("status"),
                            row.getString("original_filename"), row.getString("mime_type"),
                            row.getLong("byte_size"),
                            ("ADMIN".equals(readerType)
                                    ? "/v1/admin/customer-service/tickets/"
                                    : "MERCHANT".equals(readerType)
                                            ? "/v1/merchant/customer-service/tickets/"
                                            : "/v1/users/me/customer-service/tickets/") + ticketId
                                    + "/attachments/" + id + "/content");
                }, messageId);
    }

    private TicketRow ticketRow(ResultSet row, int index) throws SQLException {
        return new TicketRow(row.getLong("id"), row.getString("ticket_no"),
                row.getString("type"), row.getString("status"), row.getString("priority"),
                row.getString("applicant_type"), row.getLong("applicant_id"),
                nullableLong(row, "related_user_id"), nullableLong(row, "related_shop_id"),
                nullableLong(row, "order_id"), nullableLong(row, "voucher_id"),
                nullableLong(row, "refund_id"), nullableLong(row, "redemption_id"),
                row.getString("subject"), row.getString("description"),
                nullableLong(row, "assignee_admin_id"),
                localTime(row, "first_response_time"), localTime(row, "last_response_time"),
                localTime(row, "waiting_customer_since"),
                localTime(row, "waiting_merchant_since"), localTime(row, "resolved_time"),
                localTime(row, "closed_time"), localTime(row, "sla_deadline"),
                row.getBoolean("sla_breached"), row.getBoolean("has_internal_note"),
                localTime(row, "last_message_time"), localTime(row, "create_time"),
                localTime(row, "update_time"));
    }

    private MessageRow messageRow(ResultSet row, int index) throws SQLException {
        return new MessageRow(row.getLong("id"), row.getLong("ticket_id"),
                row.getString("sender_type"), nullableLong(row, "sender_id"),
                row.getString("visibility"), row.getString("message_type"),
                row.getString("content"), localTime(row, "create_time"));
    }

    private Long nullableLong(ResultSet row, String column) throws SQLException {
        return row.getObject(column, Long.class);
    }

    private LocalDateTime localTime(ResultSet row, String column) throws SQLException {
        return row.getObject(column, LocalDateTime.class);
    }

    private void requireSingleMutation(int updated) {
        if (updated != 1) {
            throw new IllegalStateException("Locked support ticket mutation lost");
        }
    }

    private record TicketRow(long id, String ticketNo, String type, String status,
            String priority, String applicantType, long applicantId, Long relatedUserId,
            Long relatedShopId, Long orderId, Long voucherId, Long refundId,
            Long redemptionId, String subject, String description, Long assigneeAdminId,
            LocalDateTime firstResponseTime, LocalDateTime lastResponseTime,
            LocalDateTime waitingCustomerSince, LocalDateTime waitingMerchantSince,
            LocalDateTime resolvedTime, LocalDateTime closedTime, LocalDateTime slaDeadline,
            boolean slaBreached, boolean hasInternalNote, LocalDateTime lastMessageTime,
            LocalDateTime createTime, LocalDateTime updateTime) {}

    private record MessageRow(long id, long ticketId, String senderType, Long senderId,
            String visibility, String messageType, String content,
            LocalDateTime createTime) {}

    private record AdminFilter(String joins, String where, List<Object> arguments) {}

    /** 已加锁工单执行状态机所需的最小事实。 */
    public record TicketState(String status, Long assigneeAdminId,
            LocalDateTime reopenDeadline, int version) {}

    /** 管理员回复状态机所需的已锁定最小事实。 */
    public record AdminTicketState(String status, String applicantType,
            Long assigneeAdminId, int version) {}

    /** 快捷回复删除授权所需的已锁定最小事实。 */
    public record QuickReplyRow(String scope, Long ownerAdminId, boolean enabled) {}

    /** 附件权限与对象读取所需的support本地最小事实。 */
    public record AttachmentRow(long id, long ticketId, Long messageId, String status,
            String uploaderType, Long uploaderId, String objectKey, String bucketName,
            String originalFilename, String mimeType, long byteSize,
            String messageVisibility) {}
}
