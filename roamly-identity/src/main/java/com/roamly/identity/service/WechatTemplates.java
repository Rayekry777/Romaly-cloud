package com.roamly.identity.service;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 微信凭据仅从运行环境加载。禁止向外传递含 URL、凭据或 openid 的异常。 */
@Component
public class WechatTemplates {
    @Value("${WECHAT_MINIAPP_APP_ID:}") String app;
    @Value("${WECHAT_MINIAPP_APP_SECRET:}") private String secret;
    @Value("${WECHAT_SUBSCRIBE_STATE:disabled}") String state;
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final JsonMapper json=new JsonMapper();
    private String token="";
    private long expires;

    boolean available() {
        return !app.isBlank() && !secret.isBlank() && Set.of("developer","trial","formal").contains(state);
    }

    private JsonNode call(String path,Object body) {
        try {
            var req=HttpRequest.newBuilder(URI.create("https://api.weixin.qq.com/"+path))
                    .timeout(Duration.ofSeconds(7)).header("Content-Type","application/json");
            if(body!=null) req.POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
            var response=http.send(req.build(),HttpResponse.BodyHandlers.ofString());
            if(response.statusCode()!=200) throw new IllegalStateException();
            return json.readTree(response.body());
        } catch(InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException();
        } catch(Exception e) {
            throw new IllegalStateException();
        }
    }

    synchronized String access() {
        if(!available()) throw new IllegalStateException();
        if(System.currentTimeMillis()<expires) return token;
        var data=call("cgi-bin/stable_token",Map.of("grant_type","client_credential","appid",app,
                "secret",secret,"force_refresh",false));
        token=data.path("access_token").asString("");
        if(token.isBlank()) throw new IllegalStateException();
        expires=System.currentTimeMillis()+1000L*(data.path("expires_in").asInt(0)-180);
        return token;
    }

    private synchronized void invalidate() { expires=0; }

    Map<SubscriptionTopic,String> templates() {
        var result=call("wxaapi/newtmpl/gettemplate?access_token="+access(),null);
        if(result.path("errcode").asInt(-1)!=0 || !result.path("data").isArray()) {
            invalidate();
            throw new IllegalStateException();
        }
        var templates=new EnumMap<SubscriptionTopic,String>(SubscriptionTopic.class);
        for(var row:result.path("data")) {
            String template=row.path("priTmplId").asString("");
            if(!template.matches("[A-Za-z0-9_-]{20,128}")) continue;
            for(var topic:SubscriptionTopic.values())
                if(topic.matches(row.path("title").asString(""),row.path("type").asInt(0),row.path("content").asString("")))
                    templates.putIfAbsent(topic,template);
        }
        return templates;
    }

    int send(String access,Map<String,Object> body) {
        int code=call("cgi-bin/message/subscribe/send?access_token="+access,body).path("errcode").asInt(-999);
        if(code==40001 || code==40014 || code==42001) invalidate();
        return code;
    }
}
