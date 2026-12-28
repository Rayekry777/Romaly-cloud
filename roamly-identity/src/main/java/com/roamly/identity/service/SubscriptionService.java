package com.roamly.identity.service;

import com.roamly.identity.client.SubscriptionFacts;
import com.roamly.identity.exception.BusinessException;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** 单个微信应用、用户、主题只保留一份未消费意愿。微信最终裁决订阅资格。 */
@Service
@EnableScheduling
@RequiredArgsConstructor
public class SubscriptionService {
    private final WechatTemplates wx;
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final SubscriptionFacts.Trade trade;
    private final SubscriptionFacts.Support support;
    private final SubscriptionFacts.Finance finance;

    public record Choice(SubscriptionTopic topic, String template, String result) {}
    public record Change(SubscriptionTopic topic, String template, Boolean enabled) {}
    public record Channel(SubscriptionTopic topic,String title,String fields,String template,
                          boolean enabled,String synced,long waiting,long sent,long errors) {}
    public record Option(SubscriptionTopic topic,String template,boolean enabled,String state) {}
    public record Log(String time,String topic,String outcome,Integer code,String actor) {}
    public record Board(String environment,List<Channel> channels,List<Log> records) {}

    private void audit(String topic,Long user,Long admin,String outcome) {
        db.update("INSERT INTO subscription_log(app,topic,user_id,admin_id,outcome) VALUES(?,?,?,?,?)",
                wx.app,topic,user,admin,outcome);
    }

    public Board board() {
        var channels=db.query("""
                SELECT c.topic,c.template,c.enabled,DATE_FORMAT(c.synced,'%Y-%m-%d %H:%i:%s'),
                (SELECT COUNT(*) FROM subscription_grant g WHERE g.app=c.app AND g.topic=c.topic AND state='WAITING'),
                (SELECT COUNT(*) FROM subscription_log l WHERE l.app=c.app AND l.topic=c.topic AND outcome='SENT'),
                (SELECT COUNT(*) FROM subscription_log l WHERE l.app=c.app AND l.topic=c.topic AND outcome IN ('UNKNOWN','FAILED','SENDING'))
                FROM subscription_channel c WHERE app=? ORDER BY FIELD(topic,'PAY','VOUCHER','ORDER','REFUND','SUPPORT')
                """,(r,i)->{
            var t=SubscriptionTopic.valueOf(r.getString(1));
            return new Channel(t,t.title,t.fields,r.getString(2),r.getBoolean(3),r.getString(4),
                    r.getLong(5),r.getLong(6),r.getLong(7));
        },wx.app);
        var logs=db.query("""
                SELECT DATE_FORMAT(created_at,'%Y-%m-%d %H:%i:%s'),topic,outcome,api_code,admin_id
                FROM subscription_log WHERE app=? ORDER BY id DESC LIMIT 50
                """,(r,i)->new Log(r.getString(1),r.getString(2),r.getString(3),r.getObject(4,Integer.class),
                r.getString(5)==null?"":r.getString(5)),wx.app);
        return new Board(wx.state,channels,logs);
    }

    public Board sync(long admin) {
        Map<SubscriptionTopic,String> current;
        try {
            current=wx.templates();
        } catch(RuntimeException ex) {
            audit("ALL",null,admin,"SYNC_FAILED");
            throw new BusinessException(503,"WECHAT_SYNC_FAILED","微信模板查询失败，已保留原配置");
        }
        tx.executeWithoutResult(status->{
            for(var t:SubscriptionTopic.values()) {
                String template=current.getOrDefault(t,"");
                db.update("""
                    INSERT INTO subscription_channel(app,topic,template,synced) VALUES(?,?,?,NOW())
                    ON DUPLICATE KEY UPDATE enabled=IF(template=?,enabled,false), template=?, synced=NOW()
                    """,wx.app,t.name(),template,template,template);
                db.update("""
                    UPDATE subscription_grant SET state='REVOKED' WHERE app=? AND topic=?
                    AND template<>? AND state='WAITING'
                    """,wx.app,t.name(),template);
            }
            audit("ALL",null,admin,"SYNC");
        });
        return board();
    }

    public Board change(long admin,Change change) {
        if(change.topic()==null || change.enabled()==null || change.template()==null
                || change.template().isBlank() || !wx.available()) throw invalid();
        String topic=change.topic().name();
        tx.executeWithoutResult(status->{
            if(db.update("""
                    UPDATE subscription_channel SET enabled=? WHERE app=? AND topic=? AND template=? AND enabled<>?
                    """,change.enabled(),wx.app,topic,change.template(),change.enabled())!=1) throw invalid();
            if(!change.enabled()) db.update("""
                    UPDATE subscription_grant SET state='REVOKED' WHERE app=? AND topic=? AND state='WAITING'
                    """,wx.app,topic);
            audit(topic,null,admin,change.enabled()?"ENABLE":"DISABLE");
        });
        return board();
    }

