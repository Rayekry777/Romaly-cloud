package com.roamly.content.repository;

import com.roamly.content.controller.internal.InternalProfileCountsController;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.sql.ResultSet;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.*;
import org.springframework.dao.DataAccessResourceFailureException;

class ProfileCountsRepositoryTest {
    @Test void singleQueryMapsOnlyRawFollowingFansAndNormalPostCounts() throws Exception {
        var jdbc=mock(JdbcTemplate.class);var rs=mock(ResultSet.class);
        when(rs.getLong("followee")).thenReturn(2L);when(rs.getLong("fans")).thenReturn(3L);when(rs.getLong("post_count")).thenReturn(4L);
        doAnswer(invocation->{
            String sql=invocation.getArgument(0);assertTrue(sql.contains("FROM follow WHERE user_id=?"));assertTrue(sql.contains("follow_user_id=?"));
            assertTrue(sql.contains("FROM post WHERE user_id=? AND status=0"));assertFalse(sql.toLowerCase().contains("join"));assertFalse(sql.contains("roamly_identity"));
            RowMapper<?> mapper=invocation.getArgument(1);return mapper.mapRow(rs,0);
        }).when(jdbc).queryForObject(anyString(),any(RowMapper.class),eq(9007199254740993L),eq(9007199254740993L),eq(9007199254740993L));
        var result=new ProfileCountsRepository(jdbc).read(9007199254740993L);assertEquals("9007199254740993",result.userId());assertEquals(2L,result.followee());assertEquals(3L,result.fans());assertEquals(4L,result.postCount());
    }
    @Test void databaseFailureIsNotReportedAsZeroCounts() {
        var repository=mock(ProfileCountsRepository.class);doThrow(new DataAccessResourceFailureException("offline")).when(repository).read(7L);
        var failure=assertThrows(com.roamly.content.exception.BusinessException.class,()->new InternalProfileCountsController(repository).read("7","/internal/v1/users/7/profile-counts"));
        assertEquals(503,failure.status()); assertEquals("CONTENT_PROFILE_SERVICE_UNAVAILABLE",failure.code());
        assertEquals("INVALID_ID",assertThrows(com.roamly.content.exception.BusinessException.class,()->new InternalProfileCountsController(repository).read("9223372036854775808","/internal/v1/users/9223372036854775808/profile-counts")).code());
    }
}
