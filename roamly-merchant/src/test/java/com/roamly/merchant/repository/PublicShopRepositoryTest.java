package com.roamly.merchant.repository;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.roamly.merchant.vo.ShopVO;
import java.sql.ResultSet;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class PublicShopRepositoryTest {
    @Test void usesOwnTablePredicatesAndStableDistanceSortWithLongOffset() {
        var jdbc = mock(JdbcTemplate.class); var repository = new PublicShopRepository(jdbc);
        var filter = new PublicShopRepository.Filter("330100", 7L, "%_", 9L);
        repository.page(filter, "DISTANCE", 120D, 30D, 214748364600L, 100);
        var sql = ArgumentCaptor.forClass(String.class); var args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).query(sql.capture(), any(RowMapper.class), args.capture());
        assertTrue(sql.getValue().contains("ST_Distance_Sphere(POINT(s.x,s.y),POINT(?,?))"));
        assertTrue(sql.getValue().contains("s.type_id=? AND s.name LIKE CONCAT('%',?,'%') AND s.id=?"));
        assertTrue(sql.getValue().endsWith("ORDER BY distance ASC,s.id ASC LIMIT ? OFFSET ?"));
        assertFalse(sql.getValue().contains("voucher_product"));
        assertArrayEquals(new Object[] {120D, 30D, "330100", 7L, "%_", 9L, 100, 214748364600L}, args.getValue());
    }

    @Test void usesScoreAndPopularTieBreakersAndSameCountFilter() {
        var jdbc = mock(JdbcTemplate.class); var repository = new PublicShopRepository(jdbc);
        var filter = new PublicShopRepository.Filter("330100", null, null, null);
        repository.page(filter, "SCORE", null, null, 0L, 10);
        repository.page(filter, "POPULAR", null, null, 0L, 10);
        var sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, times(2)).query(sql.capture(), any(RowMapper.class), any(Object[].class));
        assertTrue(sql.getAllValues().get(0).contains("NULL AS distance"));
        assertTrue(sql.getAllValues().get(0).contains("s.score DESC,s.id ASC"));
        assertTrue(sql.getAllValues().get(1).contains("s.sold DESC,s.comments DESC,s.id ASC"));
        repository.count(new PublicShopRepository.Filter("330100", 7L, "%_", 9L));
        verify(jdbc).queryForObject("SELECT COUNT(*) FROM shop s WHERE s.status='ACTIVE' AND s.city_code=? AND s.type_id=? AND s.name LIKE CONCAT('%',?,'%') AND s.id=?",
                Long.class, "330100", 7L, "%_", 9L);
        repository.findActive(9L);
        verify(jdbc).query(contains("WHERE s.id=? AND s.status='ACTIVE'"), any(RowMapper.class), eq(9L));
    }

    @Test void preservesNullableColumnsAndStringIds() throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getString("id")).thenReturn("9007199254740993");
        when(rs.getString("type_id")).thenReturn("2");
        when(rs.getString("images")).thenReturn(" a ,b ");
        ShopVO row = PublicShopRepository.snapshot(rs);
        assertEquals("9007199254740993", row.id()); assertEquals("2", row.typeId());
        assertEquals(" a ,b ", row.images()); assertNull(row.score()); assertNull(row.distance());
        assertNull(row.longitude()); assertNull(row.avgPrice()); assertNull(row.sold());
    }
}
