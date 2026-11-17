package com.roamly.finance.repository;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class MerchantRefundQueryRepositoryTest {
    @SuppressWarnings({"unchecked", "rawtypes"})
    @Test
    void latestPaymentUsesCreatedTimeThenIdInsteadOfMaximumIdAlone() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of());
        MerchantRefundQueryRepository repository = new MerchantRefundQueryRepository(jdbc);

        repository.findLatestPaymentProviders(List.of(71L, 72L));

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sql.capture(), any(RowMapper.class), any(Object[].class));
        String normalized = sql.getValue().replaceAll("\\s+", " ");
        assertTrue(normalized.contains("newer.created_time>p.created_time"));
        assertTrue(normalized.contains("newer.created_time=p.created_time AND newer.id>p.id"));
    }
}