    private BusinessException invalid() {
        return BusinessException.badRequest("SUBSCRIPTION_INVALID","订阅状态已变化，请刷新后重试");
    }

    public List<Option> options(long user) {
        if(!wx.available()) return List.of();
        return db.query("""
            SELECT c.topic,c.template,c.enabled,COALESCE(g.state,'NONE')
            FROM subscription_channel c JOIN user_wechat_identity u ON u.app_id=c.app AND u.user_id=? AND u.status='ACTIVE'
            LEFT JOIN subscription_grant g ON g.app=c.app AND g.topic=c.topic AND g.user_id=u.user_id AND g.template=c.template
            WHERE c.app=?
            """,(r,i)->new Option(SubscriptionTopic.valueOf(r.getString(1)),r.getBoolean(3)?r.getString(2):"",
                    r.getBoolean(3),r.getString(4)),user,wx.app);
    }

    public List<Option> record(long user,Choice choice) {
        if(choice.topic()==null || choice.result()==null || !wx.available()
                || !Set.of("accept","reject","ban","filter","revoke").contains(choice.result())) throw invalid();
        String topic=choice.topic().name();
        tx.executeWithoutResult(status->{
            if(db.queryForList("""
                    SELECT topic FROM subscription_channel WHERE topic=? AND app=? AND template=? AND enabled=1
                    FOR UPDATE
                    """,topic,wx.app,choice.template()).isEmpty()) throw invalid();
            var option=options(user).stream().filter(o->o.topic()==choice.topic()).findFirst().orElseThrow(this::invalid);
            boolean revoke="revoke".equals(choice.result());
            if("SENDING".equals(option.state()) || revoke!="WAITING".equals(option.state())) throw invalid();
            String next=switch(choice.result()) {
                case "accept" -> "WAITING";
                case "revoke" -> "REVOKED";
                default -> choice.result().toUpperCase(Locale.ROOT);
            };
            db.update("""
                    INSERT INTO subscription_grant(app,topic,user_id,template,state) VALUES(?,?,?,?,?)
                    ON DUPLICATE KEY UPDATE template=?,state=?,accepted_at=CURRENT_TIMESTAMP(3),checked_at=NULL
                    """,wx.app,topic,user,choice.template(),next,choice.template(),next);
            audit(topic,user,null,next);
        });
        return options(user);
    }

    private Map<String,String> facts(SubscriptionTopic topic,long user,long since) {
        SubscriptionFacts.Source source=switch(topic) {
            case SUPPORT -> support;
            case REFUND -> finance;
            default -> trade;
        };
        return source.lookup(topic.name(),user,since);
    }

    /** 读取保留的空 ID 以验证签名、数据库和服务路由，不构造消息、不触发发送。 */
    public Map<String,Boolean> check(long admin) {
        var result=new LinkedHashMap<String,Boolean>();
        for(var topic:SubscriptionTopic.values()) {
            try {
                result.put(topic.name(),facts(topic,Long.MAX_VALUE,System.currentTimeMillis()/1000).isEmpty());
            } catch(RuntimeException e) {
                org.slf4j.LoggerFactory.getLogger(SubscriptionService.class).warn(
                        "Subscription check {} failed: {} status={}",topic,e.getClass().getSimpleName(),
                        e instanceof feign.FeignException f ? f.status() : 0);
                result.put(topic.name(),false);
            }
        }
        audit("ALL",null,admin,result.containsValue(false)?"CHECK_FAILED":"CHECK");
        return result;
    }

    /** 只有申请消息的账号能在关联环境中解析目标，目标页再执行领域鉴权。 */
    public String landing(long user,String notice) {
        if(notice==null || !notice.matches("[a-f0-9]{32}")) throw invalid();
        var pages=db.query("""
                SELECT l.topic,l.target_id FROM subscription_log l JOIN user_wechat_identity u
                ON u.app_id=l.app AND u.user_id=l.user_id AND u.status='ACTIVE'
                WHERE l.app=? AND l.user_id=? AND l.notice=? AND l.outcome IN ('SENT','UNKNOWN')
                AND l.created_at>TIMESTAMPADD(DAY,-7,CURRENT_TIMESTAMP)
                """,(rs,i)->{
            var t=SubscriptionTopic.valueOf(rs.getString(1));
            return "/"+t.page+(t==SubscriptionTopic.VOUCHER?"":rs.getString(2));
        },wx.app,user,notice);
        if(pages.size()!=1) throw BusinessException.forbidden("NOTICE_EXPIRED","提醒已过期或不属于当前账号");
        return pages.getFirst();
    }

