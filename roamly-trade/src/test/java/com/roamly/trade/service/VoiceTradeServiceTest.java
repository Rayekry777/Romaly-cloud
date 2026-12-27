package com.roamly.trade.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.roamly.api.trade.VoiceTradeContract.TradeRequest;
import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.vo.VoucherOrderConfirmationVO;

import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/** 两个内存事务竞争同一卡片，生产 MySQL/Seata 另行联调。 */
class VoiceTradeServiceTest {
    private final String session = UUID.randomUUID().toString();
    private final DriverManagerDataSource source =
            new DriverManagerDataSource(
                    "jdbc:h2:mem:" + session + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
    private final JdbcTemplate db = new JdbcTemplate(source);
    private final TransactionTemplate tx =
            new TransactionTemplate(new DataSourceTransactionManager(source));
    private VoiceTradeService service;
    private final AssistantLease lease = mock(AssistantLease.class);
    private final String epoch = UUID.randomUUID() + ":" + UUID.randomUUID();
    private final VoucherOrderConfirmationService pricing =
            mock(VoucherOrderConfirmationService.class);
    private long user = 7;

    @BeforeEach
    void init() throws Exception {
        String sql =
                Files.readString(
                        Path.of("src/main/resources/db/migration/V7__voice_trade_action.sql"));
        db.execute(
                sql.replace(" CHARACTER SET ascii COLLATE ascii_bin", "")
                        .replace(" ENGINE=InnoDB DEFAULT CHARSET=utf8mb4", ""));
        db.execute(Files.readString(Path.of("src/main/resources/db/migration/V8__voice_assistant_lease.sql")));
        when(lease.current(anyLong(), anyString(), anyLong())).thenReturn(epoch);
        db.execute(
                "CREATE TABLE voucher_order(id bigint primary key,user_id bigint,status"
                        + " varchar(20),shop_id bigint,product_title varchar(80),quantity"
                        + " int,pay_amount bigint,after_sale_status varchar(24) default 'NONE',"
                        + " payment_expire_time timestamp,create_time timestamp default CURRENT_TIMESTAMP)");
        db.update("INSERT INTO voucher_order(id,user_id,status,shop_id,product_title,quantity,pay_amount)"
                + " VALUES (88,7,'PENDING_PAYMENT',21,'套餐',1,12800)");
        var auth = mock(com.roamly.trade.security.TradeAuthorityGateway.class);
        when(auth.requireConsumer())
                .thenAnswer(
                        v ->
                                new com.roamly.api.identity.ConsumerSummary(
                                        Long.toString(user), "", ""));
        service =
                new VoiceTradeService(
                        db,
                        lease,
                        auth,
                        pricing,
                        mock(VoucherOrderService.class),
                        mock(ConsumerOrderCancelService.class));
        ReflectionTestUtils.setField(service, "enabled", true);
        var q = mock(VoucherOrderConfirmationVO.class);
        when(q.shopId()).thenReturn("21");
        when(q.productTitle()).thenReturn("套餐");
        when(q.payAmount()).thenReturn(12800L);
        when(q.quantity()).thenReturn(1);
        when(pricing.confirm(101L, 1)).thenReturn(q);
    }

    private String proposal(int v) {
        return tx.execute(
                status ->
                        service.handle(
                                        new TradeRequest(
                                                session, "t" + v, v, "BUY", null, "101", 1, null))
                                .getFirst()
                                .actionId());
    }

    private VoiceCommit action(String id) {
        return new VoiceCommit(db, id, user, 12800, 21, "套餐", 1, lease, session, 1, epoch);
    }

    @Test
    void ownerAndQuoteAreChecked() {
        var id = proposal(1);
        assertEquals(id, proposal(1));
        assertThrows(BusinessException.class, () -> action(id).check(12801L, 21L, "套餐", 1));
        assertThrows(BusinessException.class, () -> action(id).check(12800L, 21L, "套餐", 2));
        assertThrows(BusinessException.class, () -> action(id).check(12800L, 21L, "改名", 1));
        assertThrows(BusinessException.class, () -> action(id).check(12800L, 22L, "套餐", 1));
        assertThrows(
                BusinessException.class, () -> service.confirm(id, UUID.randomUUID().toString()));
        user = 19;
        assertEquals(
                404, assertThrows(BusinessException.class, () -> service.outcome(id)).status());
        assertThrows(
                BusinessException.class,
                () ->
                        service.handle(
                                new TradeRequest(
                                        session, "cancel", 2, "CANCEL", null, "88", 1, null)));
    }

    @Test
    void supersededAndExpiredFailClosed() {
        var first = proposal(1);
        var second = proposal(2);
        assertEquals("SUPERSEDED", service.outcome(first).status());
        assertThrows(BusinessException.class, () -> action(first).complete(88));
        db.update(
                "UPDATE voice_trade_action SET expires_at=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP)"
                        + " WHERE action_id=?",
                second);
        assertEquals("EXPIRED", service.outcome(second).status());
        assertThrows(BusinessException.class, () -> action(second).complete(88));
    }

    @Test
    void rollbackAndConcurrentReplay() throws Exception {
        var id = proposal(1);
        tx.executeWithoutResult(
                t -> {
                    action(id).complete(88);
                    t.setRollbackOnly();
                });
        assertEquals("PENDING", service.outcome(id).status());
        var start = new CountDownLatch(1);
        Callable<Boolean> click =
                () -> {
                    start.await();
                    try {
                        tx.executeWithoutResult(t -> action(id).complete(88));
                        return true;
                    } catch (BusinessException rejected) {
                        return false;
                    }
                };
        try (var pool = Executors.newFixedThreadPool(2)) {
            var left = pool.submit(click);
            var right = pool.submit(click);
            start.countDown();
            assertNotEquals(left.get(5, TimeUnit.SECONDS), right.get(5, TimeUnit.SECONDS));
        }
        assertEquals("88", service.confirm(id, session).orderId());
        assertEquals("PENDING_PAYMENT", service.confirm(id, session).orderStatus());
    }

    @Test
    void cannotCancelPaidOrder() {
        db.update("UPDATE voucher_order SET status='PAID'");
        assertThrows(
                BusinessException.class,
                () ->
                        service.handle(
                                new TradeRequest(
                                        session, "cancel", 1, "CANCEL", null, "88", 1, null)));
    }

    @Test
    void scopedWalletExcludesOtherOwnersExpiredAndRefundedVouchers() {
        db.execute(
                """
                CREATE TABLE user_voucher(id bigint primary key,user_id bigint,order_id bigint,
                shop_id bigint,status varchar(24),valid_begin_time timestamp,expire_time timestamp,
                remaining_use_count int,voucher_code varchar(64))
                """);
        db.update("UPDATE voucher_order SET status='PAID'");
        db.update(
                """
                INSERT INTO user_voucher VALUES
                (11,7,88,21,'UNUSED',NULL,TIMESTAMPADD(DAY,2,NOW()),1,'private-code'),
                (12,7,88,21,'UNUSED',NULL,TIMESTAMPADD(DAY,-1,NOW()),1,'expired'),
                (13,7,88,21,'REFUNDED',NULL,TIMESTAMPADD(DAY,1,NOW()),1,'refunded'),
                (14,7,88,21,'UNUSED',NULL,TIMESTAMPADD(DAY,10,NOW()),1,'later')
                """);
        for (int n = 0; n < 15; n++)
            db.update(
                    "INSERT INTO user_voucher"
                        + " VALUES(?,7,88,25,'UNUSED',NULL,TIMESTAMPADD(DAY,1,NOW()),1,'other-shop')",
                    100 + n);
        var q = new TradeRequest(session, "w", 1, "WALLET", "21", null, 0, "EXPIRING");
        var cards = service.handle(q);
        assertEquals(1, cards.size());
        assertEquals("11", cards.getFirst().id());
        assertTrue(cards.getFirst().detail().contains("剩余 1 次"));
        assertTrue(cards.getFirst().detail().contains("到期"));
        var past = service.handle(new TradeRequest(session, "w2", 1, "WALLET", "21", "12", 0, null));
        assertTrue(past.getFirst().detail().contains("已过期"));
        assertFalse(cards.toString().contains("private-code"));
        user = 19;
        assertTrue(service.handle(q).isEmpty());
    }

    @Test
    void absentLeaseRejectsDirectConfirmAndNewPreviewButAllowsDismissAndOrderQueries() {
        String id = proposal(1);
        when(lease.current(anyLong(), anyString(), anyLong())).thenReturn(null);
        assertEquals(503, assertThrows(BusinessException.class, () -> service.confirm(id, session)).status());
        assertEquals("REJECTED", service.outcome(id).status());
        assertEquals(503, assertThrows(BusinessException.class, () -> proposal(2)).status());
        assertTrue(service.handle(new TradeRequest(session, "close", 3, "DISMISS", null, null, 0, null)).isEmpty());
        db.update("UPDATE voucher_order SET payment_expire_time=TIMESTAMPADD(MINUTE,3,NOW())");
        var q = new TradeRequest(session, "read", 4, "ORDERS", null, null, 0, null);
        String detail = service.handle(q).getFirst().detail();
        assertTrue(detail.contains("待支付"));
        assertTrue(detail.contains("支付截止"));
        db.update("UPDATE voucher_order SET status='PAID',after_sale_status='REFUNDING'");
        assertTrue(service.handle(q).getFirst().detail().contains("售后：退款中"));
        user = 19;
        assertTrue(service.handle(q).isEmpty());
    }

    @Test
    void missingRedisOrDisabledAssistantDoesNotInitializeExtraConnections() {
        var connection = mock(org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory.class);
        var disabled = new AssistantLease(connection, 0, true, false);
        var noActions = new AssistantLease(connection, 0, false, true);
        var missing = new AssistantLease(null, 0, true, true);
        var deferred = new AssistantLease(connection, 0, true, true);
        assertNull(disabled.current(user, session, 1));
        assertNull(noActions.current(user, session, 1));
        assertNull(missing.current(user, session, 1));
        verifyNoInteractions(connection);
        when(connection.getStandaloneConfiguration())
                .thenThrow(new IllegalStateException("Redis unavailable"));
        assertNull(deferred.current(user, session, 1));
        deferred.destroy();
    }

    @Test
    void previousSchemaStillAllowsResultsAndDismissButNoTrading() {
        var id = proposal(1);
        tx.executeWithoutResult(t -> action(id).complete(88));
        var pending = proposal(2);
        // 仅在本用例专有的内存 H2 中还原上一版表结构。
        db.execute("ALTER TABLE voice_trade_action DROP COLUMN assistant_epoch");
        assertEquals("88", service.outcome(id).orderId());
        assertEquals("88", service.confirm(id, session).orderId());
        assertEquals("VOICE_STALE", assertThrows(BusinessException.class,
                () -> service.confirm(pending, session)).code());
        assertEquals(503, assertThrows(BusinessException.class, () -> proposal(3)).status());
        assertTrue(service.handle(new TradeRequest(session, "close", 4, "DISMISS", null, null, 0, null)).isEmpty());
    }

    @Test
    void previousEpochAndLegacyRowsCannotBeRevived() {
        var id = proposal(1);
        when(lease.current(anyLong(), anyString(), anyLong())).thenReturn("new-epoch");
        assertThrows(BusinessException.class, () -> proposal(1));
        assertThrows(BusinessException.class, () -> service.confirm(id, session));
        assertEquals("REJECTED", service.outcome(id).status());
        var next = proposal(2);
        db.update("UPDATE voice_trade_action SET assistant_epoch=NULL WHERE action_id=?", next);
        assertThrows(BusinessException.class, () -> service.confirm(next, session));
        assertEquals("REJECTED", service.outcome(next).status());
    }

    @Test
    void leaseLossDuringQuotationOrWhileWaitingForOrderLockRollsBackTheTransaction() {
        when(lease.current(user, session, 1)).thenReturn(epoch, null);
        assertThrows(BusinessException.class, () -> proposal(1));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM voice_trade_action", Integer.class));
        when(lease.current(user, session, 1)).thenReturn(epoch);
        var id = proposal(1);
        when(lease.current(user, session, 1)).thenReturn(null);
        assertThrows(BusinessException.class, () -> tx.executeWithoutResult(t -> action(id).complete(88)));
        assertEquals("PENDING", service.outcome(id).status());
        assertNull(service.outcome(id).orderId());
    }

    @Test
    void alreadySucceededCanBeReadAndReplayedEvenWhenOffline() {
        String id = proposal(1);
        tx.executeWithoutResult(t -> action(id).complete(88));
        when(lease.current(anyLong(), anyString(), anyLong())).thenReturn(null);
        ReflectionTestUtils.setField(service, "enabled", false);
        assertEquals("88", service.confirm(id, session).orderId());
        assertEquals("SUCCEEDED", service.outcome(id).status());
    }

    @Test
    void stoppedActionsStillPermitResultLookup() {
        var id = proposal(1);
        ReflectionTestUtils.setField(service, "enabled", false);
        assertEquals(
                503,
                assertThrows(BusinessException.class, () -> service.confirm(id, session)).status());
        assertEquals("PENDING", service.outcome(id).status());
        service.handle(new TradeRequest(session, "stop", 2, "DISMISS", null, null, 0, null));
        assertEquals("SUPERSEDED", service.outcome(id).status());
    }

    @Test
    void onlyDefinitiveRejectionsInvalidateTheCard() {
        var id = proposal(1);
        var writer = (VoucherOrderService) ReflectionTestUtils.getField(service, "orders");
        doThrow(BusinessException.conflict("ORDER_REQUEST_BUSY", "处理中"))
                .doThrow(BusinessException.conflict("VOUCHER_OUT_OF_STOCK", "库存不足"))
                .when(writer)
                .create(eq(101L), eq(1), eq("voice-" + id), any(VoiceCommit.class));
        assertThrows(BusinessException.class, () -> service.confirm(id, session));
        assertEquals("PENDING", service.outcome(id).status());
        assertThrows(BusinessException.class, () -> service.confirm(id, session));
        assertEquals("REJECTED", service.outcome(id).status());
    }
}
