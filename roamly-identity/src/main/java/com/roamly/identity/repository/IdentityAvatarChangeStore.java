package com.roamly.identity.repository;

import com.roamly.identity.exception.BusinessException;
import com.roamly.identity.mapper.UserMapper;
import com.roamly.identity.utils.converter.IdUtils;
import com.roamly.api.platform.UserAvatarBindingCommand;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** identity本地持久意图与租约栅栏；数据库锁从不跨越HTTP。 */
@Repository
public class IdentityAvatarChangeStore {
    private final JdbcTemplate jdbc;
    private final UserMapper users;
    private final TransactionTemplate transactions;
    public IdentityAvatarChangeStore(JdbcTemplate jdbc,UserMapper users,PlatformTransactionManager manager) {
        this.jdbc=jdbc;this.users=users;this.transactions=new TransactionTemplate(manager);
    }

    /** 先锁定存在用户再解析Long，提交可恢复意图后才能请求platform。 */
    public Change begin(Long userId,String mediaValue) {
        return transactions.execute(status->{
            var user=users.selectByIdForUpdate(userId);
            if(user==null) throw BusinessException.notFound("USER_NOT_FOUND","用户不存在");
            Long media=IdUtils.parse(mediaValue,"mediaId");
            Integer active=jdbc.queryForObject("SELECT COUNT(*) FROM user_avatar_change WHERE active_user_id=?",Integer.class,userId);
            if(active!=null&&active>0) throw unavailable();
            String operation=UUID.randomUUID().toString(),token=UUID.randomUUID().toString();
            jdbc.update("INSERT INTO user_avatar_change(operation_id,user_id,media_id,previous_media_id,previous_icon,stage,lease_token,lease_until) "
                    +"VALUES (?,?,?,?,?,'INTENT',?,CURRENT_TIMESTAMP(6)+INTERVAL 60 SECOND)",
                    operation,userId,media,user.getAvatarMediaId(),user.getIcon(),token);
            return new Change(operation,userId,media,user.getAvatarMediaId(),user.getIcon(),null,"INTENT",token,true);
        });
    }

    /** 读取本域已提交阶段，网络异常不能代替此权威判断。 */
    public Optional<Change> find(String operationId) { return find(operationId,false); }

    /** 用户快照与租约仍有效时，仅修改头像两列并原子推进本地提交事实。 */
    public Change commitLocal(Change expected,String storagePath) {
        return transactions.execute(status->{
            var user=users.selectByIdForUpdate(expected.userId());
            var state=owned(expected,"INTENT");
            if(user==null || !Objects.equals(user.getAvatarMediaId(),state.previousMediaId())
                    || !Objects.equals(user.getIcon(),state.previousIcon())) throw unavailable();
            int changed=jdbc.update("UPDATE `user` SET icon=?,avatar_media_id=? WHERE id=? AND avatar_media_id<=>? AND icon=?",
                    storagePath,state.mediaId(),state.userId(),state.previousMediaId(),state.previousIcon());
            if(changed!=1) throw unavailable();
            if(jdbc.update("UPDATE user_avatar_change SET storage_path=?,stage='LOCAL_COMMITTED' WHERE operation_id=? "
                    +"AND stage='INTENT' AND lease_token=? AND lease_until>CURRENT_TIMESTAMP(6)",storagePath,state.operationId(),state.leaseToken())!=1)
                throw unavailable();
            return find(state.operationId(),false).orElseThrow(IdentityAvatarChangeStore::unavailable);
        });
    }

    /** 只有尚未提交且仍持有租约的前台能进入取消阶段。 */
    public Optional<Change> abort(Change expected) {
        return transactions.execute(status->{
            users.selectByIdForUpdate(expected.userId());
            var found=find(expected.operationId(),true);
            if(found.isEmpty()) return Optional.empty();
            var state=found.get();
            if(!state.leaseToken().equals(expected.leaseToken())||!state.leaseValid()||!"INTENT".equals(state.stage())) return Optional.empty();
            jdbc.update("UPDATE user_avatar_change SET stage='ABORTING' WHERE operation_id=? AND stage='INTENT'",state.operationId());
            return find(state.operationId(),false);
        });
    }

