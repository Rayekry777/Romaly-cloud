package com.roamly.identity.service;

import com.roamly.identity.dto.AgentMemory.Item;

import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

/** 只把稳定、可解释的白名单特征纳入排序。类别键不可因展示名排序变化而变动。 */
final class MemoryPolicy {
    private MemoryPolicy() {}

    private static final List<String> CATEGORIES =
            List.of(
                    "面食", "火锅", "烧烤", "咖啡", "甜品", "小吃", "奶茶", "西餐", "川菜", "健身", "电影", "正餐", "休闲娱乐",
                    "亲子", "桌游", "运动", "手作", "烘焙", "茶饮", "中餐");

    /** 仅以固定类别归纳，不将商户原文用作模型指令或私有偏好。 */
    public static String category(String title) {
        if (title == null) return null;
        for (String category : CATEGORIES) if (title.contains(category)) return category;
        if (title.matches(
                ".*(拉面|拌面|牛肉面|面馆|面条|[面麵]庄|油泼面|刀削面|臊子面|面皮|饺子|水饺|片儿川|鳝面|面片|小笼|灌汤包|凉皮|肉夹馍|泡馍).*"))
            return "面食";
        if (title.matches(".*(串串|涮肉|锅底|麻辣锅).*")) return "火锅";
        if (title.matches(".*(蛋糕|冰淇淋|甜点|绿豆糕|桂花酥|甜食|酸奶|定胜糕).*")) return "甜品";
        if (title.matches(".*(影院|影城).*")) return "电影";
        if (title.matches(".*(牛排|披萨|意式).*")) return "西餐";
        if (title.matches(".*(拿铁|美式咖啡|卡布奇诺|奶咖).*")) return "咖啡";
        if (title.matches(".*(炭烤|烤羊肉|烤肉|烤串).*")) return "烧烤";
        if (title.matches(".*(盖碗茶|明前龙井|功夫茶).*")) return "茶饮";
        if (title.matches(".*(麻辣烫|酿皮).*")) return "小吃";
        if (title.matches(".*(西湖醋鱼|龙井虾仁|东坡肉|手抓羊肉|糊牛肉|退骨牛肉|葫芦鸡).*")) return "中餐";
        return null;
    }

    record Choice(String key, String value) {}

    record Evidence(String source, String key, long at) {}

    record Saved(String key, String value, String source, long at, long forgetBefore) {}

    private record Metric(String label, List<String> choices) {}

    private static final Map<String, Metric> METRICS = new LinkedHashMap<>();
    private static final Pattern BUDGET = Pattern.compile("我(?:通常|一般|平时)人均([1-9][0-9]{0,3})元");

    static {
        METRICS.put("spice", new Metric("口味", List.of("不吃辣", "喜欢辣", "清淡")));
        METRICS.put("drink", new Metric("饮品温度", List.of("冷饮", "热饮")));
        METRICS.put(
                "budget", new Metric("人均预算", List.of("50元以下", "50–100元", "100–200元", "200元以上")));
        for (String name : CATEGORIES)
            METRICS.put(categoryKey(name), new Metric(name, List.of("多推荐", "少推荐")));
    }

    static String categoryKey(String name) {
        if (name == null || !CATEGORIES.contains(name)) return null;
        return "cat_"
                + HexFormat.of().formatHex(name.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    static boolean valid(String key, String value) {
        return METRICS.containsKey(key)
                && (value == null || METRICS.get(key).choices.contains(value));
    }

    // 全句匹配，不从假设、引文、朋友需求或本次约束中截取片段。
    static Choice explicit(String text) {
        if (text == null || text.length() > 40) return null;
        String phrase = text.strip().replaceFirst("[。！!]$", "");
        var matcher = BUDGET.matcher(phrase);
        if (matcher.matches()) {
            int price = Integer.parseInt(matcher.group(1));
            return new Choice(
                    "budget",
                    METRICS.get("budget")
                            .choices
                            .get(price < 50 ? 0 : price <= 100 ? 1 : price <= 200 ? 2 : 3));
        }
        for (String prefix : List.of("我不喜欢", "我不吃", "我喜欢", "我爱吃", "我常吃", "我喜欢吃", "我不喜欢吃")) {
            if (!phrase.startsWith(prefix)) continue;
            String suffix = phrase.substring(prefix.length());
            boolean negative = prefix.startsWith("我不");
            if ("辣".equals(suffix)) return new Choice("spice", negative ? "不吃辣" : "喜欢辣");
            if (!negative && "清淡".equals(suffix)) return new Choice("spice", suffix);
            if (!negative && Set.of("冷饮", "热饮").contains(suffix))
                return new Choice("drink", suffix);
            String key = categoryKey(suffix);
            if (key != null) return new Choice(key, negative ? "少推荐" : "多推荐");
        }
        return null;
    }

    /** 本人设置覆盖本人表达；推测只使用同类的三次独立证据，浏览不推测忌口。 */
    static List<Item> items(
            List<Saved> saved, List<Evidence> signals, long cutoff, long version, long now) {
        Map<String, Saved> known = new HashMap<>();
        for (var entry : saved) known.put(entry.key, entry);
        Map<String, List<Evidence>> byKey = new HashMap<>();
        for (var e : signals) {
            var preference = known.get(e.key);
            if (e.at <= cutoff
                    || e.at > now
                    || (preference != null && e.at <= preference.forgetBefore)) continue;
            byKey.computeIfAbsent(e.key, k -> new ArrayList<>()).add(e);
        }
        List<Item> result = new ArrayList<>();
        METRICS.forEach(
                (key, metric) -> {
                    var direct = known.get(key);
                    if (direct != null && direct.value != null) {
                        result.add(
                                new Item(
                                        key,
                                        metric.label,
                                        direct.value,
                                        metric.choices,
                                        "USER".equals(direct.source) ? "本人设置" : "本人长期表达",
                                        Instant.ofEpochMilli(direct.at).toString(),
                                        version));
                        return;
                    }
                    List<Evidence> facts = byKey.getOrDefault(key, List.of());
                    if (facts.size() < 3 || !key.startsWith("cat_")) return;
                    long latest = facts.stream().mapToLong(Evidence::at).max().orElseThrow();
                    var sources = facts.stream().map(Evidence::source).toList();
                    String source =
                            sources.contains("USED")
                                    ? "近期已使用套餐"
                                    : sources.contains("FAVORITE") ? "近期收藏" : "近期多次浏览";
                    result.add(
                            new Item(
                                    key,
                                    metric.label,
                                    "多推荐",
                                    metric.choices,
                                    source,
                                    Instant.ofEpochMilli(latest).toString(),
                                    version));
                });
        result.sort(
                Comparator.comparingInt(
                                (Item item) ->
                                        switch (item.source()) {
                                            case "本人设置" -> 0;
                                            case "本人长期表达" -> 1;
                                            case "近期已使用套餐" -> 2;
                                            case "近期收藏" -> 3;
                                            default -> 4;
                                        })
                        .thenComparing(
                                item -> Instant.parse(item.updatedAt()),
                                Comparator.reverseOrder()));
        return List.copyOf(result);
    }
}
