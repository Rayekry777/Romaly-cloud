package com.roamly.voice.service.dialogue;

import com.roamly.voice.service.agent.Constraints;
import com.roamly.voice.service.dialogue.Dialogue.*;
import java.util.*;
import static com.roamly.voice.service.agent.Constraints.has;

/** 交易提议的引用解析器。模型只可请求预览，序号、数量与身份始终从本轮或服务端快照取得。 */
public final class TradeTurn {
    private TradeTurn() {}

    public record Question(String operation, String slot, int quantity, List<Card> choices, long version) {
        public Question { choices = List.copyOf(choices); }
    }

    /** 操作说明无需订单权限。只有用户明确查询本人订单时才进入私有工具。 */
    public static String guidance(State state, String text) {
        String t = text.trim().replaceAll("[？?。！! ]+$","");
        if (t.matches("(?:步行|走路)[一二三四五六七八九十两0-9]+分钟(?:能到吗|能到么|可以到吗)") && state.longitude==null)
            return "还没有路线起点。请选择起点和要去的门店，我才能核实步行时间。也可以手动选点。";
        if (t.matches("(?:我)?(?:不授权|不提供|不想授权)(?:定位|位置)"))
            return "可以不授权位置。我会按当前城市查询，不会估算你到店的距离。";
        if (t.matches("(?:好|好的|可以|行|嗯|是的|没问题)"))
            return "你想继续了解哪一项？如果要提交交易，请点击有效的确认卡。";
        if (t.matches("(?:想问一下|请问|我)?(?:可以|怎么|如何|能不能|能否|可不可以|能)(?:直接)?(?:取消|退订)(?:这笔|这个|我的|待付款|待支付)?(?:订单|单)?(?:吗|么|呢)?")
                || t.matches("(?:订单|待付款订单|待支付订单)(?:怎么取消|可以取消吗|取消规则|取消流程)"))
            return "待付款订单可以取消。打开订单详情，选择取消订单并确认。也可以说“查待付款订单”，选择具体订单后由我生成取消确认卡。已付款订单请在详情页查看退款选项。";
        if (t.matches("(?:请问|我)?(?:应该|该)?(?:怎么|如何|能不能|可以|能否)(?:在这里|直接)?(?:买|购买|下单|下订单|订购)(?:这款|这个|套餐|这款套餐|这个套餐)?(?:吗|呢|么)?"))
            return "打开想买的套餐，告诉我“买这个，1份”。我会核对可购数量和价格。你点击确认卡才会下单，付款在订单页完成。";
        if (has(t,"假如|如果|假设|没说要|没有说要|他说|她说|朋友说|他让我|她让我") && has(t,"下(?:一?个|一笔)?(?:订)?单|帮我买|要买|取消订单"))
            return "我不会根据假设或转述提交交易。如需购买，请选好套餐并告诉我份数，我会先核价。";
        if (t.matches("第[一二三四五六七八九十0-9]+[款单个笔家]?") && state.last.isEmpty() && state.question==null)
            return "当前没有可对应的列表。请先打开门店或套餐，或告诉我想找什么。";
        if (t.matches(".*(?:买刚才的|刚才第.+|上一批第.+|两种规格|这家还是那家).*"))
            return "为避免选错，请打开目标详情页，或告诉我当前列表里的套餐名称和序号。";
        return null;
    }

    public static boolean inquiry(String text) {
        return has(text, "怎么|如何|流程|教程|能否|可不可以|可以吗|能不能|为什么|如果|假如|假设|说过|转述|模拟|测试|举例|什么意思|是否|会不会|[吗么？?]|付款成功|买过|已下单|下单记录|下单时间|下单失败|取消失败|取消原因|取消规则|查询|查看|查一下|查查|多少钱|要不要|能买|值得买");
    }

