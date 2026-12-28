package com.roamly.identity.service;

import com.roamly.identity.entity.User;
import com.roamly.identity.entity.UserProfile;
import com.roamly.identity.enums.UserGender;
import com.roamly.identity.exception.BusinessException;
import com.roamly.identity.mapper.UserMapper;
import com.roamly.identity.mapper.UserProfileMapper;
import com.roamly.identity.vo.AuthTokenVO;
import cn.dev33.satoken.stp.StpUtil;
import cn.hutool.core.util.RandomUtil;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** 先在事务外交换一次性 code，随后按微信身份串行建号，提交成功后才签发业务令牌。 */
@Service
@RequiredArgsConstructor
public class WechatSessions {
    private final UserMapper users;
    private final UserProfileMapper profiles;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final com.roamly.identity.event.ConsumerRegistrationEvents events;
    private final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    @Value("${WECHAT_MINIAPP_APP_ID:}") private String appId;
    @Value("${WECHAT_MINIAPP_APP_SECRET:}") private String secret;

    public AuthTokenVO login(String code) {
        if (code==null || !code.matches("[A-Za-z0-9_-]{8,128}")) throw invalid();
        if (!appId.matches("wx[a-f0-9]{16}") || !secret.matches("[a-zA-Z0-9]{32}")) throw unavailable();
        String openid=exchange(code);
        Long userId=transactions.execute(status -> resolve(openid));
        StpUtil.login(Objects.requireNonNull(userId));
        var token=StpUtil.getTokenInfo();
        return new AuthTokenVO("Bearer",token.getTokenValue(),token.getTokenTimeout());
    }

    /** 只注销当前微信消费者会话。 */
    public void logout() {
        StpUtil.logout();
    }

    String exchange(String code) {
        var uri=URI.create("https://api.weixin.qq.com/sns/jscode2session?appid="+appId
                +"&secret="+secret+"&js_code="+code+"&grant_type=authorization_code");
        try {
            var r=client.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(6)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            if (r.statusCode()!=200) throw unavailable();
            var json=new tools.jackson.databind.json.JsonMapper().readTree(r.body());
            int err=json.path("errcode").asInt(0);
            if (err==40029 || err==40163) throw invalid();
            String id=json.path("openid").asText("");
            if (err!=0 || !id.matches("[A-Za-z0-9_-]{10,100}")) throw unavailable();
            return id;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            // 不转发可能携带请求地址或凭据的网络异常。
            throw unavailable();
        }
    }

    Long resolve(String openid) {
        jdbc.update("INSERT INTO user_wechat_identity(app_id,openid) VALUES (?,?) "
                +"ON DUPLICATE KEY UPDATE last_login=CURRENT_TIMESTAMP",appId,openid);
        var binding=jdbc.queryForMap("SELECT user_id,status FROM user_wechat_identity "
                +"WHERE app_id=? AND openid=? FOR UPDATE",appId,openid);
        if (!"ACTIVE".equals(binding.get("status")))
            throw BusinessException.forbidden("WECHAT_DISABLED","当前账号不可用");
        if (binding.get("user_id") instanceof Number value) {
            if (users.selectById(value.longValue())==null) throw unavailable();
            return value.longValue();
        }
        User user=new User().setNickName("漫游者"+RandomUtil.randomString(8)).setIcon("");
        users.insert(user);
        profiles.insert(new UserProfile().setUserId(user.getId())
                .setGender(UserGender.UNDISCLOSED.name()).setCurrentCityCode("330100"));
        if (jdbc.update("UPDATE user_wechat_identity SET user_id=? WHERE app_id=? AND openid=? AND user_id IS NULL",
                user.getId(),appId,openid)!=1) throw unavailable();
        events.registered(user.getId());
        return user.getId();
    }

    private static BusinessException invalid() {
        return BusinessException.badRequest("WECHAT_CODE_INVALID","微信登录凭证已失效，请重新点击登录");
    }
    private static BusinessException unavailable() {
        return new BusinessException(503,"WECHAT_UNAVAILABLE","微信登录暂不可用，请稍后再试");
    }
}
