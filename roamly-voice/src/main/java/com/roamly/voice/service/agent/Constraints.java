package com.roamly.voice.service.agent;

import com.roamly.voice.service.dialogue.Dialogue;
import com.roamly.voice.service.dialogue.Dialogue.*;

import java.util.*;
import java.util.regex.Pattern;

/** 保留用户明示条件，模型无权自行放宽金额、位置、口味和人数。 */
public final class Constraints {
    private Constraints() {}

    private static final Map<String, String> CITIES =
            Map.of("西安", "610100", "杭州", "330100", "西宁", "630100");

    public static boolean has(String s, String regex) {
        return Pattern.compile(regex).matcher(s).find();
    }

    public static String city(String code) {
        return CITIES.entrySet().stream()
                .filter(e -> e.getValue().equals(code))
                .map(Map.Entry::getKey)
                .findFirst()
                .orElse("所选城市");
    }

    public static boolean weather(String s) {
        return has(s, "天气|下雨|雨天|降温|炎热|气温|天冷|天热|下雪|高温");
    }

    public static boolean routing(String s) {
        return has(s, "步行|走路|走过去|开车|驾车|路线|多久能到|导航|多远|怎么走|怎么去|怎么到");
    }

    /** 明确指定其他地名时，不能用缓存的 GPS 冒充指定起点。 */
    public static boolean matchesOrigin(State s, String text) {
        var named = Pattern.compile("从([^，。！？,]{1,40}?)(?:出发|步行|走路|驾车|开车|到|去)").matcher(text);
        if (!named.find()) return true;
        String name = named.group(1).strip();
        if (name.matches("这里|我这[里儿]?|当前位置|现在的位置|我所在的位置")) return s.originLabel == null;
        if (s.originLabel == null || s.originLabel.isBlank()) return false;
        return s.originLabel.contains(name) || name.contains(s.originLabel);
    }

    public static void update(State s, String text) {
        updateForRead(s, text);
    }

