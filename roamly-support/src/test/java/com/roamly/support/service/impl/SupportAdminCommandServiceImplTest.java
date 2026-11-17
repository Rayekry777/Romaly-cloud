package com.roamly.support.service.impl;

import com.roamly.support.event.SupportAuditEventStore;
import com.roamly.support.exception.SupportBusinessException;
import com.roamly.support.repository.SupportTicketRepository;
import com.roamly.support.security.SupportAdminAuthority;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.roamly.support.dto.CustomerServiceReplyDTO;
import com.roamly.support.dto.CustomerServiceStatusDTO;
import com.roamly.support.enums.CustomerServiceTicketStatus;
import com.roamly.support.vo.CustomerServiceTicketVO;
import com.roamly.api.identity.AdminAuthority;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 固定管理员认领、回复、内部备注和附件事务边界。 */
class SupportAdminCommandServiceImplTest {
    private static final LocalDateTime NOW = LocalDateTime.of(
            2026, 10, 29, 12, 30, 0);
    private final SupportAdminAuthority authority = mock(SupportAdminAuthority.class);
    private final SupportTicketRepository tickets = mock(SupportTicketRepository.class);
    private final SupportAuditEventStore audits = mock(SupportAuditEventStore.class);
    private final IdentifierGenerator identifiers = mock(IdentifierGenerator.class);
    private final CustomerServiceTicketVO view = mock(CustomerServiceTicketVO.class);
    private final SupportAdminCommandServiceImpl service =
            new SupportAdminCommandServiceImpl(authority, tickets, audits, identifiers,
                    Clock.fixed(Instant.parse("2026-10-29T04:30:00Z"),
                            ZoneId.of("Asia/Shanghai")));

    @BeforeEach
    void setUp() {
        when(authority.requireManage()).thenReturn(admin("9", "CUSTOMER_SERVICE"));
        when(tickets.findAdmin(9L, 71L)).thenReturn(view);
        when(identifiers.nextId(service)).thenReturn(101L);
    }

    @Test
    void claimsOpenTicketWithSystemMessageAndSameTransactionAudit() {
        when(tickets.claimOpenTicket(71L, 9L)).thenReturn(true);
        when(tickets.currentVersion(71L)).thenReturn(4);

        assertEquals(view, service.claim(71L));

        verify(tickets).insertSystemMessage(
                101L, 71L, 9L, "工单已被客服认领");
        verify(tickets).completeClaimMessage(71L, NOW);
        verify(audits).append(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.eq("CUSTOMER_SERVICE_TICKET_CLAIMED"),
                org.mockito.ArgumentMatchers.eq(71L), org.mockito.ArgumentMatchers.eq(4L));
    }

