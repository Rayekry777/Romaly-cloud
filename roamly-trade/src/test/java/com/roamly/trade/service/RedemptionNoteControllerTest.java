package com.roamly.trade.service;

import com.roamly.trade.controller.MerchantRedemptionNoteController;
import com.roamly.trade.security.RedemptionNoteAccessInterceptor;
import com.roamly.trade.security.TradeAuthorityGateway;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.roamly.trade.dto.RedemptionNoteUpdateDTO;
import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.exception.GlobalExceptionHandler;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PutMapping;

/** 请求校验和经营门禁使用真实MVC绑定，不在日志中暴露备注正文。 */
class RedemptionNoteControllerTest {
    private final RedemptionNoteService notes = mock(RedemptionNoteService.class);
    private MockMvc mvc() {
        return MockMvcBuilders.standaloneSetup(new MerchantRedemptionNoteController(notes))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @Test void validBodyAndFiveHundredCharactersReachServiceWithoutTrimming() throws Exception {
        var mvc = mvc();
        for (String note : new String[]{" 备注 ", "x".repeat(500)}) {
            mvc.perform(put("/v1/merchant/redemptions/9/note").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"note\":\"" + note + "\"}")) .andExpect(status().isOk());
            verify(notes).update(9L, new RedemptionNoteUpdateDTO(note));
        }
        mvc.perform(put("/v1/merchant/redemptions/9/note").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk());
        verify(notes).update(9L, new RedemptionNoteUpdateDTO(null));
    }

    @Test void invalidIdsOversizedRawBodyAndMalformedJsonAreRejectedBeforeWrites() throws Exception {
        var mvc = mvc();
        for (String id : new String[]{"abc", "0", "-1", "9223372036854775808"}) {
            mvc.perform(put("/v1/merchant/redemptions/" + id + "/note").contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_ID"));
        }
        for (String body : new String[]{"{\"note\":\"" + " ".repeat(501) + "\"}", "{", "null", ""}) {
            mvc.perform(put("/v1/merchant/redemptions/9/note").contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest());
        }
        verifyNoInteractions(notes);
    }

    @Test void operatingDenialWinsOverBadIdJsonAndOversizedBody() throws Exception {
        var authorities = mock(TradeAuthorityGateway.class);
        doThrow(new BusinessException(403, "MERCHANT_ACTIVATION_REQUIRED", "inactive"))
                .when(authorities).requireMerchantRedemptionReader();
        var mvc = MockMvcBuilders.standaloneSetup(new MerchantRedemptionNoteController(notes))
                .addInterceptors(new RedemptionNoteAccessInterceptor(authorities))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        mvc.perform(put("/v1/merchant/redemptions/abc/note").contentType(MediaType.APPLICATION_JSON).content("{"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MERCHANT_ACTIVATION_REQUIRED"));
        verifyNoInteractions(notes);
    }

    @Test void hiddenResourceAndFinanceErrorsPreservePublicCodes() throws Exception {
        for (var error : new BusinessException[]{BusinessException.notFound("REDEMPTION_NOT_FOUND", "missing"),
                new BusinessException(503, "FINANCE_AUTHORITY_UNAVAILABLE", "unavailable")}) {
            doThrow(error).when(notes).update(9L, new RedemptionNoteUpdateDTO(null));
            mvc().perform(put("/v1/merchant/redemptions/9/note").contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().is(error.status())).andExpect(jsonPath("$.code").value(error.code()));
        }
    }

    @Test void stableOpenApiOperationSecurityResponsesAndDtoLengthAreDeclared() throws Exception {
        var type = MerchantRedemptionNoteController.class;
        var method = type.getMethod("update", String.class, RedemptionNoteUpdateDTO.class);
        assertArrayEquals(new String[]{"/v1/merchant/redemptions/{id}/note"}, method.getAnnotation(PutMapping.class).value());
        assertEquals("updateMerchantRedemptionNote", method.getAnnotation(Operation.class).operationId());
        assertEquals("BearerAuth", type.getAnnotation(SecurityRequirement.class).name());
        assertTrue(Arrays.stream(method.getAnnotation(ApiResponses.class).value()).map(value -> value.responseCode())
                .toList().containsAll(java.util.List.of("200", "400", "401", "403", "404", "409", "503")));
        assertNotNull(method.getParameters()[1].getAnnotation(Valid.class));
        assertEquals(500, RedemptionNoteUpdateDTO.class.getDeclaredField("note").getAnnotation(Size.class).max());
    }
}
