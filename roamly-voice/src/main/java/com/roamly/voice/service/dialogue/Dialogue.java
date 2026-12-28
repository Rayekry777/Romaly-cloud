package com.roamly.voice.service.dialogue;

import com.roamly.voice.service.agent.Constraints;
import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Pattern;

/** 两个后端共享的对话规则，不提供直接执行交易的工具。 */
public final class Dialogue {
    private Dialogue() {}

    public record Card(
            String kind,
            String id,
            String shopId,
            String title,
            String detail,
            Long payAmount,
            String actionId,
            String expiresAt,
            Double longitude,
            Double latitude,
            Long routeMeters,
            Long routeSeconds,
            String travelMode,
            String originLabel,
            Integer minPeople,
            Integer maxPeople,
            String spiceLevel,
            String servingTemperature) {
        public Card(
                String kind,
                String id,
                String shopId,
                String title,
                String detail,
                Long payAmount,
                String actionId,
                String expiresAt) {
            this(
                    kind, id, shopId, title, detail, payAmount, actionId, expiresAt, null, null,
                    null, null, null, null, null, null, null, null);
        }

        public Card dining(Integer min, Integer max, String spice, String temperature) {
            return new Card(
                    kind,
                    id,
                    shopId,
                    title,
                    detail,
                    payAmount,
                    actionId,
                    expiresAt,
                    longitude,
                    latitude,
                    routeMeters,
                    routeSeconds,
                    travelMode,
                    originLabel,
                    min,
                    max,
                    spice,
                    temperature);
        }

        public Card location(
                Double lon, Double lat, Long meters, Long seconds, String mode, String origin) {
            return new Card(
                    kind,
                    id,
                    shopId,
                    title,
                    detail,
                    payAmount,
                    actionId,
                    expiresAt,
                    lon,
                    lat,
                    meters,
                    seconds,
                    mode,
                    origin,
                    minPeople,
                    maxPeople,
                    spiceLevel,
                    servingTemperature);
        }

        public static Card item(
                String kind, String id, String shop, String title, String detail, Long cents) {
            return new Card(kind, id, shop, title, detail, cents, null, null);
        }
    }

    public record Reply(
            String caption,
            List<Card> cards,
            long contextVersion,
            String activeActionId,
            String turnId,
            String status,
            String mode,
            String stage,
            Integer pollAfterMs,
            List<String> warnings,
            List<String> followUps,
            List<String> evidence,
            boolean canTrade,
            String generation,
            long seq,
            String conversationId,
            Long revision) {
        public Reply(String caption, List<Card> cards, long contextVersion, String activeActionId,
                String turnId, String status, String mode, String stage, Integer pollAfterMs,
                List<String> warnings, List<String> followUps, List<String> evidence, boolean canTrade) {
            this(caption, cards, contextVersion, activeActionId, turnId, status, mode, stage,
                    pollAfterMs, warnings, followUps, evidence, canTrade, null, 0, null, null);
        }

        /** 绑定轮次代次和云端会话版本，旧客户端仍读取原有结果。 */
        public Reply tracked(State state, String generation, long seq) {
            return new Reply(caption, cards, contextVersion, activeActionId, turnId, status,
                    mode, stage, pollAfterMs, warnings, followUps, evidence, canTrade,
                    generation, seq, state.conversationId,
                    state.conversationId == null ? null : state.historyRevision);
        }
        public Reply(String caption, List<Card> cards, long version, String action) {
            this(
                    caption,
                    cards,
                    version,
                    action,
                    null,
                    "COMPLETED",
                    "BASIC",
                    null,
                    null,
                    List.of(),
                    List.of(),
                    List.of(),
                    false);
        }

        public Reply finish(String turn, boolean ai, boolean trade) {
            return new Reply(
                    caption,
                    cards,
                    contextVersion,
                    trade ? activeActionId : null,
                    turn,
                    "COMPLETED",
                    ai ? "AI" : "BASIC",
                    null,
                    null,
                    warnings,
                    followUps,
                    evidence,
                    trade);
        }

        public Reply {
            cards = List.copyOf(cards);
        }
    }

    public record Query(
            String cityCode,
            Double longitude,
            Double latitude,
            int categoryId,
            String keyword,
            String sort,
            int page) {}

    public record Intent(
            String name,
            String keyword,
            int index,
            int quantity,
            int category,
            int budgetYuan,
            int people,
            String sort) {}

    public record TradeRequest(
            String sessionId,
            String turnId,
            long version,
            String op,
            String shopId,
            String targetId,
            int quantity,
            String filter) {}

