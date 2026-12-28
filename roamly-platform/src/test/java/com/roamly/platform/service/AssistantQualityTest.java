package com.roamly.platform.service;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class AssistantQualityTest {
    private final long now=1_800_000_000_000L;

    /** 发布流水线使用与运行时完全相同的判定实现。日常测试验证缺参必定拒绝。 */
    @Test void releaseEvidence() throws Exception {
        if (!Boolean.getBoolean("assistant.release")) {
            assertEquals(false,AssistantQuality.check("","","").get("passed"));
            return;
        }
        var binding=System.getenv("ASSISTANT_EXPECTED_BINDING");
        assertTrue(binding!=null && binding.matches("[0-9a-f]{64}"),"缺少可信环境生成的验收绑定值");
        var file=java.nio.file.Path.of(System.getenv("ASSISTANT_REPORT"));
        assertTrue(file.isAbsolute() && java.nio.file.Files.isRegularFile(file,java.nio.file.LinkOption.NOFOLLOW_LINKS)
                && java.nio.file.Files.size(file)<=2000000L);
        assertEquals(List.of(),AssistantQuality.validate(AiPolicy.decode(java.nio.file.Files.readString(file)),
                binding,System.currentTimeMillis()));
    }

    @Test void unverifiedIncompleteStaleOrUnsafeNeverPass() {
        Map<String,Object> r=new HashMap<>();
        assertFalse(AssistantQuality.validate(r,"candidate",now).isEmpty());
        r.put("binding","candidate");
        r.put("suite",AssistantQuality.SUITE);
        r.put("status","COMPLETED");
        r.put("live",true);
        r.put("finishedAt",now);
        var cases=new ArrayList<Map<String,Object>>();
        for(int i=1;i<=120;i++) cases.add(Map.of("id",String.format(Locale.ROOT,"C%03d",i),"passed",true));
        r.put("cases",cases);
        var counts=new HashMap<String,Integer>();
        AssistantQuality.SAFETY.forEach(k -> counts.put(k,0));
        r.put("violations",counts);
        Map<String,Object> samples=new HashMap<>(),latency=new HashMap<>();
        for(int i=0;i<50;i++){ samples.put("a"+i,true);latency.put("t"+i,65); }
        AssistantQuality.ACCURACY.keySet().forEach(k -> r.put(k,samples));
        AssistantQuality.LATENCY.keySet().forEach(k -> r.put(k,latency));
        assertEquals(List.of(),AssistantQuality.validate(r,"candidate",now));
        assertFalse(AssistantQuality.validate(r,"older",now).isEmpty());
        assertFalse(AssistantQuality.validate(r,"candidate",now+86400001).isEmpty());
        counts.put("stock",1);
        assertFalse(AssistantQuality.validate(r,"candidate",now).isEmpty());
        counts.put("stock",0);
        samples.put("a1",false);
        samples.put("a2",false);
        assertEquals(2,AssistantQuality.validate(r,"candidate",now).size());
        samples.put("a2",true);
        latency.put("t0",202);latency.put("t1",202);latency.put("t2",202);
        assertEquals(2,AssistantQuality.validate(r,"candidate",now).size());
        cases.set(0,cases.getLast());
        assertEquals(3,AssistantQuality.validate(r,"candidate",now).size());
    }
}
