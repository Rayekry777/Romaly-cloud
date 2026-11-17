package com.roamly.trade.service;

import com.roamly.trade.repository.RedemptionDetailQueryRepository;
import com.roamly.trade.repository.RedemptionListQueryRepository;
import com.roamly.trade.security.RedemptionFinancialAuthority;
import com.roamly.trade.security.TradeAdminAuthorityService;
import com.roamly.trade.security.TradeAuthorityGateway;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.vo.VoucherRedemptionVO;
import com.roamly.api.finance.RedemptionFinancialContext;
import com.roamly.api.finance.RedemptionFinancialReference;
import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.trade.repository.RedemptionDetailQueryRepository.RedemptionRow;
import com.roamly.trade.repository.RedemptionListQueryRepository.Filter;
import com.roamly.trade.repository.RedemptionListQueryRepository.Cursor;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 保留列表独立于详情的历史退款口径，并覆盖跨100候选计数分页和依赖故障。 */
class RedemptionListQueryServiceTest {
    private final TradeAuthorityGateway merchants = mock(TradeAuthorityGateway.class);
    private final TradeAdminAuthorityService admins = mock(TradeAdminAuthorityService.class);
    private final RedemptionListQueryRepository repository = mock(RedemptionListQueryRepository.class);
    private final RedemptionFinancialAuthority finance = mock(RedemptionFinancialAuthority.class);
    private final RedemptionDetailQueryService details = mock(RedemptionDetailQueryService.class);
    private final RedemptionListQueryService service = new RedemptionListQueryService(merchants, admins, repository, finance, details);

    @BeforeEach void authority() {
        when(merchants.requireMerchantRedemptionReader()).thenReturn(
                new MerchantAuthority("7", "VERIFIER", "ACTIVE", "3", List.of("merchant:redemption:manage")));
        when(details.views(anyList(), anyMap())).thenAnswer(invocation -> {
            List<RedemptionRow> rows = invocation.getArgument(0);
            return rows.stream().map(row -> {
                var view = mock(VoucherRedemptionVO.class);
                when(view.id()).thenReturn(row.id());
                return view;
            }).toList();
        });
    }

    @Test void merchantAndAdminAuthorizationPrecedeValidationAndAllReads() {
        when(merchants.requireMerchantRedemptionReader()).thenThrow(new BusinessException(403, "MERCHANT_ACCOUNT_DISABLED", "disabled"));
        when(admins.current()).thenThrow(new BusinessException(403, "ADMIN_FORBIDDEN", "forbidden"));
        assertEquals("MERCHANT_ACCOUNT_DISABLED", assertThrows(BusinessException.class,
                () -> service.merchant("bad", "x".repeat(121), null, null, 0, 0)).code());
        assertEquals("ADMIN_FORBIDDEN", assertThrows(BusinessException.class, () -> service.admin(0, 0)).code());
        verifyNoInteractions(repository, finance, details);
    }

    @Test void validatesPageThenRangeThenStatusThenTrimmedKeyword() {
        var now = LocalDateTime.of(2026, 1, 1, 12, 0);
        assertEquals("INVALID_PAGE", assertThrows(BusinessException.class,
                () -> service.merchant("bad", "x".repeat(121), now, now, 0, 101)).code());
        assertEquals("INVALID_REDEMPTION_RANGE", assertThrows(BusinessException.class,
                () -> service.merchant("bad", "x".repeat(121), now, now, 1, 20)).code());
        assertEquals("INVALID_REDEMPTION_STATUS", assertThrows(BusinessException.class,
                () -> service.merchant("bad", "x".repeat(121), null, now, 1, 20)).code());
        assertEquals("INVALID_REDEMPTION_KEYWORD", assertThrows(BusinessException.class,
                () -> service.merchant("ALL", " x" + "x".repeat(120) + " ", null, now, 1, 20)).code());
        assertEquals("INVALID_PAGE", assertThrows(BusinessException.class, () -> service.admin(1, 101)).code());
        verifyNoInteractions(repository, finance, details);
    }

    @Test void allAndReversedUseSqlCountAndOnlyCurrentPageFinancialContexts() {
        var now = LocalDateTime.of(2026, 1, 1, 12, 0);
        for (String state : List.of("ALL", "REVERSED")) {
            int id = "ALL".equals(state) ? 9 : 10;
            var filter = new Filter(3L, state, "%_中文", now, now.plusHours(1));
            var rows = List.of(row(id, "REVERSED"));
            var contexts = Map.of(String.valueOf(id), context(id, true, false, true, true));
            when(repository.count(filter)).thenReturn(3L);
            when(repository.page(filter, 1L, 1)).thenReturn(rows);
            when(finance.read(List.of(reference(id)))).thenReturn(contexts);
            var result = service.merchant(" " + state.toLowerCase(java.util.Locale.ROOT) + " ", " %_中文 ",
                    now, now.plusHours(1), 2, 1);
            assertEquals(3L, result.total());
            assertEquals(String.valueOf(id), result.items().getFirst().id());
            verify(details).views(rows, contexts);
            verify(repository).page(filter, 1L, 1);
        }
        verify(merchants, never()).requireMerchantOrderReader();
        verifyNoInteractions(admins);
    }