    public interface Tools {
        List<Card> shops(Query query);

        List<Card> content(String type, String shopId);

        List<Card> products(String shopId, String productId);

        List<Card> trade(TradeRequest request);
    }

    public static final class State {
        public String conversationId;
        public long historyRevision, historyGeneration;
        public boolean assistantV2;
        public TradeTurn.Question question;
        public String pageKey;
        public boolean turnEvents, interruptible, cloudHistory, routePatch;
        public String sessionId, owner, cityCode, shopId, productId, orderId, voucherId, pending;
        public Double longitude, latitude;
        public long version;
        public String policyStamp;
        public int page, category = 1, budget, people;
        public boolean clarifyBudget, perHead, mildOnly, noCilantro, negotiated, memoryEnabled;
        public String originLabel, travelMode;
        public int walkMinutes;
        public List<Card> remaining = List.of();
        public String goal;

        public long totalBudgetCents() {
            return budget * 100L * (perHead ? Math.max(1, people) : 1);
        }

        public void resetSelection() {
            last = shops = products = orders = remaining = List.of();
            clearPageSelection();
        }

        /** 取消页面标签不改变公开候选的展示顺序。私有订单与券必须重新获取。 */
        public void clearPageSelection() {
            pageKey = null;
            question = null;
            shopId = productId = orderId = voucherId = null;
            orders = List.of();
            last = last.stream().filter(card -> java.util.Set.of("SHOP", "PRODUCT", "POST", "REVIEW")
                    .contains(card.kind())).toList();
        }

        public String keyword, sort = "RECOMMENDED";
        public List<Card> last = List.of(),
                shops = List.of(),
                products = List.of(),
                orders = List.of();

        void selectShop(String id) {
            if (!Objects.equals(id, shopId)) {
                productId = null;
                orderId = null;
                voucherId = null;
                products = List.of();
                orders = List.of();
            }
            shopId = id;
        }

        TradeRequest req(String turn, String op, String target, int qty, String filter) {
            return new TradeRequest(sessionId, turn, version, op, shopId, target, qty, filter);
        }

        Reply say(String message) {
            return new Reply(message, List.of(), version, pending);
        }
    }

    public static String money(long cents) {
        return BigDecimal.valueOf(cents, 2).toPlainString() + "元";
    }

    static int number(String text, String pattern) {
        var matcher = Pattern.compile(pattern).matcher(text);
        if (!matcher.find()) return 0;
        String value = matcher.group(1).replace('两', '二');
        return Character.isDigit(value.charAt(0))
                ? Integer.parseInt(value)
                : "零一二三四五六七八九十".indexOf(value);
    }

    private static boolean has(String s, String pattern) {
        return Pattern.compile(pattern).matcher(s).find();
    }

    /** 否定交易与新的查询可以出现在同一句。绝不能将“别下单”解释为购买。 */
    public static boolean declinesTrade(String text) {
        return has(text, "算了|撤回|放弃|先不[，。！! ]*$|(?:不要|不用|不想|不必|不能|不可|暂不|不|别|禁止|无需)"
                + "(?:再|直接|自动|替我|帮我|给我|为我|立即|现在|确认|去){0,4}(?:购买|买|下(?:一?个|一笔)?(?:订)?单|订购|确认|取消|支付|提交|退订)");
    }

    public static boolean onlyWithdraw(String text) {
        return declinesTrade(text) && !has(text,"推荐|查询|看看|看下|看一看|查查|帮我找|比较|对比|哪家|哪个好|吃什么|怎么走|有哪些|多少钱|换一批");
    }