    private record Pending(SubscriptionTopic topic,long user,String template,long since,java.sql.Timestamp accepted) {}

    @Scheduled(fixedDelay=20000,initialDelay=20000)
    public void dispatch() {
        if(!wx.available()) return;
        // 上一次进程异常退出时，无法确定微信是否收件。保留记录，不自动重发。
        db.update("""
            UPDATE subscription_grant g JOIN subscription_log l
            ON g.app=l.app AND g.topic=l.topic AND g.user_id=l.user_id
            SET g.state='UNKNOWN',l.outcome='UNKNOWN' WHERE g.app=? AND g.state='SENDING'
            AND l.outcome='SENDING' AND l.created_at<NOW()-INTERVAL 5 MINUTE
            """,wx.app);
        poll();
    }

    void poll() {
        var pending=db.query("""
            SELECT g.topic,g.user_id,g.template,FLOOR(UNIX_TIMESTAMP(g.accepted_at)),g.accepted_at
            FROM subscription_grant g JOIN subscription_channel c
            ON c.app=g.app AND c.topic=g.topic AND c.template=g.template AND c.enabled=1
            WHERE g.app=? AND g.state='WAITING' ORDER BY g.checked_at,g.accepted_at LIMIT 50
            """,(r,i)->new Pending(SubscriptionTopic.valueOf(r.getString(1)),r.getLong(2),r.getString(3),
                     r.getLong(4),r.getTimestamp(5)),wx.app);
        for(var p:pending) {
            try {
                db.update("UPDATE subscription_grant SET checked_at=NOW() WHERE app=? AND topic=? AND user_id=?",
                        wx.app,p.topic.name(),p.user);
                deliver(p);
            } catch(RuntimeException e) {
                // 事实查询失败不消耗授权。响应不明的请求由上面的超时处理接管。
                audit(p.topic.name(),p.user,null,"POLL_FAILED");
            }
        }
    }

    private void deliver(Pending p) {
        String topic=p.topic.name();
        var fact=facts(p.topic,p.user,p.since);
        if(fact.isEmpty()) return;
        String ref=fact.get("ref");
        if(ref==null || ref.isBlank()) return;
        String recipient=db.queryForObject("""
                SELECT openid FROM user_wechat_identity WHERE app_id=? AND user_id=? AND status='ACTIVE'
                """,String.class,wx.app,p.user);
        String notice=UUID.randomUUID().toString().replace("-","");
        var payload=p.topic.message(p.template,recipient,wx.state,fact,notice);
        var access=wx.access();
        // 在出站调用前提交唯一事件及授权占用。重复轮询、撤销、模板变化均不能再次占用。
        boolean claimed=Boolean.TRUE.equals(tx.execute(status->{
            if(db.queryForList("""
                SELECT topic FROM subscription_channel WHERE app=? AND topic=? AND enabled=1 AND template=? FOR UPDATE
                """,wx.app,topic,p.template).isEmpty()) return false;
            if(db.update("""
                UPDATE subscription_grant SET state='SENDING' WHERE app=? AND topic=? AND user_id=? AND template=?
                AND accepted_at=? AND state='WAITING'
                """,wx.app,topic,p.user,p.template,p.accepted)!=1) return false;
            if(db.update("""
                INSERT IGNORE INTO subscription_log(app,topic,user_id,event_ref,outcome,notice,target_id) VALUES(?,?,?,?,'SENDING',?,?)
                """,wx.app,topic,p.user,ref,notice,fact.get("target"))!=1) {
                status.setRollbackOnly();
                return false;
            }
            return true;
        }));
        if(!claimed) return;
        int response;
        try { response=wx.send(access,payload); }
        catch(RuntimeException e) { response=-999; }
        final int code=response;
        String outcome=code==0?"SENT":code==-999?"UNKNOWN":"FAILED";
        tx.executeWithoutResult(status->{
            db.update("""
                UPDATE subscription_log SET outcome=?,api_code=? WHERE app=? AND topic=? AND user_id=? AND event_ref=?
                """,outcome,code,wx.app,topic,p.user,ref);
            db.update("""
                UPDATE subscription_grant SET state=? WHERE app=? AND topic=? AND user_id=? AND state='SENDING' AND accepted_at=?
                """,outcome,wx.app,topic,p.user,p.accepted);
        });
    }
}
