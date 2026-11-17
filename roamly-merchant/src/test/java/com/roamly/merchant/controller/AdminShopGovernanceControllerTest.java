package com.roamly.merchant.controller;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.mockito.Mockito.*;

import com.roamly.merchant.service.AdminShopGovernanceService;
import com.roamly.api.identity.AdminAuthority;
import com.roamly.merchant.security.AdminAuthorityService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.junit.jupiter.api.*;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

class AdminShopGovernanceControllerTest {
    private MockMvc mvc;
    @BeforeEach void setUp() {
        AdminShopGovernanceService service=mock(AdminShopGovernanceService.class);
        HttpServletRequest request=mock(HttpServletRequest.class);
        when(request.getAttribute(AdminAuthorityService.ATTRIBUTE))
            .thenReturn(new AdminAuthority("7","SUPER_ADMIN",List.of("SHOP_GOVERN")));
        LocalValidatorFactoryBean validator=new LocalValidatorFactoryBean();validator.afterPropertiesSet();
        mvc=MockMvcBuilders.standaloneSetup(new AdminShopGovernanceController(service,request))
            .setControllerAdvice(new com.roamly.merchant.exception.GlobalExceptionHandler()).setValidator(validator).build();
    }

    @Test void rejectsMalformedShopTypeId() throws Exception {
        mvc.perform(get("/v1/admin/shops").param("shopTypeId","invalid"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_ID"));
    }

    @Test void rejectsBlankReason() throws Exception {
        mvc.perform(post("/v1/admin/shops/30/activation").header("Idempotency-Key","govern-key")
                .contentType(MediaType.APPLICATION_JSON).content("{\"version\":1,\"reason\":\" \"}"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }
}
