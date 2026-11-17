package com.roamly.identity.security;

import com.roamly.identity.repository.IdentityAvatarChangeStore;

import com.roamly.identity.exception.BusinessException;
import com.roamly.api.platform.UserAvatarBindingSnapshot;
import com.roamly.clients.platform.UserAvatarMediaClient;
import feign.FeignException;
import java.util.*;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 仅以独立服务身份访问platform，严格复核操作、用户与前后媒体引用。 */
@Service
public class IdentityAvatarMediaAuthority {
    private final UserAvatarMediaClient client;
    public IdentityAvatarMediaAuthority(UserAvatarMediaClient client) { this.client=client; }
    /** 保留单体目标/旧媒体校验错误；非法或未知回执关闭本地提交。 */
    public UserAvatarBindingSnapshot prepare(IdentityAvatarChangeStore.Change change) {
        try { return verify(change,client.prepare(change.command(),change.operationId()+".prepare",requestId(),trace()),"PREPARED",false); }
        catch(FeignException failure) {
            var preserved=businessFailure(failure);if(preserved!=null) throw preserved;
            throw unavailable();
        } catch(RuntimeException failure) { throw unavailable(); }
    }
    /** 已提交引用只向前确认，不因网络异常回滚user。 */
    public void commit(IdentityAvatarChangeStore.Change change) {
        try { verify(change,client.commit(change.command(),change.operationId()+".commit",requestId(),trace()),"COMMITTED",false); }
        catch(RuntimeException failure) { throw unavailable(); }
    }
    /** 固定操作取消幂等，允许原准备尚未发生的无路径取消墓碑。 */
    public void rollback(IdentityAvatarChangeStore.Change change) {
        try { verify(change,client.rollback(change.command(),change.operationId()+".rollback",requestId(),trace()),"ROLLED_BACK",true); }
        catch(RuntimeException failure) { throw unavailable(); }
    }
    private UserAvatarBindingSnapshot verify(IdentityAvatarChangeStore.Change change,UserAvatarBindingSnapshot result,String stage,boolean allowEmptyPath) {
        var expected=change.command();
        if(result==null || !expected.operationId().equals(result.operationId()) || !expected.ownerUserId().equals(result.ownerUserId())
                || !expected.mediaId().equals(result.mediaId()) || !Objects.equals(expected.previousMediaId(),result.previousMediaId())
                || !stage.equals(result.state()) || (!allowEmptyPath&&(result.storagePath()==null
                    || !result.storagePath().startsWith("/media/user/avatar/"+change.userId()+"/")))
                || (change.storagePath()!=null&&!Objects.equals(change.storagePath(),result.storagePath()))) throw unavailable();
        return result;
    }
    private BusinessException businessFailure(FeignException failure) {
        try {
            var error=JsonMapper.builder().build().readTree(failure.contentUTF8());
            String code=error.path("code").asString(),message=error.path("message").asString();
            return switch(code) {
                case "MEDIA_NOT_FOUND" -> failure.status()==404?BusinessException.notFound(code,"媒体资产不存在"):null;
                case "MEDIA_NOT_OWNED" -> failure.status()==403?BusinessException.forbidden(code,"无权使用该媒体资产"):null;
                case "MEDIA_PURPOSE_MISMATCH" -> failure.status()==409?BusinessException.conflict(code,"图片用途与当前业务不一致，请重新上传"):null;
                case "MEDIA_ALREADY_BOUND" -> failure.status()==409?BusinessException.conflict(code,
                    Set.of("媒体资产已绑定其他业务","媒体资产不属于当前业务","媒体资产状态已变化，请重新上传").contains(message)
                        ?message:"媒体资产已绑定其他业务"):null;
                case "MEDIA_EXPIRED" -> failure.status()==409?BusinessException.conflict(code,"临时媒体已过期或删除"):null;
                default -> null;
            };
        } catch(RuntimeException invalid) { return null; }
    }
    private String header(String name) {
        var attributes=org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        return attributes instanceof org.springframework.web.context.request.ServletRequestAttributes servlet
            ?servlet.getRequest().getHeader(name):null;
    }
    private String requestId() {
        String value=header("X-Roamly-Request-Id");
        return value!=null&&value.matches("[A-Za-z0-9._:-]{1,128}")?value:"avatar-"+UUID.randomUUID();
    }
    private String trace() {
        // HTTP与XXL均优先绑定当前trace，Feign observation只会改变同trace的父span。
        var current=io.opentelemetry.api.trace.Span.current().getSpanContext();
        if(current.isValid()) return "00-"+current.getTraceId()+"-"+current.getSpanId()+"-"+current.getTraceFlags().asHex();
        String value=header("traceparent");
        return value!=null&&value.matches("00-(?!0{32}-)[a-f0-9]{32}-(?!0{16}-)[a-f0-9]{16}-0[01]")?value
            :"00-"+UUID.randomUUID().toString().replace("-","")+"-1234567890123456-01";
    }
    private BusinessException unavailable() { return new BusinessException(503,"PLATFORM_AVATAR_UNAVAILABLE","头像媒体服务暂不可用"); }
}