    @Test
    void distinguishesMissingAndAlreadyClaimedTicket() {
        when(tickets.claimOpenTicket(71L, 9L)).thenReturn(false);
        when(tickets.exists(71L)).thenReturn(false);
        assertEquals("TICKET_NOT_FOUND", assertThrows(SupportBusinessException.class,
                () -> service.claim(71L)).code());

        when(tickets.exists(71L)).thenReturn(true);
        assertEquals("TICKET_ALREADY_CLAIMED", assertThrows(
                SupportBusinessException.class, () -> service.claim(71L)).code());
        verify(tickets, never()).insertSystemMessage(
                org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void publicConsumerReplyAdvancesToWaitingCustomerAndBindsOwnAttachments() {
        when(tickets.lockAdmin(71L)).thenReturn(state(
                "CLAIMED", "CONSUMER", 9L, 4));
        CustomerServiceReplyDTO request = new CustomerServiceReplyDTO(
                "  已核查  ", null, List.of("201", "202"));

        assertEquals(view, service.reply(71L, request));

        verify(tickets).insertAdminMessage(101L, 71L, 9L,
                "PUBLIC", "已核查", "TEXT");
        verify(tickets).bindAdminAttachments(
                71L, 101L, 9L, List.of(201L, 202L), NOW);
        verify(tickets).completeAdminPublicReply(
                71L, 4, "WAITING_CUSTOMER", NOW);
        verify(audits).append(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.eq("CUSTOMER_SERVICE_REPLY_CREATED"),
                org.mockito.ArgumentMatchers.eq(71L), org.mockito.ArgumentMatchers.eq(5L));
    }

    @Test
    void publicMerchantReplyAdvancesToWaitingMerchant() {
        when(tickets.lockAdmin(71L)).thenReturn(state(
                "CLAIMED", "MERCHANT", 9L, 2));

        service.reply(71L, request());

        verify(tickets).completeAdminPublicReply(
                71L, 2, "WAITING_MERCHANT", NOW);
    }

    @Test
    void internalNotePreservesCurrentNonClosedStatus() {
        when(tickets.lockAdmin(71L)).thenReturn(state(
                "WAITING_CUSTOMER", "CONSUMER", 9L, 8));

        service.internalNote(71L, request());

        verify(tickets).insertAdminMessage(101L, 71L, 9L,
                "INTERNAL", "已核查", "TEXT");
        verify(tickets).completeAdminInternalNote(71L, 8, NOW);
        verify(tickets, never()).completeAdminPublicReply(
                org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyInt(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any());
    }

    @Test
    void rejectsUnclaimedClosedWrongAssigneeAndInvalidPublicTransition() {
        when(tickets.lockAdmin(71L)).thenReturn(state("OPEN", "CONSUMER", null, 1));
        assertEquals("TICKET_NOT_CLAIMED", error(() -> service.reply(71L, request())));

        when(tickets.lockAdmin(71L)).thenReturn(state("CLOSED", "CONSUMER", 9L, 2));
        assertEquals("TICKET_CLOSED", error(() -> service.reply(71L, request())));

        when(tickets.lockAdmin(71L)).thenReturn(state("CLAIMED", "CONSUMER", 10L, 2));
        assertEquals("TICKET_ASSIGNEE_REQUIRED", error(() -> service.reply(71L, request())));

        when(tickets.lockAdmin(71L)).thenReturn(
                state("WAITING_CUSTOMER", "CONSUMER", 9L, 2));
        assertEquals("INVALID_TICKET_TRANSITION",
                error(() -> service.reply(71L, request())));
    }

    @Test
    void platformAdministratorMayReplyForAnotherAssignee() {
        when(authority.requireManage()).thenReturn(admin("9", "PLATFORM_ADMIN"));
        when(tickets.lockAdmin(71L)).thenReturn(state(
                "CLAIMED", "CONSUMER", 10L, 2));

        assertEquals(view, service.reply(71L, request()));
        verify(tickets).completeAdminPublicReply(
                71L, 2, "WAITING_CUSTOMER", NOW);
    }

    @Test
    void rejectsDuplicateAndInvalidMessageTypeBeforeWriting() {
        when(tickets.lockAdmin(71L)).thenReturn(state(
                "CLAIMED", "CONSUMER", 9L, 2));
        assertEquals("DUPLICATE_ATTACHMENT", error(() -> service.reply(71L,
                new CustomerServiceReplyDTO("内容", "TEXT", List.of("201", "201")))));
        assertEquals("INVALID_MESSAGE_TYPE", error(() -> service.reply(71L,
                new CustomerServiceReplyDTO("内容", "VIDEO", List.of()))));
        verify(tickets, never()).insertAdminMessage(
                org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void updatesStatusWithSystemMessageTimeFactsAndAudit() {
        when(tickets.lockAdmin(71L)).thenReturn(state(
                "CLAIMED", "CONSUMER", 9L, 4));

        assertEquals(view, service.updateStatus(71L,
                new CustomerServiceStatusDTO(CustomerServiceTicketStatus.RESOLVED)));

        verify(tickets).completeAdminStatusTransition(
                71L, 4, "RESOLVED", null, NOW);
        verify(tickets).insertSystemMessage(101L, 71L, 9L,
                "工单状态由 CLAIMED 变更为 RESOLVED");
        verify(tickets).completeSystemMessage(71L, NOW);
        verify(audits).append(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.eq("CUSTOMER_SERVICE_STATUS_CHANGED"),
                org.mockito.ArgumentMatchers.eq(71L), org.mockito.ArgumentMatchers.eq(5L));
    }

    @Test
    void openToClaimedAutomaticallyAssignsCurrentAdministrator() {
        when(tickets.lockAdmin(71L)).thenReturn(state(
                "OPEN", "CONSUMER", null, 2));

        service.updateStatus(71L,
                new CustomerServiceStatusDTO(CustomerServiceTicketStatus.CLAIMED));

        verify(tickets).completeAdminStatusTransition(
                71L, 2, "CLAIMED", 9L, NOW);
    }

    @Test
    void rejectsIllegalStatusTransitionAndWrongAssignee() {
        when(tickets.lockAdmin(71L)).thenReturn(state(
                "OPEN", "CONSUMER", null, 1));
        assertEquals("INVALID_TICKET_TRANSITION", error(() -> service.updateStatus(
                71L, new CustomerServiceStatusDTO(
                        CustomerServiceTicketStatus.RESOLVED))));

        when(tickets.lockAdmin(71L)).thenReturn(state(
                "WAITING_CUSTOMER", "CONSUMER", 10L, 2));
        assertEquals("TICKET_ASSIGNEE_REQUIRED", error(() -> service.updateStatus(
                71L, new CustomerServiceStatusDTO(
                        CustomerServiceTicketStatus.CLAIMED))));

        verify(tickets, never()).completeAdminStatusTransition(
                org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyInt(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.nullable(Long.class),
                org.mockito.ArgumentMatchers.any());
    }

    private CustomerServiceReplyDTO request() {
        return new CustomerServiceReplyDTO("已核查", "TEXT", List.of());
    }

    private AdminAuthority admin(String id, String role) {
        return new AdminAuthority(id, role, List.of("CUSTOMER_SERVICE_MANAGE"));
    }

    private SupportTicketRepository.AdminTicketState state(
            String status, String applicant, Long assignee, int version) {
        return new SupportTicketRepository.AdminTicketState(
                status, applicant, assignee, version);
    }

    private String error(Runnable action) {
        return assertThrows(SupportBusinessException.class, action::run).code();
    }
}
