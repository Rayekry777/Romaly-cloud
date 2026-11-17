package com.roamly.platform.service;

import com.roamly.platform.exception.BusinessException;
import com.roamly.platform.repository.ConsumerMediaRepository;
import com.roamly.platform.repository.UserAvatarMediaRepository;

import com.roamly.api.platform.UserAvatarBindingCommand;
import com.roamly.api.platform.UserAvatarBindingSnapshot;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 消费者头像短事务准备/确认/取消，绝不调用对象存储或identity。 */
@Service
@ConditionalOnProperty(prefix="ray.storage",name="enabled",havingValue="true")
public class UserAvatarMediaService {
    private final UserAvatarMediaRepository operations;
    private final ConsumerMediaRepository media;
    private final Clock clock;
    public UserAvatarMediaService(UserAvatarMediaRepository operations,ConsumerMediaRepository media,Clock clock) {
        this.operations=operations;this.media=media;this.clock=clock;
    }

    /** 保留单体校验顺序；新绑定预留后，旧头像直到确认仍保持有效。 */
    @Transactional
    public UserAvatarBindingSnapshot prepare(UserAvatarBindingCommand command) {
        validate(command);
        var existing=operations.find(command.operationId(),true);
        if(existing.isPresent()) {
            match(existing.get(),command);
            return existing.get().snapshot();
        }
        Long owner=Long.valueOf(command.ownerUserId()),target=Long.valueOf(command.mediaId());
        Long previous=command.previousMediaId()==null?null:Long.valueOf(command.previousMediaId());
        var ids=new ArrayList<Long>();ids.add(target);if(previous!=null) ids.add(previous);
        var assets=media.findAll(ids,true);
        var asset=assets.get(target);var now=LocalDateTime.now(clock);
        if(asset==null) throw BusinessException.notFound("MEDIA_NOT_FOUND","媒体资产不存在");
        if(!owner.equals(asset.ownerUserId())) throw BusinessException.forbidden("MEDIA_NOT_OWNED","无权使用该媒体资产");
        if(asset.storagePath()==null || !asset.storagePath().startsWith("/media/user/avatar/"+owner+"/"))
            throw BusinessException.conflict("MEDIA_PURPOSE_MISMATCH","图片用途与当前业务不一致，请重新上传");
        if(asset.status()==1) throw BusinessException.conflict("MEDIA_ALREADY_BOUND","媒体资产已绑定其他业务");
        if(asset.status()!=0 || asset.expireTime()==null || !asset.expireTime().isAfter(now))
            throw BusinessException.conflict("MEDIA_EXPIRED","临时媒体已过期或删除");
        if(asset.boundType()!=null || asset.boundId()!=null)
            throw BusinessException.conflict("MEDIA_ALREADY_BOUND","媒体资产已绑定其他业务");
        if(previous!=null&&!previous.equals(target)) {
            var old=assets.get(previous);
            if(old==null) throw BusinessException.notFound("MEDIA_NOT_FOUND","媒体资产不存在");
            if(old.status()!=1 || !Integer.valueOf(3).equals(old.boundType()) || !owner.equals(old.boundId()))
                throw BusinessException.conflict("MEDIA_ALREADY_BOUND","媒体资产不属于当前业务");
        }
        operations.insert(command,asset.storagePath(),asset.expireTime(),"PREPARED");
        operations.bind(owner,target,now);
        return new UserAvatarBindingSnapshot(command.operationId(),command.ownerUserId(),"PREPARED",command.mediaId(),asset.storagePath(),command.previousMediaId());
    }

    /** 内部确认幂等；确认前不删除旧媒体，完成后只留下待清理标记。 */
    @Transactional
    public UserAvatarBindingSnapshot commit(UserAvatarBindingCommand command) {
        validate(command);var state=require(command);
        if("COMMITTED".equals(state.state())) return state.snapshot();
        if(!"PREPARED".equals(state.state())) throw BusinessException.conflict("MEDIA_BINDING_CHANGED","头像媒体操作已取消");
        operations.deletePrevious(state,LocalDateTime.now(clock));
        operations.finish(state,"COMMITTED");
        return snapshot(state,"COMMITTED");
    }

    /** 未知操作也保存取消墓碑，迟到prepare不得重新占用媒体。 */
    @Transactional
    public UserAvatarBindingSnapshot rollback(UserAvatarBindingCommand command) {
        validate(command);var found=operations.find(command.operationId(),true);
        if(found.isEmpty()) {
            operations.insert(command,null,null,"ROLLED_BACK");
            return new UserAvatarBindingSnapshot(command.operationId(),command.ownerUserId(),"ROLLED_BACK",command.mediaId(),null,command.previousMediaId());
        }
        var state=found.get();match(state,command);
        if("ROLLED_BACK".equals(state.state())) return state.snapshot();
        if(!"PREPARED".equals(state.state())) throw BusinessException.conflict("MEDIA_BINDING_CHANGED","头像媒体操作已确认");
        operations.restore(state);operations.finish(state,"ROLLED_BACK");
        return snapshot(state,"ROLLED_BACK");
    }

    /** 查询既有操作事实，缺失不能推断为允许提交。 */
    @Transactional(readOnly=true)
    public UserAvatarBindingSnapshot snapshot(UserAvatarBindingCommand command) {
        validate(command);var state=operations.find(command.operationId(),false)
                .orElseThrow(()->BusinessException.notFound("MEDIA_OPERATION_NOT_FOUND","头像媒体操作不存在"));
        match(state,command);return state.snapshot();
    }
    private UserAvatarMediaRepository.State require(UserAvatarBindingCommand command) {
        var state=operations.find(command.operationId(),true)
                .orElseThrow(()->BusinessException.notFound("MEDIA_OPERATION_NOT_FOUND","头像媒体操作不存在"));
        match(state,command);return state;
    }
    private void match(UserAvatarMediaRepository.State state,UserAvatarBindingCommand command) {
        if(!state.ownerUserId().toString().equals(command.ownerUserId()) || !state.mediaId().toString().equals(command.mediaId())
                || !Objects.equals(state.previousMediaId()==null?null:state.previousMediaId().toString(),command.previousMediaId()))
            throw BusinessException.conflict("MEDIA_BINDING_CHANGED","头像媒体操作引用不一致");
    }
    private void validate(UserAvatarBindingCommand command) {
        try {
            if(!UUID.fromString(command.operationId()).toString().equals(command.operationId())) throw new IllegalArgumentException();
            for(String id:Arrays.asList(command.ownerUserId(),command.mediaId(),command.previousMediaId()))
                if(id!=null && (!id.matches("[1-9][0-9]*") || Long.parseLong(id)<=0)) throw new IllegalArgumentException();
        } catch(RuntimeException invalid) { throw BusinessException.badRequest("INVALID_MEDIA_OPERATION","头像媒体操作无效"); }
    }
    private UserAvatarBindingSnapshot snapshot(UserAvatarMediaRepository.State state,String target) {
        return new UserAvatarBindingSnapshot(state.operationId(),state.ownerUserId().toString(),target,
                state.mediaId().toString(),state.path(),state.previousMediaId()==null?null:state.previousMediaId().toString());
    }
}
