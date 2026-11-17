package com.roamly.platform.repository;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class UserAvatarMediaRepositoryTest {
    @Test void bindUsesDedicatedTypeThreeAndRestoreKeepsExactExpiry() {
        var jdbc=mock(JdbcTemplate.class);when(jdbc.update(anyString(),any(Object[].class))).thenReturn(1);
        var repository=new UserAvatarMediaRepository(jdbc);var now=LocalDateTime.of(2026,11,5,10,0);
        var expiry=now.minusMinutes(1);
        repository.bind(7L,11L,now);
        verify(jdbc).update(contains("status=1,bound_type=3,bound_id=?"),eq(7L),eq(11L),eq(7L),eq(Timestamp.valueOf(now)));
        var state=new UserAvatarMediaRepository.State("op",7L,11L,10L,"/media/user/avatar/7/a.png",expiry,"PREPARED");
        repository.restore(state);
        verify(jdbc).update(contains("status=0,bound_type=NULL,bound_id=NULL,expire_time=?"),eq(Timestamp.valueOf(expiry)),eq(11L),eq(7L),eq(7L));
    }
    @Test void oldDeleteMatchesMonolithBindingScopeAndSkipsSelfReference() {
        var jdbc=mock(JdbcTemplate.class);when(jdbc.update(anyString(),any(Object[].class))).thenReturn(1);
        var repository=new UserAvatarMediaRepository(jdbc);var now=LocalDateTime.of(2026,11,5,10,0);
        repository.deletePrevious(new UserAvatarMediaRepository.State("op",7L,11L,11L,"path",now,"PREPARED"),now);
        verifyNoInteractions(jdbc);
        repository.deletePrevious(new UserAvatarMediaRepository.State("op",7L,11L,10L,"path",now,"PREPARED"),now);
        verify(jdbc).update(argThat(sql->sql.contains("status=2")&&sql.contains("bound_type=3 AND bound_id=?")&&!sql.contains("owner_user_id")),
                eq(Timestamp.valueOf(now)),eq(10L),eq(7L));
    }
}
