package com.roamly.voice.service.dialogue;

import static org.junit.jupiter.api.Assertions.*;
import com.roamly.voice.service.dialogue.Dialogue.*;
import com.roamly.voice.service.agent.Constraints;
import java.util.*;
import org.junit.jupiter.api.Test;

class TradeTurnTest implements Tools {
    private final State state = new State();
    private final List<Card> choices = List.of(product("72"),product("51"));
    private static Card product(String id) {
        return new Card("PRODUCT",id,"7","套餐","",4500L,null,null).dining(1,2,"NONE",null);
    }

    TradeTurnTest() {
        state.assistantV2=true;
        state.last=state.products=choices;
    }
    @Override public List<Card> shops(Query query) { throw new AssertionError(); }
    @Override public List<Card> content(String type,String shop) { throw new AssertionError(); }
    @Override public List<Card> products(String shop,String id) { return id==null ? choices : List.of(product(id)); }
    @Override public List<Card> trade(TradeRequest request) { throw new AssertionError("unexpected trade"); }

    @Test void separateOrderRequestsFromHistoryAndInstructions() {
        for (String text:List.of("帮我下个订单","给我下个单","下一个订单","来两件","帮我下一笔订单","下订单","改为两份"))
            assertEquals("BUY",Dialogue.fallback(text).name(),text);
        for (String text:List.of("我的订单","查一下我的订单","我想查订单","买过什么","查订单","已下单的订单"))
            assertEquals("ORDERS",Dialogue.fallback(text).name(),text);
        for (String text:List.of("别买了","别下订单","不要帮我下个单","怎么买","能买吗","我没说要买","如何取消订单","如果我要买","假设我下单","他让我下个单","取消订单流程","要不要买"))
            assertFalse(TradeTurn.eligible(text),text);
        assertEquals("CANCEL",Dialogue.fallback("取消第二笔订单").name());
        assertEquals(0,Dialogue.fallback("两个人，不是两份").quantity());
    }
    private Reply resolve(String text) {
        return TradeTurn.resolve(state,text,TradeTurn.interpret(state,text),this,"turn");
    }
    @Test void instructionsAndQuotedRequestsCannotReadOrdersOrProposeActions() {
        for (String text:List.of("怎么买","可以取消订单吗","订单怎么取消","如果我要下单呢","他说帮我下个单","好的","买刚才的")) {
            assertEquals("HELP",TradeTurn.interpret(state,text).name(),text);
            assertNotNull(TradeTurn.guidance(state,text));
        }
        assertEquals("ORDERS",TradeTurn.interpret(state,"查一下我的订单").name());
        assertEquals("CANCEL",TradeTurn.interpret(state,"帮我取消当前这笔待支付订单").name());
        assertEquals("BUY",TradeTurn.interpret(state,"帮我下个订单").name());
    }

    @Test void digitsAreScopedToPendingQuestion() {
        assertEquals(choices,resolve("帮我下个订单").cards());
        assertEquals("OBJECT",state.question.slot());
        assertNotNull(resolve("2"));
        assertEquals("QUANTITY",state.question.slot());
        assertEquals("51",state.productId);
        assertEquals(1,TradeTurn.interpret(state,"1").quantity());
        assertNull(resolve("1"));
        assertEquals("51",state.productId);
        assertNull(state.question);
        assertEquals("HELP",TradeTurn.interpret(state,"1").name());
    }
    @Test void preservingQuantityAndRejectingStaleAnswers() {
        resolve("买两份");
        assertEquals(2,TradeTurn.interpret(state,"第1款").quantity());
        assertNull(resolve("第1款"));
        assertEquals("72",state.productId);
        assertNotNull(resolve("买第三款"));
        assertNotNull(resolve("买0份"));
        assertNotNull(resolve("买100份"));
        assertNotNull(resolve("给我下个单"));
        state.version++;
        assertEquals("HELP",TradeTurn.interpret(state,"1").name());
        state.clearPageSelection();
        assertNull(state.question);
    }
    @Test void ordinalWithVerbDoesNotBecomeQuantityOrUseTheCurrentPage() {
        state.productId="51";
        assertNotNull(resolve("1下个订单"));
        assertEquals("72",state.productId);
        assertEquals("QUANTITY",state.question.slot());
        assertNull(resolve("1份"));
        assertNotNull(resolve("买第二款，预算20元，来两份"));
        assertNull(state.pending);
    }

    @Test void correctionAndDietaryConstraints() {
        Constraints.update(state,"预算不是100元，是150元");
        assertEquals(150,state.budget);
        Constraints.update(state,"不能吃辣");
        assertTrue(state.mildOnly);
        state.productId="51";
        assertNull(resolve("买一份，不要辣"));
        Constraints.update(state,"现在可以吃辣");
        assertFalse(state.mildOnly);
    }
}
