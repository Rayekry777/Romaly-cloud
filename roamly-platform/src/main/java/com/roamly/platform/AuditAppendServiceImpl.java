package com.roamly.platform;

import com.roamly.api.platform.*;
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
    private static final Set<String> ACTIONS=Set.of("ADMIN_LOGIN","ADMIN_LOGOUT","ADMIN_PASSWORD_CHANGE",
        "ADMIN_USER_CREATE","ADMIN_USER_UPDATE","ADMIN_USER_ACTIVATE","ADMIN_USER_DISABLE","ADMIN_PASSWORD_RESET");
    private final JdbcCommandDeduplication dedup;
    private final AuditAppendRepository repository;
    private final JsonMapper json=JsonMapper.builder().build();
    public AuditAppendServiceImpl(JdbcTemplate jdbc,PlatformTransactionManager manager,AuditAppendRepository repository) {
        this.dedup=new JdbcCommandDeduplication(jdbc,manager);this.repository=repository;
    }

    /** 身份域范围不可写商户/交易审计；生产端停用或登出后仍可提交已完成的事实。 */
    @Override public AuditReceipt append(String caller,String key,AuditAppendCommand command) {
        if(!ACTIONS.contains(command.action())) throw BusinessException.forbidden("AUDIT_ACTION_DENIED","调用服务无权记录该领域动作");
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
}