    @Test void blankFiltersAndExtremePageKeepLongOffsetAndSkipFinanceWhenOutOfRange() {
        var filter = new Filter(3L, "ALL", null, null, null);
        when(repository.count(filter)).thenReturn(1L);
        var result = service.merchant(" \t", "  ", null, null, Integer.MAX_VALUE, 100);
        assertEquals(1L, result.total()); assertTrue(result.items().isEmpty());
        verify(repository, never()).page(any(), anyLong(), anyInt());
        verifyNoInteractions(finance, details);
        when(repository.count(filter)).thenReturn(300_000_000_000L);
        when(repository.page(filter, 214_748_364_600L, 100)).thenReturn(List.of());
        assertTrue(service.merchant(null, null, null, null, Integer.MAX_VALUE, 100).items().isEmpty());
        verify(repository).page(filter, 214_748_364_600L, 100);
        verifyNoInteractions(finance, details);
    }

    @Test void reversibleFiltersAllBatchesBeforeCountingAndPagingWithoutUsingLatestActive() {
        var filter = new Filter(3L, "REVERSIBLE", null, null, null);
        batches(filter);
        var result = service.merchant("reversible", null, null, null, 2, 1);
        assertEquals(2L, result.total());
        assertEquals(List.of("102"), result.items().stream().map(VoucherRedemptionVO::id).toList());
        verify(repository, never()).count(any());
        verify(finance).read(IntStream.rangeClosed(1, 100).mapToObj(this::reference).toList());
        verify(finance).read(List.of(reference(101), reference(102)));
        verify(details).views(List.of(row(102, "SUCCEEDED")), Map.of("102", context(102, false, false, false, false)));
    }

    @Test void redeemedIgnoresSettlementAndLatestOnlyStatusWhenFilteringHistory() {
        var filter = new Filter(3L, "REDEEMED", null, null, null);
        batches(filter);
        var result = service.merchant("REDEEMED", null, null, null, 1, 20);
        assertEquals(3L, result.total());
        assertEquals(List.of("100", "101", "102"), result.items().stream().map(VoucherRedemptionVO::id).toList());
        verify(finance, times(2)).read(anyList());
        verify(repository, never()).count(any());
    }

    @Test void refundedUsesAnyHistoricalSuccessEvenWhenLatestRejectedAndRawRecordReversed() {
        var filter = new Filter(3L, "REFUNDED", null, null, null);
        var rows = List.of(row(9, "REVERSED"), row(10, "SUCCEEDED"));
        var contexts = Map.of("9", context(9, false, false, true, false), "10", context(10, true, false, true, false));
        when(repository.candidates(filter, null)).thenReturn(rows);
        when(finance.read(List.of(reference(9), reference(10)))).thenReturn(contexts);
        var result = service.merchant("REFUNDED", null, null, null, 1, 20);
        assertEquals(2L, result.total());
        assertEquals(List.of("9", "10"), result.items().stream().map(VoucherRedemptionVO::id).toList());
        verify(details).views(rows, contexts);
    }

    @Test void lateBatchFailureDoesNotReturnPartialSuccessOrAnIncompleteCount() {
        var filter = new Filter(3L, "REVERSIBLE", null, null, null);
        batches(filter);
        when(finance.read(List.of(reference(101), reference(102)))).thenThrow(
                new BusinessException(503, "FINANCE_AUTHORITY_UNAVAILABLE", "unavailable"));
        assertEquals("FINANCE_AUTHORITY_UNAVAILABLE", assertThrows(BusinessException.class,
                () -> service.merchant("REVERSIBLE", null, null, null, 1, 1)).code());
        verifyNoInteractions(details);
    }

    @Test void financialEmptyCandidatesAndOutOfRangePageDoNotAssembleViews() {
        var filter = new Filter(3L, "REFUNDED", null, null, null);
        when(repository.candidates(filter, null)).thenReturn(List.of());
        assertEquals(0L, service.merchant("REFUNDED", null, null, null, 1, 20).total());
        verifyNoInteractions(finance, details);
        when(repository.candidates(filter, null)).thenReturn(List.of(row(9, "SUCCEEDED")));
        when(finance.read(List.of(reference(9)))).thenReturn(Map.of("9", context(9, true, false, true, false)));
        var result = service.merchant("REFUNDED", null, null, null, Integer.MAX_VALUE, 100);
        assertEquals(1L, result.total()); assertTrue(result.items().isEmpty());
        verifyNoInteractions(details);
    }

    @Test void adminReadsAllStoresWithSameDetailAssemblerAndOnlyTradePermission() {
        var filter = new Filter(null, null, null, null, null);
        var rows = List.of(row(9, "SUCCEEDED"));
        var contexts = Map.of("9", context(9, false, false, false, false));
        when(repository.count(filter)).thenReturn(1L);
        when(repository.page(filter, 0L, 20)).thenReturn(rows);
        when(finance.read(List.of(reference(9)))).thenReturn(contexts);
        var result = service.admin(1, 20);
        assertEquals(1L, result.total()); assertEquals("9", result.items().getFirst().id());
        verify(admins).current(); verifyNoInteractions(merchants);
        verify(details).views(rows, contexts);
    }