    public static boolean eligible(String text) {
        return !has(text,"不想|别给|没有要|没有让|没让|暂时不|不知道|没打算|后悔|错了|没说|没有说|别人|他让|她让|他说|她说|朋友说|举个例子|[“”「」]|给我讲") && !inquiry(text) && !Dialogue.declinesTrade(text)
                && !has(text, "帮我支付|直接支付|扣款|确认|同意提交|推荐|比较|对比|评价|换一批|换一家|[不别]要?这|先不|只看|订单状态|查订单|不要.*(?:买|下单|取消)|不要(?!辣|香菜|葱|蒜)|不想|不要了|(?:^|，)别|不下|不订|别订");
    }

    /** 仅紧跟上轮澄清的短回答可补足缺项。无关联数字和肯定词不会触发购买。 */
    public static Intent interpret(State s, String text) {
        if (s.assistantV2 && guidance(s,text)!=null) return new Intent("HELP",null,0,0,1,0,0,null);
        if (s.assistantV2 && s.productId!=null && text.matches("(?:我就要|我要|就要|来)(?:这个|这款|这份)(?:套餐)?[。！! ]*"))
            return new Intent("BUY",null,0,0,1,0,0,null);
        Intent raw = Dialogue.fallback(text);
        Question q = s.question;
        if (s.assistantV2 && "BUY".equals(raw.name()) && raw.index()==0
                && text.matches("[0-9]{1,2}[、，, ]*(?:帮我|给我)?下(?:个|一个)?(?:订)?单[。！! ]*"))
            return new Intent("BUY",null,Dialogue.number(text,"^([0-9]{1,2})"),0,1,0,0,null);
        if (!s.assistantV2 || q == null || q.version() != s.version || !eligible(text)) return raw;
        String value = text.trim().replaceAll("[。！! ]+$", "");
        boolean quantity = "QUANTITY".equals(q.slot());
        if (!value.matches("(?:选|就要|我要|第)?[一二两三四五六七八九十0-9]{1,3}(?:个|款|单|笔|份|件|张)?")) return raw;
        int n = Dialogue.number(value, "([一二两三四五六七八九十]|[0-9]{1,3})");
        if (value.matches(".*[一二两三四五六七八九十]{2,}.*")) n = 0;
        if (quantity && value.matches("第.*|.*[款笔单]")) return raw;
        if (!quantity && value.matches(".*[份件张]") && !value.startsWith("第")) return raw;
        return new Intent(q.operation(), null, quantity ? 0 : n, quantity ? n : q.quantity(), 1,0,0,null);
    }

    public static boolean continuation(State s, String text, Intent intent) {
        return s.question != null && s.question.version() == s.version
                && s.question.operation().equals(intent.name())
                && !intent.name().equals(Dialogue.fallback(text).name()) && interpret(s,text).equals(intent);
    }

