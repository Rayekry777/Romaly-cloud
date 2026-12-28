package com.roamly.identity.service;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SubscriptionTopicTest {
    @Test void exactOneOffOnly() {
        for(var t:SubscriptionTopic.values()) {
            String body=String.join("\n",Arrays.stream(t.fields.split(",")).map(s->"字段:{{"+s+".DATA}}").toList());
            assertTrue(t.matches(t.title,2,body));
            assertFalse(t.matches(t.title,3,body));
            assertFalse(t.matches(t.title,2,body+"{{thing99.DATA}}"));
            assertFalse(t.matches("错误",2,body));
        }
    }
    @Test void noSensitiveFieldsOrForeignPage() {
        var data=Map.of("target","1024","serial","A123","detail","2026-12-30 12:50","hint","内部备注");
        var msg=SubscriptionTopic.SUPPORT.message("template","recipient","developer",data,"a".repeat(32));
        assertEquals("package-user/pages/reminders/index?source=cloud&notice="+"a".repeat(32),msg.get("page"));
        assertFalse(msg.toString().contains("内部备注"));
        assertThrows(IllegalArgumentException.class,()->SubscriptionTopic.PAY.message("t","r","trial",
                Map.of("target","23&user=2"),"a".repeat(32)));
    }
    @Test void truncateWithoutBreakingCodePoints() {
        var msg=SubscriptionTopic.ORDER.message("t","r","developer",
                Map.of("target","1024","serial","123","detail","已取消","hint","团购".repeat(14)),"a".repeat(32));
        assertTrue(msg.toString().contains("团购".repeat(10)));
        assertFalse(msg.toString().contains("团购".repeat(11)));
    }
}
