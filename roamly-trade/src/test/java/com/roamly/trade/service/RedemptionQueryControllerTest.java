package com.roamly.trade.service;

import com.roamly.trade.controller.AdminRedemptionQueryController;
import com.roamly.trade.controller.MerchantRedemptionQueryController;
import com.roamly.trade.security.MerchantRedemptionAccessInterceptor;
import com.roamly.trade.security.TradeAuthorityGateway;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.exception.GlobalExceptionHandler;
import com.roamly.trade.result.PageResult;
import com.roamly.trade.vo.VoucherRedemptionVO;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 四个公开查询保留ID、分页、关键词及时间绑定契约，经营门禁优先于非法输入。 */
class RedemptionQueryControllerTest {
    private final RedemptionDetailQueryService details = mock(RedemptionDetailQueryService.class);
    private final RedemptionListQueryService lists = mock(RedemptionListQueryService.class);
    private MockMvc mvc() {
        return MockMvcBuilders.standaloneSetup(new MerchantRedemptionQueryController(details,lists),
                new AdminRedemptionQueryController(details,lists)).setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @Test void detailIdsAndHidden404KeepOriginalErrorCodes() throws Exception {
        var mvc = mvc();
        for (String prefix : List.of("/v1/merchant/redemptions/","/v1/admin/redemptions/"))
            for (String id : List.of("abc","0","-1","9223372036854775808"))
                mvc.perform(get(prefix+id)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_ID"));
        verifyNoInteractions(details,lists);
        doThrow(BusinessException.notFound("REDEMPTION_NOT_FOUND","核销记录不存在")).when(details).merchant(9L);
        doThrow(BusinessException.notFound("REDEMPTION_NOT_FOUND","核销记录不存在")).when(details).admin(9L);
        mvc.perform(get("/v1/merchant/redemptions/9")).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("REDEMPTION_NOT_FOUND"));
        mvc.perform(get("/v1/admin/redemptions/9")).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("REDEMPTION_NOT_FOUND"));
        verify(details).merchant(9L); verify(details).admin(9L);
    }

    @Test void jakartaPageKeywordAndIsoDateValidationPrecedeListService() throws Exception {
        var mvc = mvc();
        for (String path : List.of("/v1/merchant/redemptions","/v1/admin/redemptions"))
            for (String query : List.of("page=0","size=0","size=101","page=abc"))
                mvc.perform(get(path+"?"+query)).andExpect(status().isBadRequest());
        mvc.perform(get("/v1/merchant/redemptions").param("keyword","x".repeat(121))).andExpect(status().isBadRequest());
        mvc.perform(get("/v1/merchant/redemptions").param("from","not-a-date")).andExpect(status().isBadRequest());
        mvc.perform(get("/v1/merchant/redemptions").param("to","2026-99-99T00:00:00")).andExpect(status().isBadRequest());
        verifyNoInteractions(details,lists);
    }

    @Test void defaultTwentyAndExplicitListParametersMapWithoutControllerNormalization() throws Exception {
        var mvc = mvc();
        var empty = new PageResult<VoucherRedemptionVO>(List.of(),1,20,0);
        when(lists.merchant(null,null,null,null,1,20)).thenReturn(empty);
        when(lists.admin(1,20)).thenReturn(empty);
        mvc.perform(get("/v1/merchant/redemptions")).andExpect(status().isOk()).andExpect(jsonPath("$.data.size").value(20));
        mvc.perform(get("/v1/admin/redemptions")).andExpect(status().isOk()).andExpect(jsonPath("$.data.size").value(20));
        var from = LocalDateTime.of(2026,1,1,10,0); var to = from.plusDays(1);
        mvc.perform(get("/v1/merchant/redemptions").param("status"," redeemed ").param("keyword"," 原始关键词 ")
                .param("from",from.toString()).param("to",to.toString()).param("page","2").param("size","7"))
                .andExpect(status().isOk());
        mvc.perform(get("/v1/admin/redemptions").param("page","3").param("size","5")).andExpect(status().isOk());
        verify(lists).merchant(null,null,null,null,1,20); verify(lists).admin(1,20);
        verify(lists).merchant(" redeemed "," 原始关键词 ",from,to,2,7); verify(lists).admin(3,5);
        verifyNoInteractions(details);
    }

    @Test void merchantOperatingGuardRejectsBeforeInvalidIdAndPageOrKeyword() throws Exception {
        var merchant = mock(TradeAuthorityGateway.class);
        doThrow(new BusinessException(403,"MERCHANT_ACCOUNT_DISABLED","商户账号已停用")).when(merchant).requireMerchantRedemptionReader();
        var mvc = MockMvcBuilders.standaloneSetup(new MerchantRedemptionQueryController(details,lists))
                .addInterceptors(new MerchantRedemptionAccessInterceptor(merchant))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        mvc.perform(get("/v1/merchant/redemptions/abc")).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MERCHANT_ACCOUNT_DISABLED"));
        mvc.perform(get("/v1/merchant/redemptions").param("page","0").param("keyword","x".repeat(121)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MERCHANT_ACCOUNT_DISABLED"));
        verifyNoInteractions(details,lists); verify(merchant,times(2)).requireMerchantRedemptionReader();
        verify(merchant,never()).requireMerchantOrderReader();
    }
}
