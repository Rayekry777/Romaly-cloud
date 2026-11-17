package com.roamly.finance.service;

import com.roamly.finance.event.FinanceRefundEventStore;
import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.repository.FinanceRefundRepository;
import com.roamly.finance.security.FinanceAdminAuthorityService;
import com.roamly.finance.security.FinanceAuthorityGateway;
import com.roamly.finance.transaction.AdminRefundDecisionTransaction;
import com.roamly.finance.transaction.FinanceRefundTransaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.finance.dto.ConsumerRefundDTO;
import com.roamly.finance.dto.VoucherRefundDTO;
import com.roamly.api.identity.AdminAuthority;
import com.roamly.api.identity.ConsumerSummary;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** 固定公开请求的身份校验时机、字符串ID和单体退款响应字段。 */
class FinanceRefundServiceTest {
    @Test
    void completedSingleReplayDoesNotDependOnTradeReadAvailability() {
        var authorities = mock(FinanceAuthorityGateway.class);
        var transaction = mock(FinanceRefundTransaction.class);
        var repository = mock(FinanceRefundRepository.class);
        when(authorities.requireConsumer()).thenReturn(new ConsumerSummary("7", "用户", null));
        when(transaction.completedReplay(eq("refund-key-001"), anyString())).thenReturn(
                Optional.of(new FinanceRefundTransaction.Outcome(91L, "xid-601")));
        when(repository.findRefund(91L)).thenReturn(refund(7L,
                LocalDateTime.of(2026, 10, 25, 12, 0)));
        when(repository.findItems(91L)).thenReturn(List.of(item()));
        var service = new FinanceRefundService(authorities,
                mock(FinanceAdminAuthorityService.class), transaction,
                mock(AdminRefundDecisionTransaction.class), repository,
                mock(FinanceRefundEventStore.class));

        var result = service.requestSingle(81L,
                new VoucherRefundDTO("PLAN_CHANGED", "行程变化", 1), "refund-key-001");

        assertEquals("91", result.id());
        verify(authorities, never()).resolveConsumerOrder(7L, 81L);
        verify(transaction, never()).create(eq(7L), eq(71L), eq(List.of(81L)),
                eq("PLAN_CHANGED"), eq("行程变化"), eq("refund-key-001"),
                anyString(), anyString());
    }

    @Test
    void resolvesSingleVoucherOrderBeforeStartingWriteTransaction() {
        var authorities = mock(FinanceAuthorityGateway.class);
        var transaction = mock(FinanceRefundTransaction.class);
        var repository = mock(FinanceRefundRepository.class);
        var events = mock(FinanceRefundEventStore.class);
        when(authorities.requireConsumer()).thenReturn(new ConsumerSummary("7", "用户", null));
        when(authorities.resolveConsumerOrder(7L, 81L)).thenReturn(71L);
        when(authorities.requestId()).thenReturn("request-91");
        when(transaction.create(eq(7L), eq(71L), eq(List.of(81L)),
                eq("PLAN_CHANGED"), eq("行程变化"), eq("refund-key-001"),
                anyString(), eq("request-91"))).thenReturn(
                        new FinanceRefundTransaction.Outcome(91L, "xid-601"));
        when(repository.findRefund(91L)).thenReturn(refund(7L,
                LocalDateTime.of(2026, 10, 25, 12, 0)));
        when(repository.findItems(91L)).thenReturn(List.of(item()));
        var service = new FinanceRefundService(authorities,
                mock(FinanceAdminAuthorityService.class), transaction,
                mock(AdminRefundDecisionTransaction.class), repository, events);

        service.requestSingle(81L, new VoucherRefundDTO(
                "PLAN_CHANGED", "行程变化", 1), "refund-key-001");

        var order = org.mockito.Mockito.inOrder(authorities, transaction);
        order.verify(authorities).requireConsumer();
        order.verify(authorities).resolveConsumerOrder(7L, 81L);
        order.verify(transaction).create(eq(7L), eq(71L), eq(List.of(81L)),
                eq("PLAN_CHANGED"), eq("行程变化"), eq("refund-key-001"),
                anyString(), eq("request-91"));
    }