    /** 未配置模型或模型超时时，明确指令仍可使用。 */
    public static Intent fallback(String s) {
        String name;
        if (declinesTrade(s)) {
            if (onlyWithdraw(s)) name="HELP";
            else if (has(s,"订单|待支付|待付款")) name="ORDERS";
            else if (has(s,"对比|比较|哪个好")) name="COMPARE";
            else if (has(s,"评价|点评|口碑")) name="REVIEWS";
            else name="SHOPS";
        }
        else if (TradeTurn.inquiry(s) && has(s,"订单|买过|下单记录|下单时间")) name = "ORDERS";
        else if (TradeTurn.inquiry(s) && has(s,"买|下单|取消|退订")) name = "HELP";
        else if (!TradeTurn.eligible(s) && has(s,"帮我下个单|没说要买|他让我|她让我|帮我下单|取消第")) name = "HELP";
        else if (has(s, "取消.*单|退订|取消第[一二两三四五六七八九十0-9]+个")) name = "CANCEL";
        else if (has(s,"下(?:一?个|一笔)?(?:订)?单|订购|帮我订(?:一|两)|(?:来|要|改成|改为|换成|整)[一二两三四五六七八九十0-9]+[份张件套]") && !has(s,"不是.*[份张件]|查.*单|看.*单|已下|刚下")) name = "BUY";
        else if (has(s, "订单|待付款|待支付|买过")) name = "ORDERS";
        else if (has(s, "券包|我的.*券|快过期|到期|我有.*券|未使用|可用.*券")) name = "WALLET";
        else if (has(s, "评价|点评|差评|口碑")) name = "REVIEWS";
        else if (has(s, "笔记|探店|动态")) name = "POSTS";
        else if (has(s, "买") && TradeTurn.eligible(s)) name = "BUY";
        else if (has(s, "对比|比较|哪个好")) name = "COMPARE";
        else if (has(s, "套餐|优惠券|团购|有什么券|双人券|这张券|商品")) name = "PRODUCTS";
        else if (has(s, "换一批|换一家|下一页")) name = "MORE";
        else if (has(s, "附近|找|推荐|吃|玩|餐厅|火锅|咖啡|烧烤|美食|店铺|好店")) name = "SHOPS";
        else name = "HELP";
        var k = Pattern.compile("火锅|咖啡|甜品|烧烤|烤肉|川菜|披萨|奶茶|日料|烤鱼|小吃|按摩|桌游|密室|电影|KTV").matcher(s);
        return new Intent(
                name,
                k.find() ? k.group() : null,
                number(s, "第([一二两三四五六七八九十]|[0-9]{1,3})"),
                number(s, "(?<!不是)(?<![第0-9])([一二两三四五六七八九十]|[0-9]{1,3})[份张件套]"),
                has(s, "玩|休闲|娱乐|按摩|KTV|桌游|密室|电影") ? 2 : 1,
                number(s, "(?:预算|人均|合计|总共|不超过|最多)\\s*([0-9]{1,6})"),
                number(s, "([一二两三四五六七八九十]|[0-9]{1,2})个?人"),
                has(s, "评分|高分")
                        ? "SCORE"
                        : has(s, "离我最近|最近的店|距离|近一点|最近一家") ? "DISTANCE" : "RECOMMENDED");
    }

