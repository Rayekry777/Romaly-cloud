package com.roamly.voice.service.agent;

import static org.junit.jupiter.api.Assertions.*;
import com.roamly.voice.service.dialogue.Dialogue;
import org.junit.jupiter.api.Test;

class AgentPolicyTest {
    @Test
    void templatesUseConfirmedConditionsAndNeverGrantPrivileges() {
        var json = PolicyFixture.snapshot(1).configJson()
                .replace("按预算", "{{city}}，{{people}}人，{{budget}}，{{taste}}")
                .replace("\"learningEnabled\":true", "\"learningEnabled\":false")
                .replace("\"actionsEnabled\":true", "\"actionsEnabled\":false");
        var policy = AgentPolicy.decode(PolicyFixture.snapshot(2, json));
        var state = new Dialogue.State();
        state.cityCode = "610100";
        state.people = 2;
        state.budget = 100;
        state.mildOnly = true;
        assertTrue(policy.guidance(state).contains("西安，2人，合计100元，不辣"));
        assertTrue(policy.permits("readPreferences"));
        assertFalse(policy.config().memory().learningEnabled());
        assertFalse(policy.permits("previewPurchase"));
        assertFalse(policy.permits("previewCancel"));
        assertFalse(policy.permits("submitOrder"));
    }

    @Test
    void dailyLimitHasAnExplicitUnlimitedSentinelAndZeroStaysDisabled() {
        String original = PolicyFixture.snapshot(1).configJson();
        for (int limit : new int[]{-1,0,1,100000}) {
            String json = original.replace("\"dailyLimit\":20","\"dailyLimit\":"+limit);
            var quota = AgentPolicy.decode(PolicyFixture.snapshot(2,json)).config().quota();
            assertEquals(limit,quota.dailyLimit());
            assertEquals(limit!=0,quota.textEnabled());
        }
        for (int limit : new int[]{-2,100001}) {
            String json = original.replace("\"dailyLimit\":20","\"dailyLimit\":"+limit);
            assertThrows(IllegalArgumentException.class,() -> AgentPolicy.decode(PolicyFixture.snapshot(2,json)));
        }
    }

    @Test
    void rejectsUnexpectedToolsAndUnsupportedReasoningMode() {
        var json = PolicyFixture.snapshot(1).configJson();
        for (String invalid : new String[] {json.replace("readReviews", "submitOrder"),
                json.replace("\"maxCalls\":8", "\"maxCalls\":9"),
                json.replace("\"enableThinking\":false", "\"enableThinking\":true")})
            assertThrows(IllegalArgumentException.class, () -> AgentPolicy.decode(PolicyFixture.snapshot(2, invalid)));
    }
}