    @Test
    void createsOrderRefundAndReturnsCurrentFinanceFact() {
        var authorities = mock(FinanceAuthorityGateway.class);
        var transaction = mock(FinanceRefundTransaction.class);
        var repository = mock(FinanceRefundRepository.class);
        var events = mock(FinanceRefundEventStore.class);
        when(authorities.requireConsumer()).thenReturn(new ConsumerSummary("7", "用户", null));
        when(authorities.requestId()).thenReturn("request-91");
        when(transaction.create(eq(7L), eq(71L), eq(List.of(81L)),
                eq("PLAN_CHANGED"), eq("行程变化"), eq("refund-key-001"),
                anyString(), eq("request-91"))).thenReturn(
                        new FinanceRefundTransaction.Outcome(91L, "xid-601"));
        var refund = refund(7L, LocalDateTime.of(2026, 10, 25, 12, 0));
        when(repository.findRefund(91L)).thenReturn(refund);
        when(repository.findItems(91L)).thenReturn(List.of(new FinanceRefundRepository.Item(
                92L, 81L, false, 500L, 300L, 30L, 20L, 0L,
                300L, 0L, "PENDING", 0L, 0L)));
        var service = new FinanceRefundService(authorities,
                mock(FinanceAdminAuthorityService.class), transaction,
                mock(AdminRefundDecisionTransaction.class), repository, events);

        var view = service.requestOrder(new ConsumerRefundDTO(71L, List.of(81L),
                "PLAN_CHANGED", "行程变化"), "refund-key-001");

        assertEquals("91", view.id());
        assertEquals("71", view.orderId());
        assertEquals("81", view.items().getFirst().voucherId());
        assertEquals("计划有变没时间消费", view.reason());
        verify(events).markGlobalCommitted("xid-601");
    }

    @Test
    void listsOwnedRefundsByNormalizedStatusAndLoadsItemsInOneBatch() {
        var authorities = mock(FinanceAuthorityGateway.class);
        var repository = mock(FinanceRefundRepository.class);
        when(authorities.requireConsumer()).thenReturn(new ConsumerSummary("7", "用户", null));
        var refund = refund(7L, LocalDateTime.of(2026, 10, 25, 12, 0));
        var item = item();
        when(repository.findRefunds(7L, "REQUESTED", 1, 20))
                .thenReturn(new FinanceRefundRepository.RefundPage(List.of(refund), 1));
        when(repository.findItemsByRefundIds(List.of(91L))).thenReturn(Map.of(91L, List.of(item)));
        var service = new FinanceRefundService(authorities,
                mock(FinanceAdminAuthorityService.class), mock(FinanceRefundTransaction.class),
                mock(AdminRefundDecisionTransaction.class),
                repository, mock(FinanceRefundEventStore.class));

        var page = service.list("requested", 1, 20);

        assertEquals(1, page.total());
        assertEquals("91", page.items().getFirst().id());
        assertEquals("81", page.items().getFirst().items().getFirst().voucherId());
        verify(repository).findItemsByRefundIds(List.of(91L));
    }

    @Test
    void rejectsUnknownStatusBeforeQueryingFinanceFacts() {
        var authorities = mock(FinanceAuthorityGateway.class);
        var repository = mock(FinanceRefundRepository.class);
        when(authorities.requireConsumer()).thenReturn(new ConsumerSummary("7", "用户", null));
        var service = new FinanceRefundService(authorities,
                mock(FinanceAdminAuthorityService.class), mock(FinanceRefundTransaction.class),
                mock(AdminRefundDecisionTransaction.class),
                repository, mock(FinanceRefundEventStore.class));

        FinanceBusinessException error = assertThrows(FinanceBusinessException.class,
                () -> service.list("UNKNOWN", 1, 20));

        assertEquals("INVALID_STATUS", error.code());
        verify(repository, never()).findRefunds(eq(7L), anyString(), eq(1), eq(20));

        FinanceBusinessException spaced = assertThrows(FinanceBusinessException.class,
                () -> service.list(" REQUESTED ", 1, 20));
        assertEquals("INVALID_STATUS", spaced.code());
    }

    @Test
    void hidesMissingAndForeignRefundDetails() {
        var authorities = mock(FinanceAuthorityGateway.class);
        var repository = mock(FinanceRefundRepository.class);
        when(authorities.requireConsumer()).thenReturn(new ConsumerSummary("7", "用户", null));
        when(repository.findRefundForUser(91L, 7L)).thenReturn(null);
        var service = new FinanceRefundService(authorities,
                mock(FinanceAdminAuthorityService.class), mock(FinanceRefundTransaction.class),
                mock(AdminRefundDecisionTransaction.class),
                repository, mock(FinanceRefundEventStore.class));

        FinanceBusinessException error = assertThrows(FinanceBusinessException.class,
                () -> service.get(91L));

        assertEquals(404, error.status());
        assertEquals("REFUND_NOT_FOUND", error.code());
    }

    @Test
    void buildsChronologicalTimelineFromRefundAndAttempts() {
        var authorities = mock(FinanceAuthorityGateway.class);
        var repository = mock(FinanceRefundRepository.class);
        when(authorities.requireConsumer()).thenReturn(new ConsumerSummary("7", "用户", null));
        var refund = refund(7L, LocalDateTime.of(2026, 10, 25, 12, 0));
        when(repository.findRefundForUser(91L, 7L)).thenReturn(refund);
        when(repository.findAttempts(91L)).thenReturn(List.of(new FinanceRefundRepository.Attempt(
                "FAILED", "渠道超时", 1, LocalDateTime.of(2026, 10, 25, 12, 1),
                LocalDateTime.of(2026, 10, 25, 12, 2))));
        var service = new FinanceRefundService(authorities,
                mock(FinanceAdminAuthorityService.class), mock(FinanceRefundTransaction.class),
                mock(AdminRefundDecisionTransaction.class),
                repository, mock(FinanceRefundEventStore.class));

        var timeline = service.timeline(91L);

        assertEquals(List.of("APPLICATION_CREATED", "REVIEW_COMPLETED", "EXECUTION_STARTED",
                "EXECUTION_RESULT"), timeline.stream().map(event -> event.type()).toList());
        assertEquals("退款执行失败", timeline.getLast().title());
        assertEquals("渠道超时", timeline.getLast().description());
    }

