package com.roamly.voice.service.agent;

import static com.roamly.voice.service.agent.Constraints.*;

import com.roamly.voice.service.agent.AgentPort.*;
import com.roamly.voice.service.dialogue.Dialogue;
import com.roamly.voice.service.dialogue.Dialogue.*;

import java.util.*;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** 单轮、无共享可变字段的决策循环。模型只能查询白名单并引用后端实际返回的候选。 */
public final class ShoppingAgent {
    private static final String POLICY = loadPolicy();
    // 整段均为泛称时才忽略。不能用 contains 或去前后缀改写“西安饭庄”“钟楼餐厅”“特色泡馍”。
    private static final Pattern GENERAL_SHOP_TERM = Pattern.compile(
            "(?:[一二两三四五六七八九十0-9]+家)?(?:不同的?)?(?:本地|当地|本城|本市|本土|地方|附近|周边)?"
                    + "(?:的)?(?:特色|地道|正宗|好吃|热门|人气)?(?:的)?"
                    + "(?:美食|餐饮|餐厅|饭店|餐馆|饭馆|门店|商家|店铺|好店|店|早餐|午餐|晚餐|早饭|午饭|晚饭|休闲娱乐|休闲|娱乐)?");

    private static String loadPolicy() {
        try (var stream = ShoppingAgent.class.getResourceAsStream("/voice/intent.txt")) {
            return new String(
                    Objects.requireNonNull(stream, "voice policy").readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException invalid) {
            throw new java.io.UncheckedIOException(invalid);
        }
    }

    private AgentPolicy policy;
    private java.util.function.BooleanSupplier fresh = () -> true;

    /** 使用本轮固定版本，同时在实际调用工具前重新确认许可未失效。 */
    public ShoppingAgent configure(AgentPolicy policy, java.util.function.BooleanSupplier fresh) {
        this.policy = Objects.requireNonNull(policy);
        this.fresh = Objects.requireNonNull(fresh);
        return this;
    }

    private void require(String name) {
        checkTime();
        if (policy != null && !policy.permits(name)) throw new IllegalStateException("tool disabled");
    }

    private final AgentPort port;
    private final Sources sources;
    private final State state;
    private final String text;
    private final Map<String, String> preferences;
    private final long deadline;
    private final Consumer<String> progress;
    private final Map<String, List<Card>> personal;
    private final List<Message> messages = new ArrayList<>();
    private final List<String> evidence = new ArrayList<>(), warnings = new ArrayList<>();
    private final Map<String, String> results = new HashMap<>();
    private final Map<Query, List<Card>> shopResults = new HashMap<>();
    private List<Card> candidates = List.of();
    private List<Card> previousShops = List.of();
    private boolean sawWeather, sawRoute, lookedUp, tooFew, missingPeople;
    private int toolCount;
    private final Set<String> completed = new HashSet<>();
    private String weatherReport = "";
    private boolean currentReference;
    private java.util.function.BiConsumer<String, Card> publish;

    /** 仅发布已校验的独立答复记录。普通文本的第二个参数为空。 */
    public ShoppingAgent streamTo(java.util.function.BiConsumer<String, Card> sink) {
        publish = Objects.requireNonNull(sink);
        return this;
    }

    public ShoppingAgent(
            AgentPort port,
            Sources sources,
            State state,
            String text,
            Map<String, String> preferences,
            Map<String, List<Card>> personal,
            long deadline,
            Consumer<String> progress) {
        this.port = port;
        this.sources = sources;
        this.state = state;
        this.text = text;
        this.preferences = preferences;
        this.personal = personal;
        this.deadline = deadline;
        this.progress = progress;
    }

    public static boolean simple(String t) {
        return t.matches("(你好|您好|嗨|谢谢|多谢|帮助|你是谁|你能做什么|你会什么|怎么用)[啊呀呢吗！!？?。 ]*");
    }

    public Reply ask(boolean flashAvailable) {
        boolean flash = simple(text);
        String shop = state.shopId, product = state.productId, city = state.cityCode;
        int category = state.category;
        // 旧版本的空搜索可能把泛词留到了下一轮。保留具体检索词和已选中的店铺上下文。
        if (!flash && state.keyword != null && state.shops.isEmpty() && generalShopTerm(state.keyword))
            state.keyword = null;
        if (!flash) previousShops = updateForRead(state, text);
        // 当前页与历史结果可能并非同一家。用户补充人数或预算时，仍按明确指代查询当前对象。
        currentReference = state.turnEvents && (shop != null || product != null)
                && Objects.equals(city,state.cityCode) && category == state.category
                && Dialogue.fallback(text).index() == 0
                && has(text,"这家|本店|这款|这个套餐|这间|这份")
                && !has(text,"换一家|换一批|重新开始|重新推荐|换个需求");
        if (currentReference) {
            state.shopId = shop;
            state.productId = product;
        }
        candidates = state.last;
        if (state.mildOnly || state.budget > 0 || state.people > 0) candidates = filter(candidates);
        Set<String> allowed = new TreeSet<>(AgentPort.DESCRIPTIONS.keySet());
        allowed.removeAll(Set.of("previewPurchase", "previewCancel"));
        if (!personal.containsKey("ORDERS")) allowed.remove("listMyOrders");
        if (!personal.containsKey("WALLET")) allowed.remove("listMyVouchers");
        if (policy != null) allowed.removeIf(name -> !policy.permits(name));
        if (flash) allowed.clear();
        messages.add(Message.text("system", POLICY + (policy == null ? "" : "\n" + policy.guidance(state))));
        messages.add(
                Message.text(
                        "user",
                        describe(state)
                                + "。0为未说明。"
                                + "已知偏好（仅作参考）="
                                + preferences
                                + "；上次主题="
                                + Objects.toString(state.goal, "无")
                                + "；已展示="
                                + facts(previousShops.isEmpty() ? candidates : previousShops)
                                + "；当前页面="
                                + (state.productId != null
                                        ? "商品"
                                        : state.shopId != null ? "门店" : "列表")
                                + "。本轮问题："
                                + clean(text)));
        String prose = "";
        int toolLimit = policy == null ? 8 : policy.config().tools().maxCalls();
        boolean summarize = false;
        for (int i = 0; i < 4; i++) {
            checkTime();
            progress.accept(i == 0 ? "PLANNING" : "ANSWER");
            boolean finalStep = i == 3 || summarize || toolCount >= toolLimit || selectionComplete();
            if (finalStep && !flash && missingTools())
                throw new IllegalStateException("missing requested evidence");
            boolean recommendations = lookedUp && (is("SHOP") || is("PRODUCT"))
                    && (state.travelMode == null || sawRoute) && personal.isEmpty();
            if (publish != null && (flash || recommendations && !missingTools()
                    && (finalStep || is("PRODUCT") || "SHOPS".equals(Dialogue.fallback(text).name())
                        || state.budget == 0 && state.people == 0 && !state.mildOnly))) {
                return summarize(flash, flashAvailable);
            }
            if (finalStep && lookedUp && !summarize) {
                messages.add(Message.text("user", "事实查询已经结束，不再调用工具。仅依据已返回资料按要求选出候选，"
                        + "第一行用方括号写候选序号，第二行用简短中文说明具体理由。"
                        + "不要重复数值、链接或天气来源，不要输出工具名称、标签或代码。"));
            }
            Step step =
                    port.complete(
                            flash && flashAvailable,
                            List.copyOf(messages),
                            finalStep ? Set.of() : allowed,
                            deadline);
            if (step.calls().isEmpty()) {
                if (!flash && i < 3 && missingTools()) {
                    messages.add(Message.text("user", "请先完成缺少的事实查询，不要猜测。" + required()));
                    continue;
                }
                prose = step.text();
                break;
            }
            if (finalStep || flash)
                throw new IllegalStateException("tool budget");
            if (step.calls().size() > toolLimit - toolCount) {
                // 不截断并行调用。已有完整证据时，丢弃整批额外请求，仅让模型总结已查到的事实。
                if (!lookedUp || missingTools()) throw new IllegalStateException("tool budget");
                for (Call call : step.calls()) {
                    if (!allowed.contains(call.name())) throw new IllegalArgumentException("unknown tool");
                    validate(call);
                }
                messages.add(Message.text("user", "查询次数已达限制。仅依据上面已返回的事实和候选给出建议。"));
                summarize = true;
                continue;
            }
            messages.add(new Message("assistant", step.text(), step.calls(), null));
            for (Call call : step.calls()) {
                checkTime();
                if (!allowed.contains(call.name()))
                    throw new IllegalArgumentException("unknown tool");
                validate(call);
                toolCount++;
                String key =
                        call.name()
                                + new TreeMap<>(call.args())
                                + (Set.of(
                                                        "listProducts",
                                                        "readReviews",
                                                        "readPosts",
                                                        "planRoute",
                                                        "compareProducts")
                                                .contains(call.name())
                                        ? candidates.stream().map(Card::id).toList().toString()
                                        : "");
                // 门店按实际 Query 复用结果，避免模型换一个泛词重查，或取到上一次关键词的候选。
                boolean shopSearch = call.name().equals("searchShops");
                String value = shopSearch ? null : results.get(key);
                if (value == null) {
                    value = invoke(call);
                    if (!shopSearch) results.put(key, value);
                }
                messages.add(new Message("tool", value, List.of(), call.id()));
            }
        }
        checkTime();
        if (missingTools() && !flash) {
            throw new IllegalStateException("missing requested evidence");
        }
        if (!lookedUp) candidates = List.of();
        return answer(prose, flash);
    }

    private static final Pattern GROUP =
            Pattern.compile("^\\s*\\[([1-9][0-9]?)\\]\\s*(.{1,180})$");
    private static final Pattern UNSAFE =
            Pattern.compile("(?i)DSML|tool[_-]?calls?|function[_-]?calls?|invoke|parameter|think|"
                    + "[<>{}＜＞｜|\\[\\]#@]|https?[:：]|www\\.|\\w+\\.\\w+|"
                    + "支付|购买|下单|提交|核销|退款|取消|抵扣|免单|扣款|保证|验证码|二维码|已隐藏|"
                    + "库存|余量|有位|售罄|营业中|已营业|[0-9¥￥℃]|[零一二两三四五六七八九十百千万]+[元度折分]|"
                    + "气温|天气|今天.*[冷热雨雪晴温]|当前.*[冷热雨雪晴温]|步行|公里|分钟|到达");

    /** 一次请求完成多条建议。只有完整记录通过校验后才可见，后续不得改变已发顺序。 */
    private Reply summarize(boolean flash, boolean flashAvailable) {
        var records = new ArrayList<Integer>();
        var captions = new ArrayList<String>();
        StringBuilder pending = new StringBuilder();
        boolean ordered = !"RECOMMENDED".equals(state.sort) || state.travelMode != null;
        if (!flash) {
            messages.add(Message.text("user", "事实查询已经结束。逐店输出，每行格式为 [序号]一句推荐理由，"
                    + "每行结尾换行，最多三行。用户指定数量时，符合要求的候选充足就按指定数量选，"
                    + "不足时只列符合要求的，不为凑数放宽条件。每行使用不同的最新候选序号。"
                    + "理由不重复店名，不含数字、价格、链接、序号、气象、路程或操作承诺。"
                    + (ordered ? "须按候选原序输出。" : "") + "候选为：" + facts(candidates)));
        }
        Consumer<String> record = line -> {
            checkTime();
            if (line.isBlank() || captions.size() >= 3) return;
            Card card = null;
            int ref = -1;
            if (!flash) {
                var matcher = GROUP.matcher(line.strip());
                if (!matcher.matches()) return;
                ref = Integer.parseInt(matcher.group(1));
                if (ref > candidates.size() || records.contains(ref)
                        || ordered && ref != records.size() + 1) return;
                card = candidates.get(ref - 1);
                if (!accepts(state, card) || card.actionId() != null
                        || records.stream().map(index -> candidates.get(index-1).id())
                            .anyMatch(card.id()::equals)) return;
                line = matcher.group(2);
            }
            String reason = clean(line);
            if (reason.isBlank() || UNSAFE.matcher(reason).find()
                    || has(reason, "推荐去|建议去|店名|位于|地址|商家电话|营业时间|停车位|还在营业|剩余库存|点击链接|扫码|加微信")
                    || has(reason, "不辣|无辣") && (card == null || !"NONE".equals(card.spiceLevel()))) return;
            if (card != null) {
                String source = Objects.toString(card.title(),"") + Objects.toString(card.detail(),"");
                var names = Pattern.compile("[\\p{IsHan}]{2,20}(?:餐厅|酒楼|饭庄|饭店|门店|分店|面馆|茶楼|火锅店)").matcher(reason);
                while (names.find()) {
                    String name = names.group();
                    if (!source.contains(name) && !name.startsWith("这家") && !name.startsWith("这间")) return;
                }
                for (Card other : candidates) {
                    if (other != card && other.title() != null && !other.title().isBlank()
                            && reason.contains(other.title())) return;
                }
            }
            String display = captions.isEmpty() && !weatherReport.isEmpty() ? weatherReport + "。" + reason : reason;
            publish.accept(display, card);
            if (card != null) records.add(ref);
            captions.add(reason);
        };
        port.summarize(flash && flashAvailable, List.copyOf(messages), deadline, part -> {
            checkTime();
            for (int i = 0; i < part.length(); i++) {
                char ch = part.charAt(i);
                if (ch != '\n') pending.append(ch);
                if (pending.length() > 2048) throw new IllegalArgumentException("record too long");
                if (ch == '\n' || flash && "。！？".indexOf(ch) >= 0) {
                    record.accept(pending.toString());
                    pending.setLength(0);
                }
            }
        });
        record.accept(pending.toString());
        checkTime();
        if (captions.isEmpty()) return answer("", flash);
        if (ordered && !records.isEmpty()) {
            var remainder = candidates.subList(records.size(), candidates.size());
            candidates = List.copyOf(candidates.subList(0, records.size()));
            Reply reply = answer(String.join(" ", captions), flash);
            state.remaining = List.copyOf(remainder);
            return reply;
        }
        String selected = records.isEmpty() ? "" : records.toString();
        return answer(selected + String.join(" ", captions), flash);
    }

    private boolean missingTools() {
        return !required().isBlank();
    }

    /** 门店已经查到时不再让模型逐店重复查询。天气、路线和明确的套餐要求仍须先满足。 */
    private boolean selectionComplete() {
        if (!lookedUp || missingTools()) return false;
        return switch (Dialogue.fallback(text).name()) {
            case "SHOPS" -> is("SHOP") && completed.contains("searchShops")
                    && state.budget == 0 && state.people == 0 && !state.mildOnly;
            case "PRODUCTS" -> completed.contains("listProducts") && !has(text, "对比|比较|哪个好");
            default -> false;
        };
    }

    private String required() {
        var missing = new StringJoiner(" ");
        if (weather(text) && !sawWeather) missing.add("getWeather");
        if (routing(text) && !sawRoute) missing.add("planRoute");
        String requested =
                switch (Dialogue.fallback(text).name()) {
                    case "REVIEWS" -> "readReviews";
                    case "POSTS" -> "readPosts";
                    case "ORDERS" -> "listMyOrders";
                    case "WALLET" -> "listMyVouchers";
                    case "MORE" -> "nextPage";
                    case "PRODUCTS" -> "listProducts";
                    default -> null;
                };
        if (requested != null && !completed.contains(requested)) missing.add(requested);
        else if (!lookedUp
                && has(text, "吃|玩|推荐|门店|附近|评价|套餐|价格|换一批|券包|订单|多少钱|人均|预算|人$|个人|合计|总共|不辣|电影|门票"))
            missing.add("请查询对应的平台数据");
        return missing.toString();
    }

    private void checkTime() {
        if (!fresh.getAsBoolean() || Thread.currentThread().isInterrupted() || System.nanoTime() >= deadline)
            throw new IllegalStateException("turn expired");
    }

    private static void validate(Call c) {
        for (var a : c.args().entrySet()) {
            if (a.getKey().equals("ref")
                    && Set.of("listProducts", "readReviews", "readPosts", "planRoute")
                            .contains(c.name())
                    && a.getValue().matches("[1-9][0-9]?")) continue;
            if (a.getKey().equals("keyword")
                    && c.name().equals("searchShops")
                    && a.getValue().length() <= 30) continue;
            throw new IllegalArgumentException("tool arguments");
        }
    }

    private boolean generalShopTerm(String keyword) {
        String term = keyword.strip();
        if (text.contains("“" + term + "”") || text.contains("\"" + term + "\"")
                || text.contains("叫" + term) || text.contains("名为" + term)) return false;
        String city = city(state.cityCode);
        if (term.startsWith(city)) {
            term = term.substring(city.length()).strip();
            if (term.startsWith("市")) term = term.substring(1).strip();
        }
        return GENERAL_SHOP_TERM.matcher(term).matches();
    }

    private String invoke(Call call) {
        progress.accept(
                switch (call.name()) {
                    case "getWeather" -> "WEATHER";
                    case "planRoute" -> "ROUTE";
                    default -> "SEARCH";
                });
        int ref = Integer.parseInt(call.args().getOrDefault("ref", "0"));
        int explicit = Dialogue.fallback(text).index();
        if (explicit > 0 && ref > 0 && ref != explicit)
            throw new IllegalArgumentException("different reference");
        if (explicit > 0) ref = explicit;
        switch (call.name()) {
            case "getWeather" -> {
                sawWeather = true;
                try {
                    var w = port.weather(state.cityCode, has(text, "明天|后天|未来|周末|预报"), deadline);
                    weatherReport =
                            w.city() + " " + w.description() + "（发布于" + w.reportTime() + "）";
                    evidence.add(weatherReport);
                    return weatherReport;
                } catch (RuntimeException unavailable) {
                    warnings.add("天气暂不可用，以下未采用实时天气");
                    return "天气查询失败，禁止推测实际温度和天气";
                }
            }
            case "readPreferences" -> {
                return preferences.toString();
            }
            case "searchShops" -> {
                String keyword = call.args().get("keyword");
                if (keyword != null && !keyword.isBlank() && text.contains(keyword) && !generalShopTerm(keyword))
                    state.keyword = keyword;
                state.page = 1;
                candidates = search();
            }
            case "nextPage" -> {
                require("searchShops");
                candidates = filter(state.remaining);
                if (candidates.isEmpty() && !state.shops.isEmpty()) {
                    state.page = Math.max(1, state.page) + 1;
                    candidates = search();
                }
            }
            case "listProducts" -> {
                String shop = previousShops.isEmpty() ? resolveShop(ref) : previousShops.get(ref - 1).shopId();
                if (ref > 0 && shop == null && !(currentReference && state.productId != null))
                    return "门店序号不在当前结果中，请用户重新选择";
                var gathered = new ArrayList<Card>();
                if (shop != null) gathered.addAll(sources.products(shop, null));
                else if (state.productId != null)
                    gathered.addAll(sources.products(null, state.productId));
                else {
                    List<Card> shops = is("SHOP") ? candidates : search(false);
                    for (Card c : shops.stream().limit(5).toList()) {
                        checkTime();
                        gathered.addAll(sources.products(c.id(), null));
                    }
                }
                candidates = filter(gathered);
            }
            case "compareProducts" -> {
                require("listProducts");
                var list = is("PRODUCT") ? candidates : state.products;
                candidates =
                        filter(list).stream()
                                .sorted(
                                        Comparator.comparing(
                                                Card::payAmount,
                                                Comparator.nullsLast(Comparator.naturalOrder())))
                                .toList();
            }
            case "readReviews", "readPosts" -> {
                String shop = resolveShop(ref);
                if (shop == null) return "尚未确定门店，请用户选择";
                state.shopId = shop;
                candidates =
                        sources.content(
                                call.name().equals("readReviews") ? "REVIEWS" : "POSTS", shop);
                evidence.add("门店内容样本 " + candidates.size() + " 条");
            }
            case "planRoute" -> {
                if (ref > 0) {
                    if (ref > state.last.size())
                        throw new IllegalArgumentException("invalid reference");
                    var chosen = state.last.get(ref - 1);
                    if (!Set.of("SHOP", "PRODUCT").contains(chosen.kind()))
                        throw new IllegalArgumentException("invalid destination");
                    candidates = List.of(chosen);
                } else if (candidates.isEmpty() && !lookedUp) {
                    if (state.shopId != null || state.productId != null) {
                        require("listProducts");
                        candidates = filter(sources.products(state.shopId, state.productId));
                    }
                    else candidates = search();
                }
                candidates = routes(candidates);
            }
            case "listMyOrders" -> candidates = personal.get("ORDERS");
            case "listMyVouchers" -> candidates = personal.get("WALLET");
            default -> throw new IllegalArgumentException("unknown tool");
        }
        completed.add(call.name());
        lookedUp = true;
        if (!candidates.isEmpty()
                && state.travelMode != null
                && !call.name().equals("planRoute")
                && (is("SHOP") || is("PRODUCT"))) sawRoute = false;
        return facts(candidates) + "；限制：" + warnings;
    }

    private String resolveShop(int ref) {
        if (currentReference) return state.shopId;

        if (ref > 0) {
            var list =
                    Dialogue.fallback(text).index() > 0
                            ? state.last
                            : is("SHOP") || is("PRODUCT") ? candidates : state.shops;
            return ref > list.size()
                            || !Set.of("SHOP", "PRODUCT").contains(list.get(ref - 1).kind())
                    ? null
                    : list.get(ref - 1).shopId();
        }
        return state.shopId;
    }

    private List<Card> search() {
        return search(true);
    }

    private List<Card> search(boolean estimate) {
        require("searchShops");
        if (state.cityCode == null || state.cityCode.isBlank()) {
            warnings.add("请先选定城市");
            return List.of();
        }
        String sort =
                state.longitude == null && "DISTANCE".equals(state.sort)
                        ? "RECOMMENDED"
                        : state.sort;
        var query = new Query(state.cityCode, state.longitude, state.latitude, state.category,
                state.keyword, sort, Math.max(1, state.page));
        var shops = shopResults.computeIfAbsent(query, sources::shops);
        if ("RECOMMENDED".equals(sort) && !preferences.isEmpty()) {
            shops =
                    shops.stream()
                            .sorted(Comparator.comparingInt(this::preferenceScore).reversed())
                            .toList();
        }
        if (!estimate || state.budget <= 0 || state.clarifyBudget) return shops;
        return shops.stream()
                .filter(
                        c ->
                                c.payAmount() != null
                                        && c.payAmount()
                                                <= state.totalBudgetCents()
                                                        / Math.max(1, state.people))
                .toList();
    }

    private int preferenceScore(Card card) {
        String display = card.title() + " " + card.detail();
        int score = 0;
        for (var entry : preferences.entrySet()) {
            if (display.contains(entry.getKey())) {
                if ("多推荐".equals(entry.getValue())) score += 2;
                if ("少推荐".equals(entry.getValue())) score -= 2;
            }
            if ("口味".equals(entry.getKey())
                    && "不吃辣".equals(entry.getValue())
                    && "NONE".equals(card.spiceLevel())) score++;
        }
        return score;
    }

    private List<Card> filter(List<Card> items) {
        if (state.mildOnly
                && items.stream()
                        .anyMatch(c -> "PRODUCT".equals(c.kind()) && c.spiceLevel() == null)) {
            warnings.add("辣度未知的套餐已排除，请向门店确认");
        }
        List<Card> list = items.stream().filter(c -> accepts(state, c)).limit(20).toList();
        if ("RECOMMENDED".equals(state.sort) && !preferences.isEmpty())
            list =
                    list.stream()
                            .sorted(Comparator.comparingInt(this::preferenceScore).reversed())
                            .toList();
        tooFew = list.isEmpty();
        missingPeople =
                state.people > 1
                        && list.stream()
                                .anyMatch(c -> c.minPeople() == null || c.maxPeople() == null);
        return list;
    }

    private List<Card> routes(List<Card> input) {
        require("planRoute");
        sawRoute = true;
        input =
                input.stream()
                        .map(c -> c.location(c.longitude(), c.latitude(), null, null, null, null))
                        .toList();
        if (state.longitude == null || state.latitude == null || !matchesOrigin(state, text)) {
            warnings.add("请在小程序选择出发点，暂时无法估算路线");
            return state.walkMinutes > 0 ? List.of() : input;
        }
        var origin =
                new Point(
                        state.longitude,
                        state.latitude,
                        Objects.toString(state.originLabel, "当前位置"));
        boolean drive = "DRIVE".equals(state.travelMode);
        var out = new ArrayList<Card>();
        Map<String, Card> checked = new HashMap<>();
        for (Card item : input) {
            if (!Set.of("SHOP", "PRODUCT").contains(item.kind()) || item.shopId() == null) continue;
            if (checked.size() >= 3 && !checked.containsKey(item.shopId())) break;
            checkTime();
            try {
                var c = checked.get(item.shopId());
                if (!checked.containsKey(item.shopId())) {
                    checked.put(item.shopId(), null);
                    Point end = sources.destination(item.shopId());
                    var route = port.route(origin, end, drive, deadline);
                    c =
                            item.location(
                                    end.longitude(),
                                    end.latitude(),
                                    route.meters(),
                                    route.seconds(),
                                    drive ? "DRIVE" : "WALK",
                                    origin.label());
                    checked.put(item.shopId(), c);
                }
                if (c != null
                        && (state.walkMinutes == 0 || c.routeSeconds() <= state.walkMinutes * 60L))
                    out.add(
                            item.location(
                                    c.longitude(),
                                    c.latitude(),
                                    c.routeMeters(),
                                    c.routeSeconds(),
                                    c.travelMode(),
                                    origin.label()));
            } catch (RuntimeException unavailable) {
                if (!warnings.contains("部分门店路线无法核实")) warnings.add("部分门店路线无法核实");
            }
        }
        if (!out.isEmpty()) evidence.add((drive ? "驾车" : "步行") + "路线 · 门店坐标可能为参考点，请核对实际入口");
        if (out.isEmpty() && state.walkMinutes == 0) return input;
        return out.stream().sorted(Comparator.comparing(Card::routeSeconds)).toList();
    }

    private boolean is(String kind) {
        return !candidates.isEmpty() && kind.equals(candidates.getFirst().kind());
    }

    private static String facts(List<Card> items) {
        StringJoiner lines = new StringJoiner("\n");
        int i = 0;
        for (Card c : items.stream().limit(20).toList()) {
            String brief = clean(c.title() + " " + c.detail());
            if (c.kind().equals("ORDER") || c.kind().equals("VOUCHER")) {
                lines.add(++i + " " + c.kind() + " 本人记录，状态和权益见卡片");
                continue;
            }
            lines.add(
                    ++i
                            + " "
                            + c.kind()
                            + " "
                            + brief
                            + (c.payAmount() == null ? "" : " 金额分=" + c.payAmount())
                            + (c.routeSeconds() == null ? "" : " 路线秒=" + c.routeSeconds())
                            + (c.spiceLevel() == null ? "" : " 辣度=" + c.spiceLevel())
                            + (c.servingTemperature() == null
                                    ? ""
                                    : " 温度=" + c.servingTemperature()));
        }
        return items.isEmpty() ? "无候选" : lines.toString();
    }

    private Reply answer(String raw, boolean flash) {
        // 内部协议文本既不是可执行指令，也不能展示给消费者，包括被截断的标记。
        if (Pattern.compile("(?i)DSML|[<＜]\\s*[/|｜]?(?:tool[_-]?calls?|function[_-]?calls?|invoke|parameter|think)\\b"
                + "|[\"'](?:tool_calls|function_call)[\"']\\s*:").matcher(raw).find()) raw = "";
        if (state.travelMode != null && !sawRoute && (is("PRODUCT") || is("SHOP"))) {
            candidates = routes(candidates);
            raw = "";
        }
        if (!personal.isEmpty() && !is("ORDER") && !is("VOUCHER") && !has(text, "推荐|吃|玩|附近")) {
            candidates = personal.values().iterator().next();
            lookedUp = true;
            raw = "";
        }
        boolean keepOrder = !"RECOMMENDED".equals(state.sort) || state.travelMode != null;
        var selected = new LinkedHashSet<Card>();
        var m = Pattern.compile("^\\s*\\[([0-9, ，]{1,24})\\]").matcher(raw);
        if (m.find()) {
            if (!keepOrder)
                for (String token : m.group(1).split("[,， ]+")) {
                    if (!token.matches("[1-9][0-9]?")) continue;
                    int index = Integer.parseInt(token);
                    if (index <= candidates.size() && selected.size() < 3)
                        selected.add(candidates.get(index - 1));
                }
            raw = raw.substring(m.end());
        }
        if (selected.isEmpty()) selected.addAll(candidates.stream().limit(3).toList());
        var cards = List.copyOf(selected);
        if (is("SHOP") || is("PRODUCT")) {
            state.orders = List.of();
            state.orderId = state.voucherId = null;
            state.remaining = candidates.stream().filter(c -> !selected.contains(c)).toList();
            state.shops = is("SHOP") ? cards : List.of();
            state.products = is("PRODUCT") ? cards : List.of();
            state.shopId =
                    cards.size() == 1 || cards.stream().map(Card::shopId).distinct().count() == 1
                            ? cards.getFirst().shopId()
                            : null;
            state.productId = is("PRODUCT") && cards.size() == 1 ? cards.getFirst().id() : null;
        }
        if (lookedUp && !is("REVIEW") && !is("POST")) {
            if (!is("SHOP") && !is("PRODUCT")) state.remaining = List.of();
            state.last = cards;
            if (is("ORDER")) {
                state.orders = cards;
                state.orderId = cards.size() == 1 ? cards.getFirst().id() : null;
            } else if (is("VOUCHER"))
                state.voucherId = cards.size() == 1 ? cards.getFirst().id() : null;
            if (cards.isEmpty()) state.resetSelection();
        }
        if (is("SHOP") || is("PRODUCT")) state.goal = state.category == 2 ? "休闲娱乐" : "餐饮";
        if (missingPeople && is("PRODUCT")) warnings.add("部分套餐适用人数未核实");
        String advice = clean(raw);
        if (is("SHOP") && state.mildOnly) warnings.add("门店不代表套餐辣度，请先核对套餐");
        if (has(
                        advice,
                        "已支付|已(为你|帮你)?(购买|确认|取消|下单)|支付成功|已扣款|已提交|验证码|二维码|免单|抵扣|下单成功|取消成功|已退款|已核销|保证有位|保证到达|已隐藏|[0-9]+ *[元度℃分]|¥|￥")
                || (weatherReport.isEmpty() && has(advice, "今天.*(冷|热|雨|雪|晴|温)|目前天气"))
                || (has(advice, "不辣|无辣")
                        && (cards.isEmpty()
                                || !cards.stream().allMatch(c -> "NONE".equals(c.spiceLevel())))))
            advice = "";
        if (!personal.isEmpty() && (is("ORDER") || is("VOUCHER")))
            advice = is("ORDER") ? "订单状态以卡片为准。" : "以下是已购券，到店使用前请确认有效期和剩余次数。";
        if (sawRoute && evidence.stream().noneMatch(e -> e.contains("路线"))) advice = "";
        if (lookedUp && cards.isEmpty())
            advice = tooFew ? "没有找到符合全部条件的套餐，是否调整条件？" : "暂时没有可核实的匹配项，请换个条件。";
        if (advice.isBlank()) advice = cards.isEmpty() ? "目前没有足够资料给出建议。" : "已根据查询结果筛选，价格和使用条件请看卡片。";
        if (!weatherReport.isEmpty()) advice = weatherReport + "。" + advice;
        List<String> followUps = List.of();
        if (!flash && (is("SHOP") || is("PRODUCT"))) {
            evidence.add("平台" + (is("SHOP") ? "门店（人均为估算）" : "在售套餐"));
            if (state.clarifyBudget) {
                advice += "这个预算是人均还是总共？";
                followUps = List.of("人均", "合计");
            } else if (state.people == 0) {
                if (!advice.contains("？")) advice += "今天几个人？";
                followUps = List.of("两个人", "四个人", "换一批");
            } else followUps = List.of("换一批", is("SHOP") ? "第一家的评价" : "对比套餐");
        }
        if (!warnings.isEmpty()) advice += " " + String.join("。", warnings) + "。";
        return new Reply(
                advice,
                cards,
                ++state.version,
                null,
                null,
                "COMPLETED",
                "AI",
                null,
                null,
                List.copyOf(warnings),
                followUps,
                List.copyOf(evidence),
                false);
    }
}
