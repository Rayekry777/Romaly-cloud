package com.roamly.identity.service;

import com.roamly.identity.exception.BusinessException;
import cn.dev33.satoken.stp.StpUtil;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mockStatic;

class WechatSessionsTest {
    private final WechatSessions sessions = new WechatSessions(null, null, null, null, null);

    @Test
    void rejectMalformedOrUnconfiguredLoginBeforeIssuingToken() {
        ReflectionTestUtils.setField(sessions, "appId", "");
        ReflectionTestUtils.setField(sessions, "secret", "");
        try (var auth = mockStatic(StpUtil.class)) {
            assertThrows(BusinessException.class, () -> sessions.login(null));
            assertThrows(BusinessException.class, () -> sessions.login("bad"));
            assertThrows(BusinessException.class, () -> sessions.login("validCode123"));
            auth.verifyNoInteractions();
        }
    }

    @Test
    void onlyLogoutCurrentConsumerSession() {
        try (var auth = mockStatic(StpUtil.class)) {
            sessions.logout();
            auth.verify(() -> StpUtil.logout());
            auth.verifyNoMoreInteractions();
        }
    }
}
