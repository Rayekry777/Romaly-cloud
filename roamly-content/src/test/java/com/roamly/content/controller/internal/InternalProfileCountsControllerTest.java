package com.roamly.content.controller.internal;

import com.roamly.content.repository.ProfileCountsNonceRepository;
import com.roamly.content.repository.ProfileCountsRepository;
import com.roamly.content.security.InternalProfileCountsFilter;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 真实Controller路由不能用非规范Long别名绕过精确签名Filter。 */
class InternalProfileCountsControllerTest {
    @Test void unsignedCanonicalRouteIsUnauthorizedAndAliasesNeverReachRepository() throws Exception {
        var repository=mock(ProfileCountsRepository.class);
        var nonces=mock(ProfileCountsNonceRepository.class);
        var mvc=MockMvcBuilders.standaloneSetup(new InternalProfileCountsController(repository))
                .addFilters(new InternalProfileCountsFilter("{}",nonces))
                .setControllerAdvice(new com.roamly.content.exception.GlobalExceptionHandler()).build();
        mvc.perform(get("/internal/v1/users/1/profile-counts")).andExpect(status().isUnauthorized());
        for (String id:java.util.List.of("01","+1","0","-1","abc","1;alias=x"))
            mvc.perform(get("/internal/v1/users/{id}/profile-counts",id)).andExpect(status().isUnauthorized());
        mvc.perform(get(java.net.URI.create("/internal/v1/users/%31/profile-counts"))).andExpect(status().isUnauthorized());
        verifyNoInteractions(repository,nonces);
    }
    @Test void controllerRequiresVerifiedOriginalPathForCurrentTargetEvenWhenFilterIsSkipped() throws Exception {
        var repository=mock(ProfileCountsRepository.class);
        var mvc=MockMvcBuilders.standaloneSetup(new InternalProfileCountsController(repository))
                .setControllerAdvice(new com.roamly.content.exception.GlobalExceptionHandler()).build();
        mvc.perform(get("/internal/v1/users/1/profile-counts")).andExpect(status().isUnauthorized());
        mvc.perform(get("/internal/v1/users/2/profile-counts")
                .requestAttr(InternalProfileCountsFilter.VERIFIED_PATH,"/internal/v1/users/1/profile-counts"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(repository);
    }
}
