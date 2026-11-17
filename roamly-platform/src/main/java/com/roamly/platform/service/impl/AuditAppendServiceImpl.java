package com.roamly.platform.service.impl;

import com.roamly.platform.service.AuditAppendService;

import com.roamly.platform.exception.BusinessException;
import com.roamly.platform.repository.AuditAppendRepository;

import com.roamly.api.platform.AuditAppendCommand;
import com.roamly.api.platform.AuditReceipt;
import com.roamly.infrastructure.event.JdbcCommandDeduplication;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

/** 以自有库事务原子保存审计与回执，使用规范字段序列生成指纹。 */
@Service
public class AuditAppendServiceImpl implements AuditAppendService {
    private static final Set<String> IDENTITY_ACTIONS=Set.of("ADMIN_LOGIN","ADMIN_LOGOUT","ADMIN_PASSWORD_CHANGE",
        "ADMIN_USER_CREATE","ADMIN_USER_UPDATE","ADMIN_USER_ACTIVATE","ADMIN_USER_DISABLE","ADMIN_PASSWORD_RESET");
    private static final Set<String> MERCHANT_APPLICATION_ACTIONS=Set.of(
        "MERCHANT_APPLICATION_SENSITIVE_VIEWED",
        "MERCHANT_APPLICATION_APPROVED",
        "MERCHANT_APPLICATION_REJECTED");
    private static final Set<String> MERCHANT_SHOP_ACTIONS=Set.of("SHOP_SUSPENDED","SHOP_ACTIVATED");
    private static final Set<String> PRODUCT_MERCHANT_ACTIONS = Set.of(
            "MERCHANT_VOUCHER_DRAFT_CREATED", "MERCHANT_VOUCHER_DRAFT_UPDATED",
            "MERCHANT_VOUCHER_DRAFT_DELETED", "MERCHANT_VOUCHER_DRAFT_COPIED",
            "MERCHANT_VOUCHER_SUBMITTED", "MERCHANT_VOUCHER_OFF_SALE");
    private static final Set<String> PRODUCT_ADMIN_ACTIONS = Set.of(
            "VOUCHER_PLATFORM_SUBSIDY_UPDATED", "VOUCHER_APPROVED", "VOUCHER_REJECTED");
    private static final Set<String> SUPPORT_ADMIN_ACTIONS = Set.of(
            "CUSTOMER_SERVICE_TICKET_CLAIMED", "CUSTOMER_SERVICE_REPLY_CREATED",
            "CUSTOMER_SERVICE_INTERNAL_NOTE_CREATED", "CUSTOMER_SERVICE_STATUS_CHANGED",
            "CUSTOMER_SERVICE_TICKET_TRANSFERRED", "CUSTOMER_SERVICE_TAGS_REPLACED");
    private static final Set<String> SUPPORT_QUICK_REPLY_ACTIONS = Set.of(
            "CUSTOMER_SERVICE_QUICK_REPLY_CREATED",
            "CUSTOMER_SERVICE_QUICK_REPLY_DELETED");
    private final JdbcCommandDeduplication dedup;
    private final AuditAppendRepository repository;
    private final JsonMapper json=JsonMapper.builder().build();
    public AuditAppendServiceImpl(JdbcTemplate jdbc,PlatformTransactionManager manager,AuditAppendRepository repository) {
        this.dedup=new JdbcCommandDeduplication(jdbc,manager);this.repository=repository;
    }

    /** 调用方只能写本领域白名单动作和对象；生产端停用或登出后仍可提交已完成的事实。 */
    @Override public AuditReceipt append(String caller,String key,AuditAppendCommand command) {
        boolean allowed=switch(caller) {
            case "roamly-identity","roamly-audit-verification" ->
                "ADMIN".equals(command.actorType()) && IDENTITY_ACTIONS.contains(command.action())
                    && "ADMIN_USER".equals(command.objectType());
            case "roamly-merchant" -> "ADMIN".equals(command.actorType()) && merchantActionAllowed(command);
            case "roamly-product" -> productActionAllowed(command);
            case "roamly-trade" -> tradeActionAllowed(command);
            case "roamly-support" -> supportActionAllowed(command);
            default -> false;
        };
        if(!allowed) throw BusinessException.forbidden("AUDIT_ACTION_DENIED","调用服务无权记录该领域动作");
        try { if(command.actorId()!=null) Long.parseLong(command.actorId()); }
        catch(NumberFormatException exception) { throw BusinessException.badRequest("INVALID_AUDIT_ACTOR","操作者ID超出Long范围"); }
        try {
            String fingerprint=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsString(command).getBytes(StandardCharsets.UTF_8)));
            var result=dedup.execute(caller,"AUDIT_APPEND",key,fingerprint,()->json.valueToTree(new AuditReceipt(repository.append(command))));
            return new AuditReceipt(result.path("auditId").asString());
        } catch(JdbcCommandDeduplication.FingerprintConflict exception) {
            throw BusinessException.conflict("AUDIT_IDEMPOTENCY_CONFLICT","幂等键已用于不同审计事实");
        } catch(NoSuchAlgorithmException exception) { throw new IllegalStateException(exception); }
    }

    private static boolean merchantActionAllowed(AuditAppendCommand command) {
        return (MERCHANT_APPLICATION_ACTIONS.contains(command.action())
            && "MERCHANT_APPLICATION".equals(command.objectType()))
            || (MERCHANT_SHOP_ACTIONS.contains(command.action()) && "SHOP".equals(command.objectType()));
    }

    static boolean productActionAllowed(AuditAppendCommand command) {
        return "VOUCHER_PRODUCT".equals(command.objectType())
                && (("MERCHANT".equals(command.actorType())
                        && PRODUCT_MERCHANT_ACTIONS.contains(command.action()))
                    || ("ADMIN".equals(command.actorType())
                        && PRODUCT_ADMIN_ACTIONS.contains(command.action())));
    }

    static boolean tradeActionAllowed(AuditAppendCommand command) {
        return "MERCHANT".equals(command.actorType())
                && "REDEMPTION_NOTE_UPDATED".equals(command.action())
                && "VOUCHER_REDEMPTION".equals(command.objectType());
    }

    static boolean supportActionAllowed(AuditAppendCommand command) {
        return "ADMIN".equals(command.actorType())
                && (("CUSTOMER_SERVICE_TICKET".equals(command.objectType())
                        && SUPPORT_ADMIN_ACTIONS.contains(command.action()))
                    || ("CUSTOMER_SERVICE_QUICK_REPLY".equals(command.objectType())
                        && SUPPORT_QUICK_REPLY_ACTIONS.contains(command.action())));
    }
}