    @Test
    void listsAdminProcessingQueueAndReadsAnyRefundOwnership() {
        var authorities = mock(FinanceAuthorityGateway.class);
        var admins = mock(FinanceAdminAuthorityService.class);
        var repository = mock(FinanceRefundRepository.class);
        when(admins.current()).thenReturn(new AdminAuthority(
                "9", "PLATFORM_ADMIN", List.of("REFUND_MANAGE")));
        var refund = refund(77L, LocalDateTime.of(2026, 10, 25, 12, 0));
        when(repository.findAdminRefunds(null, "PROCESSING", 1, 20))
                .thenReturn(new FinanceRefundRepository.RefundPage(List.of(refund), 1));
        when(repository.findItemsByRefundIds(List.of(91L))).thenReturn(Map.of(91L, List.of(item())));
        when(repository.findRefund(91L)).thenReturn(refund);
        when(repository.findItems(91L)).thenReturn(List.of(item()));
        var service = new FinanceRefundService(authorities, admins,
                mock(FinanceRefundTransaction.class), mock(AdminRefundDecisionTransaction.class), repository,
                mock(FinanceRefundEventStore.class));

        var page = service.listAdmin("REJECTED", " processing ", 1, 20);
        var detail = service.getAdmin(91L);

        assertEquals(1, page.total());
        assertEquals("91", detail.id());
        assertEquals("77", Long.toString(refund.userId()));
        verify(repository).findAdminRefunds(null, "PROCESSING", 1, 20);
        verify(admins, org.mockito.Mockito.times(2)).current();
    }

    @Test
    void rejectsUnknownAdminQueueBeforeReadingFinanceFacts() {
        var admins = mock(FinanceAdminAuthorityService.class);
        var repository = mock(FinanceRefundRepository.class);
        when(admins.current()).thenReturn(new AdminAuthority(
                "9", "PLATFORM_ADMIN", List.of("REFUND_MANAGE")));
        var service = new FinanceRefundService(mock(FinanceAuthorityGateway.class), admins,
                mock(FinanceRefundTransaction.class), mock(AdminRefundDecisionTransaction.class), repository,
                mock(FinanceRefundEventStore.class));

        FinanceBusinessException error = assertThrows(FinanceBusinessException.class,
                () -> service.listAdmin(null, "CONNECTED", 1, 20));

        assertEquals("INVALID_REFUND_QUEUE", error.code());
        verify(repository, never()).findAdminRefunds(eq(null), anyString(), eq(1), eq(20));
    }

    @Test
    void approvesAdminRefundAndResolvesOutboxOnlyAfterGlobalSuccess() {
        var admins = mock(FinanceAdminAuthorityService.class);
        var decisions = mock(AdminRefundDecisionTransaction.class);
        var repository = mock(FinanceRefundRepository.class);
        var events = mock(FinanceRefundEventStore.class);
        when(admins.current()).thenReturn(new AdminAuthority(
                "9", "PLATFORM_ADMIN", List.of("REFUND_MANAGE")));
        when(admins.requestId()).thenReturn("request-approval-91");
        when(decisions.decide(91L, 9L, true, null,
                "approve-key-001", "request-approval-91"))
                .thenReturn(new AdminRefundDecisionTransaction.Outcome(91L, true, "xid-901"));
        when(repository.findRefund(91L)).thenReturn(refund(
                7L, LocalDateTime.of(2026, 10, 25, 12, 0)));
        var service = new FinanceRefundService(mock(FinanceAuthorityGateway.class), admins,
                mock(FinanceRefundTransaction.class), decisions, repository, events);

        var view = service.decideAdmin(91L, true, null, "approve-key-001");

        assertEquals("91", view.id());
        verify(events).markGlobalCommitted("xid-901");
    }

    private FinanceRefundRepository.Refund refund(long userId, LocalDateTime requestedAt) {
        return new FinanceRefundRepository.Refund(91L, 81L, 71L, userId, 10L,
                300L, "REQUESTED", "PLAN_CHANGED", "行程变化", "双人餐", "MOCK",
                "CONSUMER", null, null, null, null, "AUTO_APPROVED",
                "WAITING_EXECUTION", null, null, null, 0, null, null, null, 0,
                requestedAt, null, requestedAt);
    }

    private FinanceRefundRepository.Item item() {
        return new FinanceRefundRepository.Item(92L, 81L, false, 500L, 300L,
                30L, 20L, 0L, 300L, 0L, "PENDING", 0L, 0L);
    }
}
