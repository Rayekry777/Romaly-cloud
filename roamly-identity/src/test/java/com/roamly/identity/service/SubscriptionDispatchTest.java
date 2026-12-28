package com.roamly.identity.service;

import com.roamly.identity.client.SubscriptionFacts;
import com.roamly.identity.exception.BusinessException;
import java.util.*;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** H2 隔离验证真实授权事务与投递状态，替换外部网络，禁止真实微信收件。 */
class SubscriptionDispatchTest {
    private final SubscriptionFacts.Trade trade=mock(SubscriptionFacts.Trade.class);
    private final SubscriptionFacts.Finance finance=mock(SubscriptionFacts.Finance.class);
    private final SubscriptionFacts.Support support=mock(SubscriptionFacts.Support.class);
    private final WechatTemplates wx=mock(WechatTemplates.class);
    private JdbcTemplate db;
    private SubscriptionService service;

    @BeforeEach void init() {
        JdbcDataSource source=new JdbcDataSource();
        source.setURL("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1");
        db=new JdbcTemplate(source);
        db.execute("CREATE TABLE user_wechat_identity(app_id varchar(32),user_id bigint,openid varchar(32),status varchar(16))");
        db.execute("INSERT INTO user_wechat_identity VALUES('test',1,'recipient','ACTIVE'),('test',2,'other','ACTIVE')");
        db.execute("CREATE TABLE subscription_channel(app varchar(32),topic varchar(16),template varchar(128),enabled boolean, PRIMARY KEY(app,topic))");
        db.execute("""
          CREATE TABLE subscription_grant(app varchar(32),topic varchar(16),user_id bigint,template varchar(128),
          state varchar(16),accepted_at timestamp(3) DEFAULT CURRENT_TIMESTAMP(3),checked_at timestamp,
          PRIMARY KEY(app,topic,user_id))
          """);
        db.execute("""
          CREATE TABLE subscription_log(app varchar(32),topic varchar(16),user_id bigint,admin_id bigint,
          event_ref varchar(128),outcome varchar(30),api_code int,notice varchar(32),target_id bigint,
          created_at timestamp DEFAULT CURRENT_TIMESTAMP, UNIQUE(app,topic,user_id,event_ref))
          """);
        wx.app="test";
        wx.state="developer";
        when(wx.available()).thenReturn(true);
        when(wx.access()).thenReturn("isolated");
        service=new SubscriptionService(wx,db,new TransactionTemplate(new DataSourceTransactionManager(source)),trade,support,finance);
        for(var t:SubscriptionTopic.values())
            db.update("INSERT INTO subscription_channel VALUES('test',?,?,true)",t.name(),t.name());
        for(var sourceApi:List.of(trade,support,finance)) {
            when(sourceApi.lookup(anyString(),eq(1L),anyLong())).thenAnswer(inv->Map.of(
                    "target","134","serial","A12","detail","已取消","hint","仅供测试","ref",inv.getArgument(0)+"-134"));
        }
    }

    private void choose(SubscriptionTopic t,String action) {
        service.record(1,new SubscriptionService.Choice(t,t.name(),action));
    }

    @Test void allTopicsConsumeOnceAndLandingChecksOwner() {
        for(var t:SubscriptionTopic.values()) choose(t,"accept");
        service.poll();
        service.poll();
        verify(wx,times(5)).send(eq("isolated"),anyMap());
        assertEquals(5,db.queryForObject("SELECT COUNT(*) FROM subscription_log WHERE outcome='SENT'",Integer.class));
        String notice=db.queryForObject("SELECT notice FROM subscription_log WHERE topic='ORDER' AND outcome='SENT'",String.class);
        assertEquals("/package-order/pages/detail/index?id=134",service.landing(1,notice));
        assertThrows(BusinessException.class,()->service.landing(2,notice));
        db.update("UPDATE subscription_log SET created_at=DATEADD(DAY,-8,NOW())");
        assertThrows(BusinessException.class,()->service.landing(1,notice));
        choose(SubscriptionTopic.ORDER,"accept");
        service.poll();
        verify(wx,times(5)).send(anyString(),anyMap());
    }

    @Test void revocationRefusalMissingOrStaleTemplatePreventSending() {
        var t=SubscriptionTopic.ORDER;
        choose(t,"accept");
        assertThrows(BusinessException.class,()->choose(t,"accept"));
        choose(t,"revoke");
        choose(SubscriptionTopic.PAY,"reject");
        db.update("UPDATE subscription_channel SET enabled=false WHERE topic='ORDER'");
        assertThrows(BusinessException.class,()->choose(t,"accept"));
        assertThrows(BusinessException.class,()->service.record(1,new SubscriptionService.Choice(SubscriptionTopic.PAY,"old","accept")));
        service.poll();
        verify(wx,never()).send(anyString(),anyMap());
    }

    @Test void ambiguousResponseAndWechatRejectionAreNotRetried() {
        when(wx.send(anyString(),anyMap())).thenThrow(new IllegalStateException()).thenReturn(43101);
        choose(SubscriptionTopic.SUPPORT,"accept");
        choose(SubscriptionTopic.REFUND,"accept");
        service.poll();
        service.poll();
        verify(wx,times(2)).send(anyString(),anyMap());
        assertEquals(List.of("FAILED","UNKNOWN"),db.queryForList("SELECT state FROM subscription_grant ORDER BY state",String.class));
    }
}