    @Test void keysetDoesNotRepeatThePreviousBatchWhenANewTiedTimeRecordIsInsertedAtTheTop() {
        var filter = new Filter(3L, "REDEEMED", null, null, null);
        var time = LocalDateTime.of(2026, 1, 1, 12, 0);
        var source = new ArrayList<>(IntStream.rangeClosed(1, 102)
                .mapToObj(id -> rowAt(id, "SUCCEEDED", time)).toList());
        when(repository.candidates(eq(filter), nullable(Cursor.class))).thenAnswer(invocation -> {
            Cursor after = invocation.getArgument(1);
            return source.stream().filter(row -> after == null || row.redeemedTime().isBefore(after.redeemedTime())
                            || row.redeemedTime().equals(after.redeemedTime()) && Long.parseLong(row.id()) < after.id())
                    .sorted(Comparator.comparing(RedemptionRow::redeemedTime)
                            .thenComparing(row -> Long.valueOf(row.id())).reversed())
                    .limit(100).toList();
        });
        when(finance.read(anyList())).thenAnswer(invocation -> {
            List<RedemptionFinancialReference> refs = invocation.getArgument(0);
            if (refs.size() == 100) source.add(rowAt(103, "SUCCEEDED", time));
            var result = new LinkedHashMap<String, RedemptionFinancialContext>();
            for (var ref : refs) {
                int id = Integer.parseInt(ref.redemptionId());
                result.put(ref.redemptionId(), context(id, false, false, false, false));
            }
            return result;
        });
        var result = service.merchant("REDEEMED", null, null, null, 2, 100);
        assertEquals(102L, result.total());
        assertEquals(List.of("2", "1"), result.items().stream().map(VoucherRedemptionVO::id).toList());
        verify(repository).candidates(filter, new Cursor(time, 3L));
        verify(repository, never()).page(any(), anyLong(), anyInt());
        verify(finance).read(List.of(reference(2), reference(1)));
    }

    @Test void aFullyExcludedBatchStillAdvancesUsingItsLastOriginalCandidate() {
        var filter = new Filter(3L, "REDEEMED", null, null, null);
        var first = IntStream.rangeClosed(1, 100).mapToObj(id -> row(id, "SUCCEEDED")).toList();
        when(repository.candidates(filter, null)).thenReturn(first);
        when(repository.candidates(filter, cursor(100))).thenReturn(List.of(row(101, "SUCCEEDED")));
        var rejected = new LinkedHashMap<String, RedemptionFinancialContext>();
        for (int id = 1; id <= 100; id++) rejected.put(String.valueOf(id), context(id, false, false, true, false));
        when(finance.read(first.stream().map(row -> reference(Integer.parseInt(row.id()))).toList())).thenReturn(rejected);
        when(finance.read(List.of(reference(101)))).thenReturn(Map.of("101", context(101, false, false, false, false)));
        var result = service.merchant("REDEEMED", null, null, null, 1, 20);
        assertEquals(1L, result.total());
        assertEquals(List.of("101"), result.items().stream().map(VoucherRedemptionVO::id).toList());
        verify(repository).candidates(filter, cursor(100));
        verify(details).views(List.of(row(101, "SUCCEEDED")), Map.of("101", context(101, false, false, false, false)));
    }

    private void batches(Filter filter) {
        when(repository.candidates(filter, null)).thenReturn(IntStream.rangeClosed(1, 100).mapToObj(id -> row(id, "SUCCEEDED")).toList());
        when(repository.candidates(filter, cursor(100))).thenReturn(List.of(row(101, "SUCCEEDED"), row(102, "SUCCEEDED")));
        when(finance.read(anyList())).thenAnswer(invocation -> {
            List<RedemptionFinancialReference> refs = invocation.getArgument(0);
            var result = new LinkedHashMap<String, RedemptionFinancialContext>();
            for (var ref : refs) {
                int id = Integer.parseInt(ref.redemptionId());
                result.put(ref.redemptionId(), context(id, false, id == 100, id < 100, id == 101));
            }
            return result;
        });
    }

    private Cursor cursor(int id) { return new Cursor(LocalDateTime.of(2026, 1, 1, 12, 0).minusSeconds(id), (long) id); }
    private RedemptionFinancialReference reference(int id) { return new RedemptionFinancialReference(String.valueOf(id), "8"); }
    private RedemptionFinancialContext context(int id, boolean latest, boolean active, boolean any, boolean settled) {
        return new RedemptionFinancialContext(String.valueOf(id), "8", null, latest, active, any, settled);
    }
    private RedemptionRow row(int id, String status) {
        return rowAt(id, status, LocalDateTime.of(2026, 1, 1, 12, 0).minusSeconds(id));
    }
    private RedemptionRow rowAt(int id, String status, LocalDateTime time) {
        return new RedemptionRow(String.valueOf(id), "8", "11", "2", "3", "7", status, 3,
                "历史标题", "/cover", "历史门店", "历史核销员", "QR_CODE", "原备注", null,
                time, null, null);
    }
}
