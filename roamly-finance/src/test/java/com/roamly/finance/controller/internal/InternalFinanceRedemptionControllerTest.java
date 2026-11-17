package com.roamly.finance.controller.internal;

import com.roamly.finance.service.FinanceRedemptionCommandService;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.roamly.api.finance.RedemptionRecognitionCommand;
import com.roamly.api.finance.RedemptionRecognitionReceipt;
import com.roamly.api.finance.RedemptionReversalCommand;
import com.roamly.api.finance.RedemptionReversalReceipt;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

/** 固定finance核销内部命令的校验和字符串ID契约。 */
class InternalFinanceRedemptionControllerTest {
    @Test
    void acceptsValidatedRecognitionCommand() throws Exception {
        var service = mock(FinanceRedemptionCommandService.class);
        LocalDateTime time = LocalDateTime.of(2026, 10, 25, 10, 30, 15);
        var command = new RedemptionRecognitionCommand("91", "71", "81", "10",
                3, 1, 1001L, 101L, 61L, 839L, time);
        when(service.recognize(eq("roamly-trade"), eq("redemption-91"), eq(command)))
                .thenReturn(new RedemptionRecognitionReceipt("91", 333L, 33L, 20L,
                        279L, 300L, 500, 15L, 284L, time));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(
                new InternalFinanceRedemptionController(service)).build();

        mvc.perform(post("/internal/v1/redemptions/recognitions")
                .requestAttr("roamly.service.caller", "roamly-trade")
                .header("Idempotency-Key", "redemption-91")
                .contentType(MediaType.APPLICATION_JSON)
                .content(JsonMapper.builder().build().writeValueAsBytes(command)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.redemptionId").value("91"))
                .andExpect(jsonPath("$.estimatedIncomeAmount").value(284));
    }

    @Test
    void acceptsValidatedReversalCommand() throws Exception {
        var service = mock(FinanceRedemptionCommandService.class);
        LocalDateTime time = LocalDateTime.of(2026, 10, 25, 11, 30, 15);
        var command = new RedemptionReversalCommand("91", "71", "81", "10", time);
        when(service.reverse(eq("roamly-trade"), eq("reversal:91"), eq(command)))
                .thenReturn(new RedemptionReversalReceipt("91", -299L, 15L, time));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(
                new InternalFinanceRedemptionController(service)).build();

        mvc.perform(post("/internal/v1/redemptions/reversals")
                .requestAttr("roamly.service.caller", "roamly-trade")
                .header("Idempotency-Key", "reversal:91")
                .contentType(MediaType.APPLICATION_JSON)
                .content(JsonMapper.builder().build().writeValueAsBytes(command)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.redemptionId").value("91"))
                .andExpect(jsonPath("$.reversedIncomeAmount").value(-299))
                .andExpect(jsonPath("$.returnedServiceFeeAmount").value(15));
    }
}
