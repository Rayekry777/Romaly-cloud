package com.roamly.voice.service.agent;

import com.roamly.voice.service.dialogue.Dialogue.State;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ConstraintsTest {
    @Test void thisNeedsSelectedProduct() {
        var s=new State();
        s.assistantV2=true;
        assertNotEquals("BUY",com.roamly.voice.service.dialogue.TradeTurn.interpret(s,"我要这个").name());
        s.productId="42";
        var choice=com.roamly.voice.service.dialogue.TradeTurn.interpret(s,"我要这个");
        assertEquals("BUY",choice.name());
        assertEquals(0,choice.quantity());
        assertNotEquals("BUY",com.roamly.voice.service.dialogue.TradeTurn.interpret(s,"我没说我要这个").name());
    }

    @Test void spokenAmountsAndCorrections() {
        var state=new State();
        Constraints.update(state,"四个人一共两百元");
        assertEquals(4,state.people);
        assertEquals(200,state.budget);
        assertFalse(state.perHead || state.clarifyBudget);
        assertEquals(105,Constraints.spokenBudget("一百零五块"));
        assertEquals(28,Constraints.spokenBudget("二十八元"));
        assertEquals(0,Constraints.spokenBudget("一百二元"));
        assertEquals(0,Constraints.spokenBudget("两个人两份"));
        Constraints.update(state,"预算不是100元，是150元");
        assertEquals(150,state.budget);
    }

    @Test void cilantroAndSpiceHaveIndependentMeaning() {
        var state=new State();
        Constraints.update(state,"不要香菜，不能吃辣");
        assertTrue(state.mildOnly && state.noCilantro);
        Constraints.update(state,"这次可以辣");
        assertTrue(state.noCilantro);
        assertFalse(state.mildOnly);
        Constraints.update(state,"可以加香菜，不可以吃辣");
        assertFalse(state.noCilantro);
        assertTrue(state.mildOnly);
    }
}
