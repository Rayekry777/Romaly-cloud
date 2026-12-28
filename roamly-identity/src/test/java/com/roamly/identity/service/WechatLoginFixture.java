package com.roamly.identity.service;

import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/** 只替代微信的外部凭证交换。绑定、用户、事件和会话仍使用原服务。 */
@TestPropertySource(properties = {
        "WECHAT_MINIAPP_APP_ID=wx0000000000000000",
        "WECHAT_MINIAPP_APP_SECRET=fixtureOnlyNoExternalProvider123"
})
abstract class WechatLoginFixture {
    @MockitoSpyBean WechatSessions sessions;
    final String openid = "it_" + UUID.randomUUID().toString().replace("-", "");

    @BeforeEach
    void bindTestIdentity() {
        org.mockito.Mockito.doReturn(openid).when(sessions).exchange(org.mockito.ArgumentMatchers.anyString());
    }
}