    /** 先固定指代，再调用受限工具，最后更新实际显示的顺序。 */
    public static Reply respond(State s, String turn, String text, Intent i, Tools tools) {
        s.version++;
        if (has(text, "确认下单|确认取消|^确认[。！!]?$|同意提交|直接支付|帮我支付") && !text.contains("不") && !declinesTrade(text))
            return s.say("交易只能点击有效的确认卡提交，支付请在订单页手动完成。");
        if (s.pending != null) {
            tools.trade(s.req(turn, "DISMISS", null, 0, null));
            s.pending = null;
        }
        if (onlyWithdraw(text)) return s.say("已撤回本次提议，已有订单没有改变。");
        String op = Objects.toString(i.name(), "HELP");
        if (s.clarifyBudget && has(text, "合计|总共|总计|总预算|人均")) op = "SHOPS";
        // 交易对象和数量只允许来自明确的输入及服务器已展示列表。
        if ("BUY".equals(op) || "CANCEL".equals(op)) {
            Intent explicit = fallback(text);
            if (!op.equals(explicit.name())) return s.say("请说明具体要购买的套餐或取消的订单。");
            i = explicit;
        }
        int index = i.index();
        if (index < 0 || index > 100 || i.quantity() < 0 || i.quantity() > 99)
            return s.say("请检查序号和购买数量。");
        if (index > 0) {
            if (has(text, "^第[一二三四五六七八九十0-9]+个[。！？]?$")
                    && s.shops.size() >= index
                    && s.products.size() >= index) return s.say("你指的是第几家店，还是第几款套餐？");
            String prefix = "第[一二三四五六七八九十两0-9]+";
            List<Card> choices =
                    has(text, prefix + "家")
                            ? s.shops
                            : has(text, prefix + "[款份]")
                                    ? s.products
                                    : has(text, prefix + "单") ? s.orders : s.last;
            if (index > choices.size()) return s.say("请按刚才展示的顺序选择，或告诉我是第几家店、哪款套餐。");
            Card c = choices.get(index - 1);
            if ("BUY".equals(op) && !"PRODUCT".equals(c.kind())) return s.say("请从套餐列表选择具体商品。");
            if ("CANCEL".equals(op) && !"ORDER".equals(c.kind())) return s.say("请先选择待支付订单。");
            switch (c.kind()) {
                case "SHOP" -> {
                    s.selectShop(c.id());
                    if ("HELP".equals(op)) op = "PRODUCTS";
                }
                case "PRODUCT" -> {
                    s.productId = c.id();
                    if ("HELP".equals(op))
                        return new Reply("选择了这款套餐，请核对后告诉我买几份。", List.of(c), s.version, null);
                }
                case "ORDER" -> s.orderId = c.id();
                default -> {
                    return s.say("请先选择门店、套餐或订单。");
                }
            }
        }
        List<Card> list;
        String caption;
        switch (op) {
            case "SHOPS", "MORE" -> {
                if (s.remaining.stream().anyMatch(c -> !"SHOP".equals(c.kind())))
                    s.remaining = List.of();
                boolean clarify = s.clarifyBudget && has(text, "合计|总共|总计|总预算|人均");
                if (s.cityCode == null || s.cityCode.isBlank()) return s.say("请先在首页选择城市。");
                if ("SHOPS".equals(op) && !clarify) {
                    s.page = 1;
                    s.keyword = i.keyword();
                    s.category = i.category() == 2 ? 2 : 1;
                    s.sort =
                            Set.of("SCORE", "SALES", "DISTANCE")
                                            .contains(Objects.toString(i.sort(), ""))
                                    ? i.sort()
                                    : "RECOMMENDED";
                    s.budget = i.budgetYuan();
                    s.people = i.people();
                    s.resetSelection();
                    s.clarifyBudget =
                            s.budget > 0 && s.people > 1 && !has(text, "人均|合计|总共|总计|总预算|一共");
                    if (s.clarifyBudget) return s.say(s.budget + "元是合计预算，还是人均预算？");
                } else if (!clarify && s.remaining.isEmpty()) s.page = Math.max(1, s.page + 1);
                if (clarify || "SHOPS".equals(op)) s.perHead = has(text, "人均");
                s.clarifyBudget = false;
                if (s.longitude == null && "DISTANCE".equals(s.sort)) s.sort = "RECOMMENDED";
                s.selectShop(null);
                s.productId = null;
                s.orderId = null;
                s.voucherId = null;
                s.products = List.of();
                s.orders = List.of();
                var results =
                        !s.remaining.isEmpty()
                                ? s.remaining
                                : tools.shops(
                                        new Query(
                                                s.cityCode,
                                                s.longitude,
                                                s.latitude,
                                                s.category,
                                                s.keyword,
                                                s.sort,
                                                s.page));
                if (has(text,"不吃辣|不辣|不要辣|吃不了辣|免辣|不能吃辣")) s.mildOnly=true;
                if (has(text,"可以吃辣|辣也行|辣度不限")) s.mildOnly=false;
                boolean verify=Constraints.needsProducts(s);
                if (verify) {
                    var checked=new ArrayList<Card>();
                    for (var item:results.stream().limit(10).toList()) {
                        var shop=Constraints.verifiedShop(s,item,tools.products(item.id(),null));
                        if (shop!=null) checked.add(shop);
                    }
                    list=checked;
                } else list=results;
                s.remaining = list.stream().skip(6).toList();
                list = list.stream().limit(6).toList();
                s.shops = list;
                if (list.size() == 1) s.selectShop(list.getFirst().id());
                caption = (s.longitude == null ? "按所选城市查询。" : "")
                        + (verify ? "已核对在售套餐。" : "")
                        + (Constraints.routing(text) ? "路线时间尚未核实。" : "")
                        + "可以继续问店铺评价或套餐。";
            }
            case "REVIEWS", "POSTS" -> {
                if (s.shopId == null) return s.say("想看哪家店？请告诉我是第几家。");
                list = tools.content(op, s.shopId);
                if ("REVIEWS".equals(op)) {
                    int count = list.size();
                    var low = list.stream().filter(c -> has(c.title(), "^[123] 分")).toList();
                    caption = "最近展示的" + count + "条点评中，" + low.size() + "条为3分及以下。";
                    if (text.contains("差评")) {
                        if (low.isEmpty()) return s.say(caption + "不代表全部评价。");
                        list = low;
                    }
                } else caption = "以下是这家店的探店笔记。";
            }
            case "PRODUCTS", "COMPARE" -> {
                if (s.shopId == null && s.productId == null) return s.say("先选一家店，我再帮你找套餐。");
                list = tools.products(s.shopId, s.shopId == null ? s.productId : null).stream()
                        .filter(card -> Constraints.accepts(s,card)).toList();
                if ("COMPARE".equals(op))
                    list =
                            list.stream()
                                    .sorted(
                                            Comparator.comparing(
                                                    Card::payAmount,
                                                    Comparator.nullsLast(
                                                            Comparator.naturalOrder())))
                                    .toList();
                if (text.contains("双人"))
                    list = list.stream().filter(c -> has(c.title(), "双人|两人|2人|二人")).toList();
                s.products = list;
                s.productId = list.size() == 1 ? list.getFirst().id() : null;
                if (!list.isEmpty()) s.shopId = list.getFirst().shopId();
                caption = "选好套餐可以说“买第一个”。";
                if ("COMPARE".equals(op)) {
                    caption = "已按价格从低到高排列，请对照使用条件。";
                    if (list.size() > 1
                            && list.getFirst().payAmount() != null
                            && list.getLast().payAmount() != null)
                        caption +=
                                "最高与最低价相差"
                                        + money(
                                                list.getLast().payAmount()
                                                        - list.getFirst().payAmount())
                                        + "。";
                }
            }
            case "WALLET", "ORDERS" -> {
                String filter =
                        has(text, "过期|到期")
                                ? "EXPIRING"
                                : has(text, "待付|未付|待支付")
                                        ? "PENDING"
                                        : has(text, "买过|已支付")
                                                ? "PAID"
                                                : has(text, "昨天|昨日") ? "YESTERDAY" : "ALL";
                String target = "WALLET".equals(op) ? s.voucherId : s.orderId;
                boolean scoped = has(text, "这家|该店|本店|那家") || has(text, "第[一二三四五六七八九十0-9]+家");
                if (scoped && s.shopId == null) return s.say("想查哪家店？请先选择门店。");
                if (has(text, "这单|这笔|这张") && target == null) return s.say("请先选择要查询的订单或券。");
                list =
                        tools.trade(
                                new TradeRequest(
                                        s.sessionId,
                                        turn,
                                        s.version,
                                        op,
                                        scoped ? s.shopId : null,
                                        has(text, "这单|这笔|这张") ? target : null,
                                        0,
                                        filter));
                if ("ORDERS".equals(op)) {
                    s.orders = list;
                    s.orderId = list.size() == 1 ? list.getFirst().id() : null;
                }
                if (list.isEmpty()) {
                    s.last = List.of();
                    return s.say(switch(filter) {
                        case "EXPIRING" -> "券包里暂时没有即将到期的券。";
                        case "YESTERDAY" -> "昨天没有符合条件的订单。";
                        case "PAID" -> "还未查到已付款的订单。";
                        case "PENDING" -> "当前没有待付款订单。";
                        default -> "ORDERS".equals(op) ? "当前没有符合条件的订单。" : "券包里暂时没有符合条件的券。";
                    });
                }
                caption = "ORDERS".equals(op) ? "这是查询到的订单。" : "这是你的券包摘要，券码请在券包中查看。";
            }
            case "BUY", "CANCEL" -> {
                if (declinesTrade(text) || has(text, "不要(?!辣)|不想|别买|别取消|不用|不需要")) return s.say("没有提交任何交易。");
                boolean buy = "BUY".equals(op);
                String target = buy ? s.productId : s.orderId;
                if (buy
                        && has(
                                text,
                                "(^|[^0-9])0[份张]|零[份张]|[0-9]{3,}[份张]|[一二两三四五六七八九十]{2,}[份张]|[百千万][份张]"))
                    return s.say("请用数字注明购买数量，如“买12份”，数量应在1到99之间。");
                if (target == null)
                    return s.say(buy ? "请先选择具体套餐，再告诉我买几份。" : "请先查询待支付订单，再选择要取消的那一单。");
                list = tools.trade(s.req(turn, op, target, Math.max(1, i.quantity()), null));
                if (!list.isEmpty()) s.pending = list.getFirst().actionId();
                return new Reply(
                        buy ? "确认卡两分钟内有效。请核对套餐、数量和金额，点击确认下单。" : "请核对订单，点击确认取消订单。",
                        list,
                        s.version,
                        s.pending);
            }
            default -> {
                return s.say("我可以找附近的店、看评价和套餐，也能查你的订单和券包。");
            }
        }
        if (!Set.of("POSTS", "REVIEWS").contains(op)) s.last = list;
        return new Reply(
                list.isEmpty() ? "本次查询没有匹配结果，可以换个条件。" : caption, list, s.version, s.pending);
    }
}
