package com.roamly.identity.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.roamly.identity.entity.User;
import com.roamly.identity.entity.UserProfile;
import com.roamly.identity.mapper.UserMapper;
import com.roamly.identity.mapper.UserProfileMapper;
import org.junit.jupiter.api.Test;

class InternalConsumerServiceImplTest {
    private final UserMapper users = mock(UserMapper.class);
    private final UserProfileMapper profiles = mock(UserProfileMapper.class);
    private final InternalConsumerServiceImpl service = new InternalConsumerServiceImpl(users, profiles);

    @Test
    void contentProfileReturnsPreferenceAndFallsBackToExistingDefault() {
        when(users.selectById(7L)).thenReturn(new User().setId(7L));
        when(profiles.selectById(7L)).thenReturn(new UserProfile().setUserId(7L).setCurrentCityCode("330100"));
        assertEquals("330100", service.contentProfile(7L).currentCityCode());

        when(profiles.selectById(7L)).thenReturn(null);
        assertEquals("310100", service.contentProfile(7L).currentCityCode());
    }
}