    /** 条件变化仍撤销旧选择。仅供本轮按明确序号查询已展示门店的套餐，不写回可交易状态。 */
    static List<Card> updateForRead(State s, String text) {
        Intent f = Dialogue.fallback(text);
        boolean change = false;
        for (var e : CITIES.entrySet())
            if (text.contains(e.getKey()) && !e.getValue().equals(s.cityCode)) {
                s.cityCode = e.getValue();
                s.longitude = s.latitude = null;
                s.travelMode = s.originLabel = null;
                s.walkMinutes = 0;
                change = true;
            }
        int category =
                has(text, "玩|休闲|娱乐|按摩|KTV|桌游|密室|电影|影城")
                        ? 2
                        : has(text, "吃|美食|餐厅|火锅|咖啡|烧烤|面馆|餐饮") ? 1 : s.category;
        if (category != s.category || has(text, "重新开始|重新推荐|换个需求")) {
            s.category = category;
            s.mildOnly = s.perHead = s.clarifyBudget = false;
            s.people = s.budget = s.walkMinutes = 0;
            s.keyword = s.travelMode = null;
            s.sort = "RECOMMENDED";
            change = true;
        }
        boolean changedScope = change;
        if (f.people() > 0) {
            s.people = f.people();
            change = true;
        }
        var amount = Pattern.compile("(?<![0-9])([0-9]{1,6})\\s*(?:元|块)").matcher(text);
        int money = amount.find() ? Integer.parseInt(amount.group(1)) : f.budgetYuan();
        if (money == 0) {
            var total = Pattern.compile("(?:总价|总额)\\s*(?:为|不超过|最多)?\\s*([0-9]{1,6})(?![0-9])")
                    .matcher(text);
            if (total.find()) money = Integer.parseInt(total.group(1));
        }
        boolean explicitBudget = has(text, "人均|总共|合计|总预算|一共|总计|两人共|总价|总额");
        if (money > 0 || s.budget > 0 && explicitBudget) {
            if (money > 0) s.budget = money;
            s.perHead = text.contains("人均");
            s.clarifyBudget = s.people > 1 && !explicitBudget;
            change = true;
        }
        if (has(text, "不限预算|价格不限|不看价格")) {
            s.budget = 0;
            s.clarifyBudget = false;
            change = true;
        }
        if (has(text, "不吃辣|不辣|不要辣|吃不了辣|免辣|不能吃辣")) {
            s.mildOnly = true;
            change = true;
        }
        if (has(text, "可以吃辣|辣也行|辣度不限")) {
            s.mildOnly = false;
            change = true;
        }
        if (routing(text)) {
            String mode = has(text, "开车|驾车") ? "DRIVE" : "WALK";
            if (!mode.equals(s.travelMode)) s.walkMinutes = 0;
            s.travelMode = mode;
            var time = Pattern.compile("([0-9]{1,3}|十|十五|二十)\\s*分钟").matcher(text);
            if (time.find())
                s.walkMinutes =
                        switch (time.group(1)) {
                            case "十" -> 10;
                            case "十五" -> 15;
                            case "二十" -> 20;
                            default -> Integer.parseInt(time.group(1));
                        };
        }
        boolean refined = !changedScope && change;
        if (f.keyword() != null && !f.keyword().equals(s.keyword) && !has(text, "不吃|不要|不喜欢|除了")) {
            s.keyword = f.keyword();
            change = true;
            changedScope = true;
        }
        if (!f.sort().equals("RECOMMENDED")) {
            s.sort = f.sort();
            change = true;
        }
        if (!changedScope && has(text, "换一批|下一页")) return List.of();
        if (change
                || weather(text)
                || ("SHOPS".equals(f.name())
                        && !routing(text)
                        && !has(text, "这家|本店|这款|这个套餐|这间|这单|这张"))) {
            List<Card> shops = refined && !changedScope && "PRODUCTS".equals(f.name())
                            && f.index() > 0 && f.index() <= s.last.size()
                            && s.cityCode != null && !s.cityCode.isBlank()
                            && !has(text, "换一家|换个城市|换城市")
                            && s.last.stream().allMatch(c -> "SHOP".equals(c.kind()) && c.shopId() != null)
                    ? List.copyOf(s.last)
                    : List.of();
            s.resetSelection();
            s.page = 1;
            return shops;
        }
        return List.of();
    }

    public static boolean accepts(State s, Card c) {
        if (!"PRODUCT".equals(c.kind())) return true;
        if (s.budget > 0
                && !s.clarifyBudget
                && (c.payAmount() == null || c.payAmount() > s.totalBudgetCents())) return false;
        if (s.people > 0
                && (c.minPeople() != null && c.minPeople() > s.people
                        || c.maxPeople() != null && c.maxPeople() < s.people)) return false;
        return !s.mildOnly || "NONE".equals(c.spiceLevel());
    }

    /** 保留短句中可用于对话的部分，删除联系方式、凭证及可能的精确起点。 */
    public static String clean(String value) {
        if (value == null) return "";
        String s =
                value.replaceAll(
                                "(?i)(?:bearer\\s+|sk-|https?://)\\S+|[\\w.+-]+@[\\w.-]+|\\d{6,}",
                                "[已隐藏]")
                        .replaceAll("从.{1,40}?(?=出发|步行|走路|驾车|开车|到|去)", "从选定起点")
                        .replaceAll("[\\p{Cntrl}]", " ")
                        .trim();
        return s.substring(0, Math.min(300, s.length()));
    }

    public static String describe(State s) {
        return "城市="
                + city(s.cityCode)
                + "，分类="
                + (s.category == 2 ? "休闲娱乐" : "美食")
                + "，人数="
                + s.people
                + "，预算元="
                + s.budget
                + "，口径="
                + (s.clarifyBudget ? "待澄清" : s.perHead ? "人均" : "总额")
                + "，要求不辣="
                + s.mildOnly
                + "，方式="
                + Objects.toString(s.travelMode, "未知")
                + "，时间上限分钟="
                + s.walkMinutes;
    }
}
