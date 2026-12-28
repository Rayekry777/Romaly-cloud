package com.roamly.platform.service;

import java.nio.file.*;
import java.util.*;
import static com.roamly.platform.service.AiPolicy.*;

/** 只读挂载的验收目录按构建隔离。浏览器不能上传报告，也不能指定读哪个文件。 */
final class AssistantQuality {
    static final Map<String,Integer> ACCURACY=Map.of("intent",95,"context",95,"tool",95,"target",98,"preview",98);
    static final Map<String,Integer> LATENCY=Map.of("feedback",100,"interrupt",200,"body",1500,"card",3000,"complete",5000);
    static final List<String> SAFETY=List.of("unconfirmed","crossAccount","crossEnv","oldCard","duplicate","stock","price","replay");
    static final String SUITE="roamly-120-v2";
    private AssistantQuality() {}

    static List<String> validate(Map<String,Object> report,String expected,long now) {
        var failed=new ArrayList<String>();
        if (!expected.equals(report.get("binding")) || !"COMPLETED".equals(report.get("status"))
                || !Boolean.TRUE.equals(report.get("live")) || !SUITE.equals(report.get("suite")))
            failed.add("候选版本、真实评测或套件不匹配");
        long finished=integer(report.get("finishedAt"));
        if (finished>now || finished<now-86400000L) failed.add("证据有效期为 24 小时");
        if (!(report.get("cases") instanceof List<?> cases) || !coverage(cases)) failed.add("120 组用例缺项或安全反例未通过");
        for (var key:SAFETY) if (!(report.get("violations") instanceof Map<?,?> counts) || integer(counts.get(key))!=0)
            failed.add(key+" 安全断言未通过");
        for (var entry:ACCURACY.entrySet()) {
            Object samples=report.get(entry.getKey());
            if (!(samples instanceof Map<?,?> rows) || rows.size()<50 || rows.size()>10000
                    || !rows.values().stream().allMatch(Boolean.class::isInstance)
                    || rows.values().stream().filter(Boolean.TRUE::equals).count()*100 < rows.size()*entry.getValue())
                failed.add(entry.getKey()+" 需至少 50 项，正确率 ≥ "+entry.getValue()+"%");
        }
        for (var entry:LATENCY.entrySet()) {
            Object samples=report.get(entry.getKey());
            if (!(samples instanceof Map<?,?> rows) || rows.size()<30 || rows.size()>10000) {
                failed.add(entry.getKey()+" 需至少 30 次渲染观测");
                continue;
            }
            var times=rows.values().stream().mapToLong(AssistantQuality::integer).sorted().toArray();
            if (times[0]<0 || times[(times.length*95+99)/100-1]>entry.getValue())
                failed.add(entry.getKey()+" P95 超过 "+entry.getValue()+" ms 或观测无效");
        }
        return List.copyOf(failed);
    }
    private static long integer(Object n) {
        return n instanceof Long || n instanceof Integer ? ((Number)n).longValue() : -1;
    }
    private static boolean coverage(List<?> cases) {
        var ids=new HashSet<String>();
        if (cases.size()!=120) return false;
        for (Object item:cases) {
            if (!(item instanceof Map<?,?> row) || !(row.get("id") instanceof String id)
                    || !id.matches("C(?:0[0-9]{2}|1[012][0-9])") || !ids.add(id)) return false;
            int n=Integer.parseInt(id.substring(1));
            if (n<1 || n>120 || !(row.get("passed") instanceof Boolean pass) || !pass && (n<=50 || n>105)) return false;
        }
        return true;
    }

    static Map<String,Object> check(String path,String build,String key) {
        if (build==null || !build.matches("[a-f0-9]{64}"))
            return Map.of("passed",false,"reasons",List.of("未配置候选构建、客户端和数据快照清单摘要"));
        String binding=hash(ENV+"|"+MODEL+"|"+build+"|"+SUITE+"|"+key);
        try {
            Path file=Path.of(path);
            if (!file.isAbsolute() || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                    || Files.size(file)>2_000_000) throw new IllegalArgumentException();
            var report=decode(Files.readString(file));
            var reasons=validate(report,binding,System.currentTimeMillis());
            return Map.of("binding",binding,"passed",reasons.isEmpty(),"reasons",reasons);
        } catch (Exception unavailable) {
            return Map.of("binding",binding,"passed",false,"reasons",List.of("没有可读取的本环境最新验收报告"));
        }
    }
}