    /** 从页面或已呈现的同类列表中绑定对象。返回空表示已可向交易域请求只读报价。 */
    public static Reply resolve(State s, String text, Intent i, Tools tools, String turn) {
        boolean buy = "BUY".equals(i.name());
        if (!buy && !"CANCEL".equals(i.name()) || !eligible(text))
            return stop(s,"没有执行交易，请明确需要购买还是查询。");
        String kind = buy ? "PRODUCT" : "ORDER";
        var q = s.question;
        boolean answered = continuation(s,text,i);
        s.question = null;
        int count = i.quantity(), index = i.index();
        if (buy && (count > 99 || count < 0 || has(text,"(?:^|[^0-9])(?:0|零|[0-9]{3,}|[一二两三四五六七八九十]{2,}|[百千万])[份张件]|不是.*[份张件]|[份张件].*[份张件]")))
            return stop(s,"请明确要买几份，数量需在 1 到 99 之间。");
        if (has(text,"上一批|之前的|刚才那|换一家|另外一个|那个店|那一家|其他款|换个店|这个还是|或者|还是第|两种规格"))
            return stop(s,"请打开你想选的详情页，或按当前卡片的顺序告诉我序号。");
        var choices = answered ? q.choices() : s.last;
        String target = buy ? s.productId : s.orderId;
        if (has(text,"^0[、，, ]*(?:帮我|给我)?下")) return stop(s,"请使用从 1 开始的套餐序号。");
        if (index > 0 || answered && "OBJECT".equals(q.slot()) || has(text,"第[零0-9一二两三四五六七八九十]")) {
            if (index <= 0 || index > choices.size() || choices.get(index-1).actionId()!=null || has(text,"第.+第|第[一二两三四五六七八九十]{2,}|第[0-9]{4,}|第.+家")
                    || !kind.equals(choices.get(index-1).kind()))
                return stop(s,"这个序号没有对应的" + (buy ? "套餐" : "订单") + "，请从刚才展示的卡片中重新选择。");
            target = choices.get(index-1).id();
        } else if (target == null && choices.size() == 1 && choices.getFirst().actionId()==null && kind.equals(choices.getFirst().kind())) {
            target = choices.getFirst().id();
        }
        if (buy && has(text,"不能吃辣|不吃辣|不要辣|不辣|免辣")) s.mildOnly=true;
        if (buy && has(text,"可以吃辣|辣度不限|辣也行")) s.mildOnly=false;
        if (target == null) {
            var options = choices.stream().filter(x -> kind.equals(x.kind()) && x.actionId()==null).limit(6).toList();
            if (options.isEmpty() && buy && s.shopId != null)
                options = tools.products(s.shopId,null).stream().filter(x -> kind.equals(x.kind()) && Constraints.accepts(s,x)).limit(6).toList();
            if (options.isEmpty() && !buy)
                options = tools.trade(new TradeRequest(s.sessionId,turn,s.version+1,"ORDERS",null,null,0,"PENDING"))
                        .stream().filter(x -> kind.equals(x.kind()) && x.actionId()==null).limit(6).toList();
            if (options.isEmpty()) return stop(s,buy ? "想买哪款套餐？打开套餐详情后告诉我份数，我会先核对价格。" : "未找到可选订单，请先打开待付款订单。");
            s.last = options;
            if (buy) s.products = options; else s.orders = options;
            List<String> labels = new ArrayList<>();
            for (int j=1;j<=Math.min(3,options.size());j++) labels.add("第"+j+(buy?"款":"单"));
            return ask(s,i,"OBJECT",options,buy ? "想下单哪款套餐？回复序号就可以。" : "要取消哪笔订单？请先选择序号。",labels);
        }
        if (!buy) { s.orderId=target; return null; }
        if (has(text,"预算|人均|总价|[0-9]+元|[0-9]+块|一共") || i.people()>0) {
            State limits=new State();
            limits.people=s.people;
            limits.budget=s.budget;
            limits.perHead=s.perHead;
            Constraints.update(limits,text);
            s.budget=limits.budget;
            s.people=limits.people;
            s.perHead=limits.perHead;
            s.clarifyBudget=limits.clarifyBudget;
            if (s.clarifyBudget) return stop(s,"这个预算是人均还是合计？先明确预算再核价。");
        }
        s.productId=target;
        if (count == 0) return ask(s,i,"QUANTITY",List.of(),"这款套餐要几份？确认前不会下单。",List.of("1份","2份","3份"));
        if (Constraints.needsProducts(s) || s.budget > 0) {
            final String id=target;
            var facts = tools.products(null,id).stream().filter(x -> "PRODUCT".equals(x.kind()) && id.equals(x.id())).toList();
            if (facts.size()!=1 || !Constraints.accepts(s,facts.getFirst())
                    || s.budget>0 && (!s.perHead || s.people>0) && (facts.getFirst().payAmount()==null
                        || facts.getFirst().payAmount()>s.totalBudgetCents()/count))
                return stop(s,"这款套餐暂时无法核实符合人数、口味或预算，尚未下单。请换一款或调整条件。");
        }
        return null;
    }

    private static Reply ask(State s, Intent i, String slot, List<Card> cards, String message, List<String> labels) {
        s.question = new Question(i.name(),slot,i.quantity(),cards,++s.version);
        return new Reply(message,cards,s.version,null,null,"COMPLETED","AI",null,null,List.of(),labels,List.of(),false);
    }

    private static Reply stop(State s,String message) {
        s.question=null;
        return new Reply(message,List.of(),++s.version,null);
    }
}
