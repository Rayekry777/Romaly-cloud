package com.roamly.merchant.controller.internal;

import com.roamly.merchant.repository.ProfileCityNonceRepository;
import com.roamly.merchant.security.InternalProfileCityFilter;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.roamly.merchant.mapper.CityMapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.dao.DataAccessResourceFailureException;

class InternalProfileCityControllerTest {
    @Test void enabledQueryPreservesFullCityCodeAndOnlyEnabledRows() {
        var mapper=mock(CityMapper.class);when(mapper.selectCount(any())).thenAnswer(invocation->{
            Wrapper<?> query=invocation.getArgument(0);assertTrue(query.getSqlSegment().contains("code"));assertTrue(query.getSqlSegment().contains("status"));return 1L;
        });
        assertEquals("Ab_9-x",new InternalProfileCityController(mapper).read("Ab_9-x","/internal/v1/cities/Ab_9-x/profile-availability").code());
        doReturn(0L).when(mapper).selectCount(any());var failure=assertThrows(com.roamly.merchant.exception.BusinessException.class,()->new InternalProfileCityController(mapper).read("Ab_9-x","/internal/v1/cities/Ab_9-x/profile-availability"));
        assertEquals(404,failure.status());assertEquals("CITY_NOT_FOUND",failure.code());
        doThrow(new DataAccessResourceFailureException("offline")).when(mapper).selectCount(any());assertEquals(503,assertThrows(com.roamly.merchant.exception.BusinessException.class,()->new InternalProfileCityController(mapper).read("Ab_9-x","/internal/v1/cities/Ab_9-x/profile-availability")).status());
    }
    @Test void mvcAcceptsSixteenCharacterCityAndRejectsInvalidPattern() throws Exception {
        var mapper=mock(CityMapper.class);when(mapper.selectCount(any())).thenReturn(1L);
        var mvc=MockMvcBuilders.standaloneSetup(new InternalProfileCityController(mapper)).setControllerAdvice(new com.roamly.merchant.exception.GlobalExceptionHandler()).build();
        mvc.perform(get("/internal/v1/cities/Ab_9-x/profile-availability")
                .requestAttr(InternalProfileCityFilter.VERIFIED_PATH,"/internal/v1/cities/Ab_9-x/profile-availability"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value("Ab_9-x"));
        mvc.perform(get("/internal/v1/cities/12345678901234567/profile-availability")).andExpect(status().isBadRequest());
        mvc.perform(get("/internal/v1/cities/abc.1/profile-availability")).andExpect(status().isBadRequest());
        verify(mapper).selectCount(any());
    }
    @Test void unsignedCanonicalAndEncodedOrMatrixCityRoutesNeverReadDatabase() throws Exception {
        var mapper=mock(CityMapper.class);var nonces=mock(ProfileCityNonceRepository.class);
        var mvc=MockMvcBuilders.standaloneSetup(new InternalProfileCityController(mapper))
                .addFilters(new InternalProfileCityFilter("{}",nonces))
                .setControllerAdvice(new com.roamly.merchant.exception.GlobalExceptionHandler()).build();
        for(String code:java.util.List.of("310100","abc.1","310100;alias=x"))
            mvc.perform(get("/internal/v1/cities/{code}/profile-availability",code)).andExpect(status().isUnauthorized());
        mvc.perform(get(java.net.URI.create("/internal/v1/cities/%33%31%30%31%30%30/profile-availability")))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(mapper,nonces);
    }
    @Test void controllerRequiresVerifiedPathBoundToTheRequestedCity() throws Exception {
        var mapper=mock(CityMapper.class);
        var mvc=MockMvcBuilders.standaloneSetup(new InternalProfileCityController(mapper))
                .setControllerAdvice(new com.roamly.merchant.exception.GlobalExceptionHandler()).build();
        mvc.perform(get("/internal/v1/cities/310100/profile-availability")).andExpect(status().isUnauthorized());
        mvc.perform(get("/internal/v1/cities/310100/profile-availability")
                .requestAttr(InternalProfileCityFilter.VERIFIED_PATH,"/internal/v1/cities/330100/profile-availability"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(mapper);
    }
}