    /** 收到匹配远端回执后才结束操作，终态保留历史。 */
    public void finish(Change change,boolean committed) {
        String from=committed?"LOCAL_COMMITTED":"ABORTING",to=committed?"DONE":"ABORTED";
        if(jdbc.update("UPDATE user_avatar_change SET stage=? WHERE operation_id=? AND lease_token=? AND stage=? AND lease_until>CURRENT_TIMESTAMP(6)",
                to,change.operationId(),change.leaseToken(),from)!=1) throw unavailable();
    }

    /** 失败请求不占满60秒，固定token的条件更新不能抢走新恢复者的租约。 */
    public void retrySoon(Change change) {
        jdbc.update("UPDATE user_avatar_change SET lease_until=CURRENT_TIMESTAMP(6) WHERE operation_id=? AND lease_token=? "
                +"AND stage IN ('INTENT','LOCAL_COMMITTED','ABORTING')",change.operationId(),change.leaseToken());
    }

    /** 每轮最多100个到期候选，不扫描已完成历史。 */
    public List<String> recoveryCandidates() {
        return jdbc.query("SELECT operation_id FROM user_avatar_change WHERE stage IN ('INTENT','LOCAL_COMMITTED','ABORTING') "
                +"AND lease_until<=CURRENT_TIMESTAMP(6) ORDER BY lease_until,operation_id LIMIT 100",(rs,row)->rs.getString(1));
    }

    /** 先用户后操作固定锁序；领取新token同时禁止未提交意图继续向前提交。 */
    public Optional<Change> claim(String operationId) {
        var candidate=find(operationId);
        if(candidate.isEmpty()) return Optional.empty();
        return transactions.execute(status->{
            users.selectByIdForUpdate(candidate.get().userId());
            String token=UUID.randomUUID().toString();
            int changed=jdbc.update("UPDATE user_avatar_change SET lease_token=?,lease_until=CURRENT_TIMESTAMP(6)+INTERVAL 60 SECOND,"
                    +"stage=IF(stage='INTENT','ABORTING',stage) WHERE operation_id=? AND lease_until<=CURRENT_TIMESTAMP(6) "
                    +"AND stage IN ('INTENT','LOCAL_COMMITTED','ABORTING')",token,operationId);
            return changed==1?find(operationId,false):Optional.empty();
        });
    }
    private Change owned(Change expected,String stage) {
        var state=find(expected.operationId(),true).orElseThrow(IdentityAvatarChangeStore::unavailable);
        if(!stage.equals(state.stage())||!state.leaseToken().equals(expected.leaseToken())||!state.leaseValid()) throw unavailable();
        return state;
    }
    private Optional<Change> find(String operationId,boolean lock) {
        return jdbc.query("SELECT operation_id,user_id,media_id,previous_media_id,previous_icon,storage_path,stage,lease_token,"
                +"lease_until>CURRENT_TIMESTAMP(6) AS lease_valid FROM user_avatar_change WHERE operation_id=?"+(lock?" FOR UPDATE":""),
                (rs,row)->new Change(rs.getString(1),rs.getLong(2),rs.getLong(3),
                    rs.getObject(4)==null?null:((Number)rs.getObject(4)).longValue(),rs.getString(5),rs.getString(6),rs.getString(7),rs.getString(8),rs.getBoolean(9)),
                operationId).stream().findFirst();
    }
    /** 构造头像恢复并发冲突使用的统一业务错误。 */
    public static BusinessException unavailable() { return new BusinessException(503,"AVATAR_CHANGE_UNAVAILABLE","头像操作正在恢复，请稍后重试"); }

    /** 头像自有事实与远端最小引用，不含账号私密字段。 */
    public record Change(String operationId,Long userId,Long mediaId,Long previousMediaId,String previousIcon,
                         String storagePath,String stage,String leaseToken,boolean leaseValid) {
        public UserAvatarBindingCommand command() {
            return new UserAvatarBindingCommand(operationId,userId.toString(),mediaId.toString(),previousMediaId==null?null:previousMediaId.toString());
        }
    }
}
