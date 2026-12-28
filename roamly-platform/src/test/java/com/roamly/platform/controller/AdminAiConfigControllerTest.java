package com.roamly.platform.controller;

import com.roamly.platform.exception.BusinessException;
import com.roamly.platform.service.AiReleaseService;
import com.roamly.api.identity.AdminAuthority;
import com.roamly.platform.security.AdminAuthorityService;
import org.springframework.mock.web.MockHttpServletRequest;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 只有平台角色和权限同时匹配才可以访问控制面。 */
class AdminAiConfigControllerTest {
    @Test
    void requiresCurrentPlatformRoleAndDedicatedScope() {
        var service = mock(AiReleaseService.class);
        var request = new MockHttpServletRequest();
        var controller = new AdminAiConfigController(service, request);
        request.setAttribute(AdminAuthorityService.ATTRIBUTE, new AdminAuthority("1", "FINANCE", List.of("AI_READ")));
        assertThrows(BusinessException.class, controller::getAdminAiConfig);
        request.setAttribute(AdminAuthorityService.ATTRIBUTE, new AdminAuthority("1", "PLATFORM_ADMIN", List.of("AI_READ")));
        assertThrows(BusinessException.class, () -> controller.postAdminAiProbes("probe-test", new AiReleaseService.Probe("LIVE")));
        assertThrows(BusinessException.class, () -> controller.putAdminAiDraft("save-test", null));
        assertThrows(BusinessException.class, () -> controller.postAdminAiReleases("publish-test", null));
        assertThrows(BusinessException.class, () -> controller.postAdminAiRollbacks("rollback-test", null));
        var live = new com.roamly.platform.service.AiEvaluationService.Input(
                "610100","BOTH","LIVE","1","2",2L,List.of("找美食"));
        assertThrows(BusinessException.class, () -> controller.previewAiEvaluation(live));
        assertThrows(BusinessException.class, () -> controller.startAiEvaluation("eval-001",
                new com.roamly.platform.service.AiEvaluationService.Start("trial","digest",true)));
        verifyNoInteractions(service);
        when(service.current()).thenReturn(Map.of());
        assertNotNull(controller.getAdminAiConfig());
        verify(service).current();
    }
}
