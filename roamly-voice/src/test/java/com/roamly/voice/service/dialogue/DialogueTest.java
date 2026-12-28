package com.roamly.voice.service.dialogue;

import static org.junit.jupiter.api.Assertions.*;

import com.roamly.voice.service.dialogue.Dialogue.*;

import org.junit.jupiter.api.Test;

import java.util.*;

/** 两个仓库独立执行同一套对话样例。 */
class DialogueTest implements Tools {
    final State state = new State();
    final List<TradeRequest> calls = new ArrayList<>();

    @Test void negatedTransactionNeverCreatesAnActionOrSwallowsAQuery() {
        String ask="西安两个人吃饭，总共100元，不吃辣，按在售套餐推荐，别下单";
        assertEquals("SHOPS",Dialogue.fallback(ask).name());
        assertFalse(Dialogue.onlyWithdraw(ask));
        for(String msg:List.of("别下单","别帮我取消订单","不要确认下单","不用买第一张","先不购买")) {
            assertTrue(Dialogue.onlyWithdraw(msg));
            assertFalse(Set.of("BUY","CANCEL").contains(Dialogue.fallback(msg).name()));
        }
        assertEquals("BUY",Dialogue.fallback("买第一份不辣的套餐").name());
    }

    DialogueTest() {
        state.cityCode = "330100";
        state.sessionId = "session";
    }

    public List<Card> shops(Query q) {
        return List.of(
                Card.item("SHOP", "1", "1", "第一家", "", 8000L),
                Card.item("SHOP", "2", "2", "第二家", "", 12000L));
    }

    public List<Card> products(String shop, String id) {
        return List.of(
                Card.item("PRODUCT", "11", shop, "双人套餐", "", 12800L).dining(2,2,"NONE","HOT"),
                Card.item("PRODUCT", "12", shop, "周末双人券", "", 11000L).dining(2,2,"NONE","HOT"));
    }

    public List<Card> content(String op, String shop) {
        return List.of(Card.item("POST", "3", shop, "点评", "", null));
    }

    public List<Card> trade(TradeRequest q) {
        calls.add(q);
        if ("DISMISS".equals(q.op())) return List.of();
        return List.of(
                new Card("ORDER_PREVIEW", q.targetId(), "2", "双人券", "", 11000L, "card", null));
    }

    Reply say(String text) {
        return Dialogue.respond(state, "t" + state.version, text, Dialogue.fallback(text), this);
    }

    @Test
    void referencesFollowRenderedOrderAndComparison() {
        say("附近火锅店");
        assertEquals("2", say("第二家评价怎么样").cards().getFirst().shopId());
        assertEquals(2, say("看看双人套餐").cards().size());
        assertEquals("12", say("对比套餐").cards().getFirst().id());
        say("买第二个");
        assertEquals("11", calls.getFirst().targetId());
        say("改成两份");
        assertEquals("DISMISS", calls.get(1).op());
        assertEquals(2, calls.getLast().quantity());
        assertEquals(2, calls.stream().filter(q -> "BUY".equals(q.op())).count());
    }

    @Test
    void noSpokenConfirmation() {
        state.productId = "23";
        say("买一份");
        assertEquals("card", say("确认下单").activeActionId());
        assertEquals(1, calls.size());
        say("不要确认");
        assertEquals(List.of("BUY", "DISMISS"), calls.stream().map(TradeRequest::op).toList());
        assertNull(state.pending);
    }

    @Test
    void neverUseShopOrdinalAsProduct() {
        say("找火锅店");
        say("买第二个");
        say("取消第三单");
        assertTrue(calls.isEmpty());
    }

    @Test
    void unitsAndBudget() {
        assertEquals("128.00元", Dialogue.money(12800));
        assertTrue(say("两个人预算200元吃火锅").caption().contains("合计"));
        assertEquals("1", say("合计").cards().getFirst().id());
        // 第二家人均虽高，实付双人套餐也在总预算内。
        assertEquals(2, state.shops.size());
        assertTrue(state.shops.stream().allMatch(shop -> shop.detail().contains("110.00")));
    }

    @Test
    void walletAndHistoryHaveSeparateScopes() {
        state.shopId = "2";
        say("我有这家的券吗");
        say("我买过这家店吗");
        assertEquals("WALLET", calls.getFirst().op());
        assertEquals("2", calls.getFirst().shopId());
        assertEquals("PAID", calls.getLast().filter());
    }

    @Test
    void ambiguousReferenceAndMissingShopMustClarify() {
        say("我有这家店的券吗");
        assertTrue(calls.isEmpty());
        say("找火锅店");
        say("第二家有哪些套餐");
        assertTrue(say("第二个").caption().contains("第几款"));
        assertNull(state.productId);
        say("买第二款");
        assertEquals("12", calls.getFirst().targetId());
        say("改成0份");
        assertEquals("DISMISS", calls.getLast().op());
        assertNull(state.pending);
    }

    @Test
    void modelCannotInventTheTransactionTargetOrQuantity() {
        say("找火锅店");
        say("第二家有哪些套餐");
        var invented = new Intent("BUY", null, 2, 90, 1, 0, 0, null);
        Dialogue.respond(state, "model", "看看情况", invented, this);
        assertTrue(calls.isEmpty());
        Dialogue.respond(state, "buy", "买第一款", invented, this);
        assertEquals(1, calls.getFirst().quantity());
        assertEquals("11", calls.getFirst().targetId());
    }
}
