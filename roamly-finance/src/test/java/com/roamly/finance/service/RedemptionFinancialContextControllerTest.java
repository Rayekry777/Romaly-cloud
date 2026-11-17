package com.roamly.finance.service;

import com.roamly.finance.controller.internal.InternalRedemptionFinancialContextController;
import com.roamly.finance.exception.FinanceExceptionHandler;
import com.roamly.finance.security.InternalRedemptionReadFilter;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class RedemptionFinancialContextControllerTest {
    @Test void validatesBatchAndReferencesBeforeService() throws Exception {
        var service = mock(RedemptionFinancialContextService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new InternalRedemptionFinancialContextController(service))
                .setControllerAdvice(new FinanceExceptionHandler()).build();
        for (String body : new String[]{"{}","{\"items\":[]}","{\"items\":[{\"redemptionId\":\"0\",\"voucherId\":\"2\"}]}","{\"items\":[null]}"})
            mvc.perform(post(InternalRedemptionReadFilter.PATH).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }
}
