package com.roamly.merchant.controller;

import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.roamly.merchant.exception.GlobalExceptionHandler;
import com.roamly.merchant.service.MerchantStaffService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class MerchantStaffControllerTest {
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new MerchantStaffController(mock(MerchantStaffService.class)))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void rejectsMissingInvitationIdempotencyKey() throws Exception {
        mvc.perform(post("/v1/merchant/staff-invitations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"13900000034\",\"role\":\"MANAGER\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
    }

    @Test
    void rejectsInvalidStaffRole() throws Exception {
        mvc.perform(post("/v1/merchant/staff-invitations")
                        .header("Idempotency-Key", "invite-key-10001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"13900000034\",\"role\":\"TENANT\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void rejectsAcceptanceCodeThatIsNotSixDigits() throws Exception {
        mvc.perform(post("/v1/merchant/staff-invitations/acceptance")
                        .header("Idempotency-Key", "accept-key-10001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"credentialCode\":\"12\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void rejectsNonNumericStaffId() throws Exception {
        mvc.perform(post("/v1/merchant/staff/not-a-number/disablement")
                        .header("Idempotency-Key", "disable-key-10001"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ID"));
    }
}
