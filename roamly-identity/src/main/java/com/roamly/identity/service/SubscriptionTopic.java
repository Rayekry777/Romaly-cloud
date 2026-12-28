package com.roamly.identity.service;

import java.util.*;
import java.util.regex.Pattern;

/** 只按一次性模板标题及完整关键词组合匹配，私有模板 ID 从微信同步。 */
public enum SubscriptionTopic {
    PAY("订单超时提醒","character_string1,time2,thing3","package-order/pages/detail/index?id="),
    VOUCHER("优惠券即将过期提醒","thing6,date4,thing5","package-voucher/pages/wallet/index"),
    ORDER("订单状态通知","character_string1,phrase2,thing4","package-order/pages/detail/index?id="),
    REFUND("退款通知","character_string7,amount1,thing5","package-order/pages/refund-detail/index?id="),
    SUPPORT("咨询回复通知","character_string7,date5","package-user/pages/customer-service/detail?id=");

    public final String title, fields, page;
    SubscriptionTopic(String title,String fields,String page) {
        this.title=title;
        this.fields=fields;
        this.page=page;
    }

    public boolean matches(String name, int type, String content) {
        var keys=Pattern.compile("\\{\\{([a-z_]+[0-9]+)\\.DATA}}").matcher(content)
                .results().map(m->m.group(1)).toList();
        return type==2 && title.equals(name) && fields.equals(String.join(",",keys));
    }

    Map<String,Object> message(String template,String recipient,String environment,Map<String,String> fact,String notice) {
        String target=fact.get("target");
        if (!notice.matches("[a-f0-9]{32}")) throw new IllegalArgumentException();
        if (!target.matches("[1-9][0-9]{0,19}")) throw new IllegalArgumentException();
        var keys=fields.split(",");
        var data=new LinkedHashMap<String,Object>();
        var values=List.of(fact.get("serial"),fact.get("detail"),fact.get("hint"));
        for(int i=0;i<keys.length;i++) {
            String value=values.get(i).strip();
            if(keys[i].startsWith("thing")) {
                value=value.replaceAll("[\\p{Cc}\\p{So}]","").strip();
                if(value.codePointCount(0,value.length())>20) value=value.substring(0,value.offsetByCodePoints(0,20));
            }
            if(value.isBlank() || (keys[i].startsWith("character_string") && !value.matches("[A-Za-z0-9_-]{1,32}")))
                throw new IllegalArgumentException();
            data.put(keys[i],Map.of("value",value));
        }
        return Map.of("template_id",template,"touser",recipient,"miniprogram_state",environment,
                "page","package-user/pages/reminders/index?source=cloud&notice="+notice,"data",data,"lang","zh_CN");
    }
}
