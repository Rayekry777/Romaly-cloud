package com.roamly.platform.repository;

import com.roamly.platform.exception.BusinessException;

import com.roamly.api.platform.UserAvatarBindingCommand;
import com.roamly.api.platform.UserAvatarBindingSnapshot;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** platform自有头像操作历史及媒体条件更新，调用方负责短事务边界。 */
@Repository
public class UserAvatarMediaRepository {
    private final JdbcTemplate jdbc;
    public UserAvatarMediaRepository(JdbcTemplate jdbc) { this.jdbc=jdbc; }

    /** 固定操作历史可加锁读取，取消墓碑也保留完整引用。 */
    public Optional<State> find(String operationId,boolean lock) {
        return jdbc.query("SELECT operation_id,owner_user_id,media_id,previous_media_id,storage_path,original_expire_time,state "
                + "FROM media_user_avatar_binding WHERE operation_id=?"+(lock?" FOR UPDATE":""),
                (rs,row)->new State(rs.getString(1),rs.getLong(2),rs.getLong(3),
                    rs.getObject(4)==null?null:((Number)rs.getObject(4)).longValue(),rs.getString(5),rs.getTimestamp(6)==null?null:rs.getTimestamp(6).toLocalDateTime(),rs.getString(7)),
                operationId).stream().findFirst();
    }

    /** 保存准备状态或取消墓碑，active-owner唯一约束阻止并行占用。 */
    public void insert(UserAvatarBindingCommand command,String path,LocalDateTime expiry,String state) {
        jdbc.update("INSERT INTO media_user_avatar_binding(operation_id,owner_user_id,media_id,previous_media_id,"
                +"storage_path,original_expire_time,state) VALUES (?,?,?,?,?,?,?)",command.operationId(),
                Long.parseLong(command.ownerUserId()),Long.parseLong(command.mediaId()),
                command.previousMediaId()==null?null:Long.parseLong(command.previousMediaId()),path,
                expiry==null?null:Timestamp.valueOf(expiry),state);
    }

    /** 只绑定仍有效的临时头像，原到期时间由操作快照持久保存。 */
    public void bind(Long owner,Long media,LocalDateTime now) {
        requireOne(jdbc.update("UPDATE media_asset SET status=1,bound_type=3,bound_id=?,expire_time=NULL "
                +"WHERE id=? AND owner_user_id=? AND status=0 AND bound_type IS NULL AND bound_id IS NULL AND expire_time>?",
                owner,media,owner,Timestamp.valueOf(now)));
    }

    /** 原样恢复临时有效期，不因内部重试延长上传生命期。 */
    public void restore(State state) {
        requireOne(jdbc.update("UPDATE media_asset SET status=0,bound_type=NULL,bound_id=NULL,expire_time=? "
                +"WHERE id=? AND owner_user_id=? AND status=1 AND bound_type=3 AND bound_id=?",
                Timestamp.valueOf(state.originalExpiry()),state.mediaId(),state.ownerUserId(),state.ownerUserId()));
    }

    /** 保留原绑定审计列，旧头像物理删除由已有清理任务在事务外执行。 */
    public void deletePrevious(State state,LocalDateTime now) {
        if(state.previousMediaId()!=null&&!state.previousMediaId().equals(state.mediaId())) requireOne(jdbc.update(
                "UPDATE media_asset SET status=2,expire_time=? WHERE id=? AND status=1 AND bound_type=3 AND bound_id=?",
                Timestamp.valueOf(now),state.previousMediaId(),state.ownerUserId()));
    }

    /** 仅推进准备状态，重复终态回执由Service读取历史返回。 */
    public void finish(State state,String target) {
        requireOne(jdbc.update("UPDATE media_user_avatar_binding SET state=? WHERE operation_id=? AND state='PREPARED'",
                target,state.operationId()));
    }
    private void requireOne(int rows) {
        if(rows!=1) throw BusinessException.conflict("MEDIA_ALREADY_BOUND","媒体资产状态已变化，请重新上传");
    }

    /** 不可变本域操作快照，路径允许在取消先于prepare时为空。 */
    public record State(String operationId,Long ownerUserId,Long mediaId,Long previousMediaId,
                        String path,LocalDateTime originalExpiry,String state) {
        public UserAvatarBindingSnapshot snapshot() {
            return new UserAvatarBindingSnapshot(operationId,ownerUserId.toString(),state,mediaId.toString(),path,
                    previousMediaId==null?null:previousMediaId.toString());
        }
    }
}
