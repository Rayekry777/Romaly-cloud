package com.roamly.identity.service;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.roamly.identity.controller.UserController;
import com.roamly.identity.dto.AvatarUpdateDTO;
import com.roamly.identity.enums.UserGender;
import com.roamly.identity.exception.GlobalExceptionHandler;
import com.roamly.identity.vo.CurrentUserProfileVO;
import java.time.*;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class IdentityAvatarControllerTest {
    @Test void dtoPreservesOriginalPositiveStringIdAndEightPrivateResponseFields() throws Exception {
        var avatars=mock(IdentityAvatarService.class);
        var controller=new UserController(mock(UserAccountSecurityService.class),mock(UserService.class),mock(UserProfileService.class),
                mock(IdentityPublicProfileQueryService.class),mock(IdentityCityPreferenceService.class),avatars);
        var mvc=MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new GlobalExceptionHandler()).build();
        for(String body:java.util.List.of("{}","{\"mediaId\":\"\"}","{\"mediaId\":\"01\"}","{\"mediaId\":\"0\"}","{\"mediaId\":\"-1\"}"))
            mvc.perform(put("/v1/users/me/avatar").contentType("application/json").content(body)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        verifyNoInteractions(avatars);
        when(avatars.update(new AvatarUpdateDTO("9007199254740993"))).thenReturn(new CurrentUserProfileVO("7","名字","/media/user/avatar/7/a.png","13500000000",UserGender.FEMALE,LocalDate.of(1990,1,1),false,LocalDateTime.of(2026,11,6,0,0)));
        var result=mvc.perform(put("/v1/users/me/avatar").contentType("application/json").content("{\"mediaId\":\"9007199254740993\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.icon").value("/media/user/avatar/7/a.png"))
            .andExpect(jsonPath("$.data.nicknameEditable").value(false)).andExpect(jsonPath("$.data.phone").value("13500000000")).andReturn();
        org.junit.jupiter.api.Assertions.assertEquals(8,tools.jackson.databind.json.JsonMapper.builder().build().readTree(result.getResponse().getContentAsString()).path("data").size());
    }
}
