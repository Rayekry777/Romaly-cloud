import java.nio.file.*;
import java.util.*;
import org.apache.rocketmq.acl.common.*;
import org.apache.rocketmq.client.ClientConfig;
import org.apache.rocketmq.client.consumer.*;
import org.apache.rocketmq.client.producer.*;
import org.apache.rocketmq.common.message.*;
import org.apache.rocketmq.remoting.protocol.body.*;
import org.apache.rocketmq.remoting.protocol.subscription.SubscriptionGroupConfig;
import org.apache.rocketmq.tools.admin.DefaultMQAdminExt;

public final class DiscoveryAclProbe {
  static final String NS="rocketmq-nameserver:9876", BROKER="rocketmq-broker:10911";
  static final String USER="roamly-discovery-product", TOPIC="roamly-domain-event";
  static final String DUSER="roamly-discovery-dead-letter", DTOPIC="roamly-dead-letter";
  static final String GROUP="roamly-discovery-product";
  static Map<String,String> read(String path) throws Exception {
    Map<String,String> result=new HashMap<>();
    for(String raw:Files.readAllLines(Path.of(path))){
      String line=raw.trim(); if(line.isEmpty()||line.startsWith("#"))continue;
      int p=line.indexOf('='); if(p<0)p=line.indexOf(':');
      if(p>0)result.put(line.substring(0,p).trim(),line.substring(p+1).trim());
    } return result;
  }
  static AclClientRPCHook hook(String key,String secret){return new AclClientRPCHook(new SessionCredentials(key,secret));}
  static <T extends ClientConfig> T config(T c){c.setNamesrvAddr(NS);c.setInstanceName("discovery-acl-"+UUID.randomUUID());c.setVipChannelEnabled(false);return c;}
  static void setup(Map<String,String>a,Map<String,String>d,Map<String,String>x)throws Exception{
    DefaultMQAdminExt admin=config(new DefaultMQAdminExt(hook(a.get("accessKey"),a.get("secretKey")),5000)); admin.start();
    try{
      SubscriptionGroupConfig cfg=new SubscriptionGroupConfig();cfg.setGroupName(GROUP);admin.createAndUpdateSubscriptionGroupConfig(BROKER,cfg);
      UserInfo existing=admin.getUser(BROKER,USER);
      if(existing==null)admin.createUser(BROKER,UserInfo.of(USER,d.get("RAY_DISCOVERY_ROCKETMQ_SECRET_KEY"),"Normal","Enable"));
      else if(!d.get("RAY_DISCOVERY_ROCKETMQ_SECRET_KEY").equals(existing.getPassword())||!"Normal".equalsIgnoreCase(existing.getUserType())||!"Enable".equalsIgnoreCase(existing.getUserStatus()))throw new IllegalStateException("user drift");
      AclInfo desired=new AclInfo();desired.setSubject("User:"+USER);AclInfo.PolicyInfo policy=new AclInfo.PolicyInfo();policy.setPolicyType("Custom");
      List<AclInfo.PolicyEntryInfo> entries=new ArrayList<>();
      for(String resource:List.of("Topic:"+TOPIC,"Group:"+GROUP)){AclInfo.PolicyEntryInfo e=new AclInfo.PolicyEntryInfo();e.setResource(resource);e.setActions(new ArrayList<>(List.of("Sub")));e.setDecision("Allow");entries.add(e);}policy.setEntries(entries);desired.setPolicies(List.of(policy));
      AclInfo old=admin.getAcl(BROKER,"User:"+USER);if(old==null)admin.createAcl(BROKER,desired);else{
        Set<String> actual=new TreeSet<>();for(var p:old.getPolicies())for(var e:p.getEntries())actual.add(e.getResource()+"="+String.join(",",e.getActions()).toLowerCase()+"="+e.getDecision().toLowerCase());
        Set<String> expected=Set.of("Topic:"+TOPIC+"=sub=allow","Group:"+GROUP+"=sub=allow");if(!actual.equals(expected))throw new IllegalStateException("acl drift");
      }
      UserInfo dead=admin.getUser(BROKER,DUSER);
      if(dead==null)admin.createUser(BROKER,UserInfo.of(DUSER,x.get("RAY_DISCOVERY_DEAD_LETTER_ROCKETMQ_SECRET_KEY"),"Normal","Enable"));
      else if(!x.get("RAY_DISCOVERY_DEAD_LETTER_ROCKETMQ_SECRET_KEY").equals(dead.getPassword()))throw new IllegalStateException("dead-letter user drift");
      AclInfo da=new AclInfo();da.setSubject("User:"+DUSER);AclInfo.PolicyInfo dp=new AclInfo.PolicyInfo();dp.setPolicyType("Custom");AclInfo.PolicyEntryInfo de=new AclInfo.PolicyEntryInfo();de.setResource("Topic:"+DTOPIC);de.setActions(new ArrayList<>(List.of("Pub")));de.setDecision("Allow");dp.setEntries(List.of(de));da.setPolicies(List.of(dp));AclInfo oldDa=admin.getAcl(BROKER,"User:"+DUSER);if(oldDa==null)admin.createAcl(BROKER,da);else{Set<String>actual=new TreeSet<>();for(var p:oldDa.getPolicies())for(var e:p.getEntries())actual.add(e.getResource()+"="+String.join(",",e.getActions()).toLowerCase()+"="+e.getDecision().toLowerCase());if(!actual.equals(Set.of("Topic:"+DTOPIC+"=pub=allow")))throw new IllegalStateException("dead-letter acl drift");}
    }finally{admin.shutdown();}
  }
  interface Attempt{void run()throws Exception;}
  static int code(Throwable failure){for(Throwable value=failure;value!=null;value=value.getCause()){if(value instanceof org.apache.rocketmq.client.exception.MQBrokerException broker)return broker.getResponseCode();if(value instanceof org.apache.rocketmq.client.exception.MQClientException client&&client.getResponseCode()==16)return 16;}return -1;}
  static void denied(Attempt a)throws Exception{try{a.run();throw new IllegalStateException("operation allowed");}catch(Exception expected){if(code(expected)!=16)throw expected;}}
  static void verify(Map<String,String>d,Map<String,String>x)throws Exception{
    var h=hook(d.get("RAY_DISCOVERY_ROCKETMQ_ACCESS_KEY"),d.get("RAY_DISCOVERY_ROCKETMQ_SECRET_KEY"));
    DefaultMQPullConsumer allowed=config(new DefaultMQPullConsumer(GROUP,h));allowed.start();try{allowed.pull(new MessageQueue(TOPIC,"roamly-broker",0),"*",0,1);}finally{allowed.shutdown();}
    DefaultMQProducer writer=config(new DefaultMQProducer("discovery-denied",h));writer.setRetryTimesWhenSendFailed(0);writer.start();try{denied(()->writer.send(new Message(TOPIC,"denied".getBytes())));}finally{writer.shutdown();}
    DefaultMQPullConsumer otherTopic=config(new DefaultMQPullConsumer(GROUP,h));otherTopic.start();try{denied(()->otherTopic.pull(new MessageQueue("roamly-realtime-event","roamly-broker",0),"*",0,1));}finally{otherTopic.shutdown();}
    DefaultMQPullConsumer otherGroup=config(new DefaultMQPullConsumer("discovery-cross-group-denied",h));otherGroup.start();try{denied(()->otherGroup.pull(new MessageQueue(TOPIC,"roamly-broker",0),"*",0,1));}finally{otherGroup.shutdown();}
    DefaultMQAdminExt admin=config(new DefaultMQAdminExt(h,5000));admin.start();try{denied(()->admin.getAcl(BROKER,"User:"+USER));}finally{admin.shutdown();}
    var dh=hook(x.get("RAY_DISCOVERY_DEAD_LETTER_ROCKETMQ_ACCESS_KEY"),x.get("RAY_DISCOVERY_DEAD_LETTER_ROCKETMQ_SECRET_KEY"));
    DefaultMQProducer deadWriter=config(new DefaultMQProducer("discovery-dead-letter-probe",dh));deadWriter.start();try{if(deadWriter.send(new Message(DTOPIC,"InfrastructureVerification","probe".getBytes())).getSendStatus()!=SendStatus.SEND_OK)throw new IllegalStateException("dead-letter send");denied(()->deadWriter.send(new Message(TOPIC,"denied".getBytes())));}finally{deadWriter.shutdown();}
    DefaultMQPullConsumer deadReader=config(new DefaultMQPullConsumer("discovery-dead-letter-read-denied",dh));deadReader.start();try{denied(()->deadReader.pull(new MessageQueue(DTOPIC,"roamly-broker",0),"*",0,1));}finally{deadReader.shutdown();}
  }
  static void productWrite(Map<String,String>p)throws Exception{
    var h=hook(p.get("RAY_ROCKETMQ_AUDIT_ACCESS_KEY"),p.get("RAY_ROCKETMQ_AUDIT_SECRET_KEY"));
    DefaultMQProducer writer=config(new DefaultMQProducer("roamly-product-preflight-"+UUID.randomUUID(),h));
    writer.setRetryTimesWhenSendFailed(0);writer.setSendMsgTimeout(3000);writer.start();
    try{
      Message message=new Message(TOPIC,"InfrastructureVerification","discovery-preflight".getBytes());
      message.setKeys(UUID.randomUUID().toString());SendResult result=writer.send(message);
      if(result==null||result.getSendStatus()!=SendStatus.SEND_OK)throw new IllegalStateException("broker not writable");
    }finally{writer.shutdown();}
  }
  public static void main(String[]args){try{
    if("product".equals(args[0]))productWrite(read("/run/roamly/product.env"));
    else{Map<String,String>d=read("/run/roamly/discovery.env"),x=read("/run/roamly/dead-letter.env");if("setup".equals(args[0]))setup(read("/run/roamly/admin.yml"),d,x);else verify(d,x);}
    System.out.println("ROAMLY_DISCOVERY_ACL_RESULT PASS");
  }catch(Exception e){System.err.println("ROAMLY_DISCOVERY_ACL_RESULT FAIL "+e.getClass().getSimpleName());System.exit(1);}}
}
