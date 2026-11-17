package com.roamly.identity.service;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.roamly.identity.controller.UserController;
import com.roamly.identity.enums.UserGender;
import com.roamly.identity.exception.GlobalExceptionHandler;
import com.roamly.identity.vo.PublicUserProfileVO;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class IdentityProfileControllerTest {
    final IdentityPublicProfileQueryService profiles=mock(IdentityPublicProfileQueryService.class);
    final IdentityCityPreferenceService cities=mock(IdentityCityPreferenceService.class);
    UserController controller() { return new UserController(mock(UserAccountSecurityService.class),mock(UserService.class),mock(UserProfileService.class),profiles,cities,mock(IdentityAvatarService.class)); }
    @Test void publicProfileParsesLongAndExposesExactlySevenFieldsWithInvalidBearer() throws Exception {
        when(profiles.read(9007199254740993L)).thenReturn(new PublicUserProfileVO("9007199254740993","名字","/media/a",UserGender.UNDISCLOSED,1,2,3));
        var mvc=MockMvcBuilders.standaloneSetup(controller()).setControllerAdvice(new GlobalExceptionHandler()).build();
        var response=mvc.perform(get("/v1/users/9007199254740993/profile").header("Authorization","Bearer invalid")).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.id").value("9007199254740993")).andExpect(jsonPath("$.data.followee").value(1))
            .andExpect(jsonPath("$.data.phone").doesNotExist()).andExpect(jsonPath("$.data.birthday").doesNotExist()).andReturn();
        org.junit.jupiter.api.Assertions.assertEquals(7,tools.jackson.databind.json.JsonMapper.builder().build().readTree(response.getResponse().getContentAsString()).path("data").size());
        for(String id:java.util.List.of("abc","0","-1","9223372036854775808")) mvc.perform(get("/v1/users/"+id+"/profile")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_ID"));
        verify(profiles).read(9007199254740993L); verifyNoMoreInteractions(profiles);
    }
    @Test void cityBodyValidatesOriginalSixteenCharacterPatternAndReturns204WithoutBody() throws Exception {
        var mvc=MockMvcBuilders.standaloneSetup(controller()).setControllerAdvice(new GlobalExceptionHandler()).build();
        for(String body:java.util.List.of("{}","{\"cityCode\":\" \"}","{\"cityCode\":\"abc.1\"}","{\"cityCode\":\"12345678901234567\"}"))
            mvc.perform(put("/v1/users/me/city-preference").contentType("application/json").content(body)).andExpect(status().isBadRequest());
        verifyNoInteractions(cities);
        mvc.perform(put("/v1/users/me/city-preference").contentType("application/json").content("{\"cityCode\":\"Ab_9-x\"}"))
            .andExpect(status().isNoContent()).andExpect(content().string("")); verify(cities).update(new com.roamly.identity.dto.CityPreferenceUpdateDTO("Ab_9-x"));
    }
}
