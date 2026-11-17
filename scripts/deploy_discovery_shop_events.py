"""Deploy and verify the committed Merchant -> Discovery shop-event slice.

The gate is deliberately independent from the earlier Product verifier because
Discovery already exists.  It updates only ``merchant`` and ``discovery``, keeps
both previous releases for a real rollback, never rewrites ``core/.env`` and
never removes containers, images, databases, queues or volumes.

Run only from a clean committed revision::

    python scripts/deploy_discovery_shop_events.py --confirm-target 192.168.126.129
"""
from __future__ import annotations

import argparse
import contextlib
from datetime import datetime, timedelta, timezone
import json
from pathlib import Path
import re
import secrets
import shlex
import shutil
import subprocess
import time
import urllib.error
import urllib.request
import uuid

import pymysql
import yaml

import deploy_discovery_product_events as shared
from artifact_integrity import require_embedded_dependencies
from deploy_trade_redemption_confirmation import append_env, target
from remote import HOST, REMOTE_ROOT, connect
from rocketmq_security import SECURITY
from verify_finance_refund_query import verify_refs
from vm_tunnel import forward
from xxl_job_env import ensure_file, ensure_xxl_job_env


ROOT = Path(__file__).resolve().parents[1]
SERVICES = ("merchant", "discovery")
CONTAINERS = {name: f"roamly-cloud-{name}-1" for name in SERVICES}
JARS = {name: ROOT / f"roamly-{name}/target/roamly-{name}-1.0.0-SNAPSHOT.jar"
        for name in SERVICES}
EMBEDDED = {
    "merchant": ("roamly-api", "roamly-infrastructure", "roamly-clients"),
    "discovery": ("roamly-api", "roamly-infrastructure"),
}
TOPIC = "roamly-domain-event"
EVENT_TYPE = "ShopDiscoveryChanged"
PRODUCER = "roamly-merchant-discovery"
CONSUMER = "roamly-discovery-shop"
DEAD_LETTER_PRODUCER = "roamly-discovery-dead-letter"
JOB_HANDLER = "merchantDiscoveryDelivery"
JOB_SCHEDULE = "0/5 * * * * ? *"
EVIDENCE = ROOT / "docs/verification/discovery-shop-events.json"
SOURCES = (
    "roamly-api", "roamly-infrastructure", "roamly-clients", "roamly-merchant",
    "roamly-discovery", "pom.xml", "deploy/Dockerfile.runtime", "deploy/Healthcheck.java",
    "scripts/deploy_discovery_shop_events.py", "scripts/test_deploy_discovery_shop_events.py",
    "scripts/deploy_discovery_product_events.py", "scripts/remote.py",
    "scripts/rocketmq_security.py", "scripts/vm_tunnel.py", "scripts/xxl_job_env.py",
    "scripts/artifact_integrity.py", "scripts/deploy_trade_redemption_confirmation.py",
    "scripts/verify_finance_refund_query.py",
)
FORBIDDEN_REMOTE = shared.FORBIDDEN_REMOTE


def guard_remote_command(command: str) -> str:
    """Use the proven destructive-command deny list for every remote command."""
    return shared.guard_remote_command(command)


def quiet(ssh, command: str, timeout: int = 300) -> str:
    return shared.quiet(ssh, command, timeout)


def private_remote_output(ssh, command: str, timeout: int = 60) -> str:
    """Read an existing container environment into memory without logging it."""
    guard_remote_command(command)
    _, stdout, stderr = ssh.exec_command(command, timeout=timeout)
    output = stdout.read().decode()
    error = stderr.read().decode()
    code = stdout.channel.recv_exit_status()
    if code:
        raise RuntimeError("Private remote inspection failed with exit code " + str(code)
                           + ("; " + error.strip()[:160] if error.strip() else ""))
    return output


def parse_args(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--confirm-target", required=True)
    args = parser.parse_args(argv)
    if args.confirm_target != HOST:
        parser.error("--confirm-target must exactly match the authorized VM")
    return args


def evidence_skeleton(sha: str, release: str, previous: dict[str, str]) -> dict:
    """All runtime claims start false and are flipped only after their exact gate."""
    return {
        "schemaVersion": 1,
        "scope": "MERCHANT_LOCAL_BUSINESS_WRITES_TO_DISCOVERY",
        "gitSha": sha,
        "verifiedAt": None,
        "target": {"host": HOST, "gatewayPort": 18080, "services": list(SERVICES)},
        "release": release,
        "previousReleases": previous,
        "imageIds": {},
        "migrations": {"merchant": "V5", "discovery": "V4", "upgradeBackfill": False,
                       "freshV1ToV5": False, "flywayHistory": {}},
        "acl": {"producer": PRODUCER, "consumer": CONSUMER, "topic": TOPIC,
                "deadLetterProducer": DEAD_LETTER_PRODUCER,
                "deadLetterTopic": "roamly-dead-letter",
                "producerPublishOnly": False, "consumerGroupSubscribeOnly": False,
                "crossTopicDenied": False, "crossGroupDenied": False,
                "administrationDenied": False, "deadLetterPublishOnly": False,
                "deadLetterBusinessTopicDenied": False,
                "deadLetterReadDenied": False, "deadLetterAdministrationDenied": False,
                "credentialsExposed": False},
        "transport": {"creation": False, "governance": False, "reviewCreate": False,
                      "reviewUpdate": False, "reviewDelete": False,
                      "fullSnapshot": False, "brokerAccepted": False,
                      "outboxConfirmed": False, "inboxConsumed": False,
                      "projectionApplied": False},
        "versioning": {"independentVersion": False, "exactIncrement": False,
                       "noOpDoesNotIncrement": False,
                       "duplicateEventIdDeduplicated": False,
                       "staleVersionRejected": False,
                       "sameVersionOlderOccurredAtRejected": False,
                       "sameVersionNewerOccurredAtApplied": False,
                       "inboxEffectFailureRolledBack": False},
        "bootstrap": {"usesDiscoveryVersion": False,
                      "sameVersionOlderSnapshotRejected": False,
                      "fullRunVerified": False},
        "recovery": {"discoveryOutageCatchup": False,
                     "brokerOutageOutboxRetention": False, "brokerRecovery": False},
        "scheduling": {"handler": JOB_HANDLER, "registered": False,
                       "schedule": JOB_SCHEDULE, "firstNode": False,
                       "serial": False, "timeoutSeconds": 60, "retryCount": 2,
                       "enabledAfterVerification": False},
        "documentation": {"merchantOpenApi": False, "discoveryOpenApi": False,
                          "merchantKnife4j": False, "discoveryKnife4j": False,
                          "gatewayInternalDenied": False},
        "isolation": {"productUnchanged": False, "financeV9Unchanged": False,
                      "onlyGatewayPublished": False, "readOnlyRoots": False,
                      "unrelatedContainersUnchanged": False},
        "rollback": {"merchantOldShaHealthy": False, "discoveryOldShaHealthy": False,
                     "currentShaRestored": False, "databaseDowngraded": False,
                     "volumesRemoved": False},
        "cleanup": {"exactFixtureIdsOnly": True, "ownedRowsRemaining": None,
                    "outboxRowsRemaining": None, "inboxReplayGuardsRetained": None},
        "checks": [], "allPassed": False,
        "notVerified": ["custom dead-letter replay", "power loss",
                        "multi-broker failover", "TLS", "stage 21 full monolith parity",
                        "fresh empty Merchant V1 through V5 migration",
                        "synthetic duplicate and out-of-order event injection",
                        "Inbox effect-failure rollback injection", "full bootstrap cleanup run"],
    }


def verify_local_artifacts() -> None:
    for service, jar in JARS.items():
        dependencies = [ROOT / f"{name}/target/{name}-1.0.0-SNAPSHOT.jar"
                        for name in EMBEDDED[service]]
        require_embedded_dependencies(jar, dependencies)


def append_env_once(service: dict, path: str) -> None:
    """Append without replacing existing realtime/product-consumer env files."""
    before = list(service.get("env_file") or [])
    append_env(service, path)
    after = list(service.get("env_file") or [])
    if not set(before).issubset(after) or after.count(path) != 1:
        raise RuntimeError("Compose env_file merge removed or duplicated an existing capability")


def merge_verified_compose(merchant_compose: dict, discovery_compose: dict) -> dict:
    """Join the two independently verified release manifests without losing either service."""
    for compose in (merchant_compose, discovery_compose):
        if compose.get("name") != "roamly-cloud":
            raise RuntimeError("Expected the existing roamly-cloud Compose project")
    if merchant_compose.get("networks") != discovery_compose.get("networks"):
        raise RuntimeError("Verified releases use different Compose networks")
    merchant_services = merchant_compose.get("services") or {}
    discovery_services = discovery_compose.get("services") or {}
    if "merchant" not in merchant_services or "discovery" not in discovery_services:
        raise RuntimeError("Merchant and Discovery must already have verified services")
    # Merchant and Discovery can have different verified release roots.  Always take
    # the complete service entry from its own pointer instead of assuming that the
    # newest Merchant manifest already contains Discovery.
    merchant_services["discovery"] = discovery_services["discovery"]
    return merchant_compose


def configure_compose(compose: dict, images: dict[str, str], producer_env: str,
                      consumer_env: str, dead_letter_env: str,
                      executor_env: str | None = None) -> dict:
    if compose.get("name") != "roamly-cloud":
        raise RuntimeError("Expected the existing roamly-cloud Compose project")
    services = compose.get("services", {})
    if not all(name in services for name in SERVICES):
        raise RuntimeError("Merchant and Discovery must already have verified services")
    services["merchant"]["image"] = images["merchant"]
    services["merchant"]["pull_policy"] = "never"
    append_env_once(services["merchant"], producer_env)
    if executor_env: append_env_once(services["merchant"], executor_env)
    merchant_environment = services["merchant"].setdefault("environment", {})
    merchant_environment["RAY_MERCHANT_DISCOVERY_EVENTS_ENABLED"] = "true"
    services["discovery"]["image"] = images["discovery"]
    services["discovery"]["pull_policy"] = "never"
    append_env_once(services["discovery"], consumer_env)
    append_env_once(services["discovery"], dead_letter_env)
    discovery_environment = services["discovery"].setdefault("environment", {})
    # Do not disable the already verified Product consumer.
    discovery_environment["RAY_DISCOVERY_EVENTS_ENABLED"] = "true"
    discovery_environment["RAY_DISCOVERY_SHOP_EVENTS_ENABLED"] = "true"
    for name in SERVICES:
        service = services[name]
        if service.get("ports"):
            raise RuntimeError(name + " must not publish a host port")
        if service.get("read_only") is not True:
            raise RuntimeError(name + " must retain a read-only root filesystem")
    return compose


ACL_PROBE_SOURCE = r'''import java.nio.file.*;import java.util.*;
import org.apache.rocketmq.acl.common.*;import org.apache.rocketmq.client.ClientConfig;
import org.apache.rocketmq.client.consumer.*;import org.apache.rocketmq.client.producer.*;
import org.apache.rocketmq.common.message.*;import org.apache.rocketmq.remoting.protocol.body.*;
import org.apache.rocketmq.remoting.protocol.subscription.SubscriptionGroupConfig;
import org.apache.rocketmq.tools.admin.DefaultMQAdminExt;
public final class ShopAclProbe{
 static final String NS="rocketmq-nameserver:9876",B="rocketmq-broker:10911",T="roamly-domain-event",D="roamly-dead-letter";
 static Map<String,String> read(String p)throws Exception{Map<String,String>m=new HashMap<>();for(String s:Files.readAllLines(Path.of(p))){int i=s.indexOf('=');if(i<0)i=s.indexOf(':');if(i>0)m.put(s.substring(0,i).trim(),s.substring(i+1).trim());}return m;}
 static AclClientRPCHook hook(String k,String s){return new AclClientRPCHook(new SessionCredentials(k,s));}
 static <X extends ClientConfig>X cfg(X x){x.setNamesrvAddr(NS);x.setInstanceName("shop-acl-"+UUID.randomUUID());x.setVipChannelEnabled(false);return x;}
 static AclInfo acl(String user,String resource,String action){AclInfo a=new AclInfo();a.setSubject("User:"+user);AclInfo.PolicyInfo p=new AclInfo.PolicyInfo();p.setPolicyType("Custom");AclInfo.PolicyEntryInfo e=new AclInfo.PolicyEntryInfo();e.setResource(resource);e.setActions(new ArrayList<>(List.of(action)));e.setDecision("Allow");p.setEntries(new ArrayList<>(List.of(e)));a.setPolicies(new ArrayList<>(List.of(p)));return a;}
 static Set<String> entries(AclInfo a){Set<String>s=new TreeSet<>();for(var p:a.getPolicies())for(var e:p.getEntries())s.add(e.getResource()+"="+String.join(",",e.getActions()).toLowerCase()+"="+e.getDecision().toLowerCase());return s;}
 static void setup(Map<String,String>a,Map<String,String>p,Map<String,String>c,Map<String,String>d)throws Exception{DefaultMQAdminExt x=cfg(new DefaultMQAdminExt(hook(a.get("accessKey"),a.get("secretKey")),5000));x.start();try{SubscriptionGroupConfig g=new SubscriptionGroupConfig();g.setGroupName("roamly-discovery-shop");x.createAndUpdateSubscriptionGroupConfig(B,g);ensure(x,"roamly-merchant-discovery",p.get("SECRET"));ensure(x,"roamly-discovery-shop",c.get("SECRET"));ensure(x,"roamly-discovery-dead-letter",d.get("SECRET"));put(x,acl("roamly-merchant-discovery","Topic:"+T,"Pub"));AclInfo ca=acl("roamly-discovery-shop","Topic:"+T,"Sub");ca.getPolicies().get(0).getEntries().add(acl("roamly-discovery-shop","Group:roamly-discovery-shop","Sub").getPolicies().get(0).getEntries().get(0));put(x,ca);put(x,acl("roamly-discovery-dead-letter","Topic:"+D,"Pub"));}finally{x.shutdown();}}
 static void ensure(DefaultMQAdminExt x,String u,String s)throws Exception{UserInfo old=x.getUser(B,u);if(old==null)x.createUser(B,UserInfo.of(u,s,"Normal","Enable"));else if(!s.equals(old.getPassword()))throw new IllegalStateException("user drift");}
 static void put(DefaultMQAdminExt x,AclInfo a)throws Exception{AclInfo old=x.getAcl(B,a.getSubject());if(old==null)x.createAcl(B,a);else if(!entries(old).equals(entries(a)))throw new IllegalStateException("acl drift");}
 interface Run{void go()throws Exception;}static int code(Throwable t){for(Throwable x=t;x!=null;x=x.getCause()){if(x instanceof org.apache.rocketmq.client.exception.MQBrokerException b)return b.getResponseCode();if(x instanceof org.apache.rocketmq.client.exception.MQClientException c&&c.getResponseCode()==16)return 16;}return-1;}static void deny(Run r)throws Exception{try{r.go();throw new IllegalStateException("allowed");}catch(Exception e){if(code(e)!=16)throw e;}}
 static void verify(Map<String,String>p,Map<String,String>c,Map<String,String>d)throws Exception{var ph=hook("roamly-merchant-discovery",p.get("SECRET"));DefaultMQProducer w=cfg(new DefaultMQProducer("shop-probe",ph));w.start();try{if(w.send(new Message(T,"InfrastructureVerification","probe".getBytes())).getSendStatus()!=SendStatus.SEND_OK)throw new IllegalStateException("send");deny(()->w.send(new Message("roamly-realtime-event","x".getBytes())));}finally{w.shutdown();}DefaultMQPullConsumer pr=cfg(new DefaultMQPullConsumer("producer-read-denied",ph));pr.start();try{deny(()->pr.pull(new MessageQueue(T,"roamly-broker",0),"*",0,1));}finally{pr.shutdown();}var ch=hook("roamly-discovery-shop",c.get("SECRET"));DefaultMQPullConsumer ok=cfg(new DefaultMQPullConsumer("roamly-discovery-shop",ch));ok.start();try{ok.pull(new MessageQueue(T,"roamly-broker",0),"ShopDiscoveryChanged",0,1);deny(()->ok.pull(new MessageQueue("roamly-realtime-event","roamly-broker",0),"*",0,1));}finally{ok.shutdown();}DefaultMQProducer cw=cfg(new DefaultMQProducer("consumer-write-denied",ch));cw.start();try{deny(()->cw.send(new Message(T,"x".getBytes())));}finally{cw.shutdown();}DefaultMQPullConsumer cg=cfg(new DefaultMQPullConsumer("cross-group-denied",ch));cg.start();try{deny(()->cg.pull(new MessageQueue(T,"roamly-broker",0),"*",0,1));}finally{cg.shutdown();}var dh=hook("roamly-discovery-dead-letter",d.get("SECRET"));DefaultMQProducer dw=cfg(new DefaultMQProducer("discovery-dead-letter-probe",dh));dw.start();try{if(dw.send(new Message(D,"InfrastructureVerification","probe".getBytes())).getSendStatus()!=SendStatus.SEND_OK)throw new IllegalStateException("dead-letter send");deny(()->dw.send(new Message(T,"x".getBytes())));}finally{dw.shutdown();}DefaultMQPullConsumer dr=cfg(new DefaultMQPullConsumer("dead-letter-read-denied",dh));dr.start();try{deny(()->dr.pull(new MessageQueue(D,"roamly-broker",0),"*",0,1));}finally{dr.shutdown();}DefaultMQAdminExt ca=cfg(new DefaultMQAdminExt(dh,5000));ca.start();try{deny(()->ca.getAcl(B,"User:roamly-discovery-dead-letter"));}finally{ca.shutdown();}}
 public static void main(String[]v){try{Map<String,String>a=read("/run/admin.yml"),p=read("/run/producer.env"),c=read("/run/consumer.env"),d=read("/run/dead-letter.env");if("setup".equals(v[0]))setup(a,p,c,d);else verify(p,c,d);System.out.println("ROAMLY_SHOP_ACL_RESULT PASS");}catch(Exception e){System.err.println("ROAMLY_SHOP_ACL_RESULT FAIL "+e.getClass().getSimpleName());System.exit(1);}}
}'''


def create_once_role_env(sftp, name: str, content_key: str) -> str:
    secret_path = f"{SECURITY}/{name}.secret"
    env_path = f"{SECURITY}/{name}.env"
    try:
        secret = sftp.open(secret_path).read().decode().strip()
        if not re.fullmatch(r"[0-9a-f]{64}", secret):
            raise RuntimeError("Existing RocketMQ role secret has an invalid shape")
    except FileNotFoundError:
        secret = secrets.token_hex(32)
        with sftp.open(secret_path, "wx") as stream:
            sftp.chmod(secret_path, 0o600); stream.write(secret + "\n")
    expected = ("NAMESRV=rocketmq-nameserver:9876\nACCESS_KEY=" + name
                + "\nSECRET=" + secret + "\n" + content_key.replace("${SECRET}", secret))
    try:
        existing = sftp.open(env_path).read().decode()
        if existing != expected:
            raise RuntimeError("Existing RocketMQ role env differs; refusing overwrite")
    except FileNotFoundError:
        with sftp.open(env_path, "wx") as stream:
            sftp.chmod(env_path, 0o444); stream.write(expected)
    if sftp.stat(env_path).st_mode & 0o777 != 0o444:
        raise RuntimeError("RocketMQ role env must remain 0444 inside the 0700 directory")
    return env_path


def ensure_acl(ssh, release: str, broker_image: str) -> tuple[str, str, str]:
    with ssh.open_sftp() as sftp:
        if sftp.stat(SECURITY).st_mode & 0o077:
            raise RuntimeError("RocketMQ security directory must remain 0700")
        producer = create_once_role_env(sftp, PRODUCER,
            "RAY_MERCHANT_DISCOVERY_ROCKETMQ_NAMESRV_ADDR=rocketmq-nameserver:9876\n"
            "RAY_MERCHANT_DISCOVERY_ROCKETMQ_ACCESS_KEY=" + PRODUCER + "\n"
            "RAY_MERCHANT_DISCOVERY_ROCKETMQ_SECRET_KEY=${SECRET}\n")
        consumer = create_once_role_env(sftp, CONSUMER,
            "RAY_DISCOVERY_SHOP_ROCKETMQ_NAMESRV_ADDR=rocketmq-nameserver:9876\n"
            "RAY_DISCOVERY_SHOP_ROCKETMQ_ACCESS_KEY=" + CONSUMER + "\n"
            "RAY_DISCOVERY_SHOP_ROCKETMQ_SECRET_KEY=${SECRET}\n")
        dead_letter = create_once_role_env(sftp, DEAD_LETTER_PRODUCER,
            "RAY_DISCOVERY_DEAD_LETTER_ROCKETMQ_NAMESRV_ADDR=rocketmq-nameserver:9876\n"
            "RAY_DISCOVERY_DEAD_LETTER_ROCKETMQ_ACCESS_KEY=" + DEAD_LETTER_PRODUCER + "\n"
            "RAY_DISCOVERY_DEAD_LETTER_ROCKETMQ_SECRET_KEY=${SECRET}\n")
        with sftp.open(release + "/ShopAclProbe.java", "w") as stream:
            stream.write(ACL_PROBE_SOURCE)
    mounts = (f"--mount type=bind,source={release}/ShopAclProbe.java,target=/work/ShopAclProbe.java,readonly "
              f"--mount type=bind,source={SECURITY}/tools.yml,target=/run/admin.yml,readonly "
              f"--mount type=bind,source={producer},target=/run/producer.env,readonly "
              f"--mount type=bind,source={consumer},target=/run/consumer.env,readonly ")
    mounts += (f"--mount type=bind,source={dead_letter},"
               "target=/run/dead-letter.env,readonly ")
    prefix = ("docker run --rm --network roamly-cloud_default --memory 384m --read-only "
              "--cap-drop ALL --security-opt no-new-privileges:true --tmpfs /tmp:rw,noexec,nosuid,size=64m "
              f"--entrypoint sh {mounts}{shlex.quote(broker_image)} -c ")
    java = "'mkdir -p /tmp/classes && javac -cp \"/opt/rocketmq/lib/*\" -d /tmp/classes /work/ShopAclProbe.java && java -cp \"/tmp/classes:/opt/rocketmq/lib/*\" ShopAclProbe "
    for mode in ("setup", "verify"):
        if "ROAMLY_SHOP_ACL_RESULT PASS" not in quiet(ssh, prefix + java + mode + "'"):
            raise RuntimeError("Shop event ACL gate failed")
    return producer, consumer, dead_letter


def open_databases(ssh):
    env = read_core_env(ssh)
    tunnel = forward(ssh, shared.container_network_ip(ssh, "roamly-cloud-mysql-1"), 3306)
    port = tunnel.__enter__()
    databases = {name: pymysql.connect(host="127.0.0.1", port=port, autocommit=True,
        user="roamly_" + name, password=env[name.upper() + "_DB_PASSWORD"],
        database="roamly_" + name, charset="utf8mb4")
        for name in ("merchant", "discovery", "identity", "trade", "platform")}
    return tunnel, databases


def read_core_env(ssh) -> dict[str, str]:
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + "/core/.env") as stream:
        return dict(line.split("=", 1) for line in stream.read().decode().splitlines()
                    if "=" in line and not line.startswith("#"))


def flyway_history(database) -> list[str]:
    with database.cursor() as cursor:
        cursor.execute("SELECT version FROM flyway_schema_history WHERE success=1 ORDER BY installed_rank")
        return [str(row[0]) for row in cursor.fetchall()]


def verify_migrations(merchant, discovery, before: list[tuple[int, int, object]]) -> dict:
    if flyway_history(merchant) != [str(value) for value in range(1, 6)]:
        raise AssertionError("Merchant Flyway history is not exact V1 through V5")
    if flyway_history(discovery) != [str(value) for value in range(1, 5)]:
        raise AssertionError("Discovery Flyway history is not exact V1 through V4")
    with merchant.cursor() as cursor:
        for shop_id, version, update_time in before:
            cursor.execute("SELECT discovery_version,update_time FROM shop WHERE id=%s", (shop_id,))
            row = cursor.fetchone()
            if row is None or row != (version, update_time):
                raise AssertionError("V5 backfill changed version/update_time or missed discovery_version")
    return {"merchant": ["1", "2", "3", "4", "5"],
            "discovery": ["1", "2", "3", "4"]}


def disposable_flyway_history(root, database_name: str) -> tuple[tuple[str, int], ...]:
    """Treat a not-yet-created history table as an empty startup state."""
    try:
        with root.cursor() as cursor:
            cursor.execute(
                f"SELECT version,success FROM `{database_name}`.flyway_schema_history "
                "ORDER BY installed_rank")
            return tuple((str(version), int(success)) for version, success in cursor.fetchall())
    except pymysql.err.ProgrammingError as error:
        if error.args and error.args[0] == 1146:
            return ()
        raise


def verify_empty_merchant_migration(ssh, image: str, release: str, suffix: str) -> dict:
    """Run the packaged Merchant image against one exact disposable schema."""
    if not re.fullmatch(r"[a-f0-9]{12}", suffix):
        raise RuntimeError("Unsafe disposable migration suffix")
    database_name = "roamly_merchant_check_" + suffix
    user_name = "merchant_check_" + suffix
    container = "roamly-merchant-migration-" + suffix
    env_path = release + "/merchant-empty-migration.env"
    password = secrets.token_urlsafe(32)
    values = read_core_env(ssh)
    tunnel = forward(ssh, shared.container_network_ip(ssh, "roamly-cloud-mysql-1"), 3306)
    port = tunnel.__enter__()
    root = pymysql.connect(host="127.0.0.1", port=port, autocommit=True, user="root",
                           password=values["MYSQL_ROOT_PASSWORD"], charset="utf8mb4")
    created_database = created_user = False
    primary = None
    try:
        with root.cursor() as cursor:
            cursor.execute(f"CREATE DATABASE `{database_name}` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci")
            created_database = True
            cursor.execute("CREATE USER %s@%s IDENTIFIED BY %s", (user_name, "%", password))
            created_user = True
            cursor.execute(f"GRANT ALL PRIVILEGES ON `{database_name}`.* TO %s@%s", (user_name, "%"))
        # Copy the reviewed running environment without exposing it, then replace only
        # the disposable database and background-capability settings.
        raw = private_remote_output(
            ssh, "docker inspect roamly-cloud-merchant-1 --format '{{range .Config.Env}}{{println .}}{{end}}'")
        overrides = {
            "SPRING_DATASOURCE_URL": f"jdbc:mysql://mysql:3306/{database_name}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=UTF-8",
            "SPRING_DATASOURCE_USERNAME": user_name,
            "SPRING_DATASOURCE_PASSWORD": password,
            "XXL_JOB_ENABLED": "false",
            "RAY_REALTIME_TRANSPORT": "disabled",
            "RAY_MERCHANT_DISCOVERY_EVENTS_ENABLED": "false",
        }
        environment = {}
        for line in raw.splitlines():
            if "=" in line:
                key, value = line.split("=", 1)
                environment[key] = value
        environment.update(overrides)
        with ssh.open_sftp() as sftp, sftp.open(env_path, "w") as stream:
            sftp.chmod(env_path, 0o600)
            stream.write("".join(f"{key}={value}\n" for key, value in environment.items()))
        quiet(ssh, f"docker run -d --name {container} --network roamly-cloud_default --read-only "
              f"--cap-drop ALL --security-opt no-new-privileges:true --memory 768m "
              f"--tmpfs /tmp:rw,noexec,nosuid,size=128m --env-file {env_path} {image}")

        def history():
            return disposable_flyway_history(root, database_name)
        versions = wait_until("empty Merchant V1 through V5 migration", history,
                              lambda rows: rows == tuple((str(value), 1) for value in range(1, 6)), 150)
        state = quiet(ssh, f"docker inspect {container} --format '{{{{.State.Running}}}}|{{{{.State.ExitCode}}}}'")
        if not state.startswith("true|"):
            raise AssertionError("Disposable Merchant application exited after Flyway migration")
        with root.cursor() as cursor:
            cursor.execute("SELECT table_name FROM information_schema.tables WHERE table_schema='roamly_merchant' ORDER BY table_name")
            formal_tables = tuple(row[0] for row in cursor.fetchall())
            cursor.execute("SELECT table_name FROM information_schema.tables WHERE table_schema=%s ORDER BY table_name",
                           (database_name,))
            disposable_tables = tuple(row[0] for row in cursor.fetchall())
        if disposable_tables != formal_tables:
            raise AssertionError("Disposable and upgraded Merchant table sets differ")
        return {"versions": [version for version, _ in versions], "tables": len(disposable_tables),
                "disposableDatabaseDropped": True, "disposableAccountDropped": True,
                "disposableContainerRemoved": True}
    except BaseException as error:
        primary = error
        raise
    finally:
        failures = []
        for command in (f"docker stop {container}", f"docker rm {container}"):
            try: quiet(ssh, command, 90)
            except Exception as error: failures.append(error)
        try:
            with ssh.open_sftp() as sftp: sftp.remove(env_path)
        except Exception as error: failures.append(error)
        for owned, sql, args in (
                (created_database, f"DROP DATABASE `{database_name}`", None),
                (created_user, "DROP USER %s@%s", (user_name, "%"))):
            if not owned: continue
            try:
                with root.cursor() as cursor: cursor.execute(sql, args)
            except Exception as error: failures.append(error)
        root.close()
        tunnel.__exit__(None, None, None)
        if failures and primary is None:
            raise RuntimeError("Disposable Merchant migration cleanup failed") from failures[0]


def ensure_discovery_job(ssh) -> tuple[str, int, bool]:
    """Create or validate the reviewed XXL definition and return its old enabled state."""
    _, _, values = ensure_xxl_job_env(ssh)
    executor_env = REMOTE_ROOT + "/xxl-job/merchant-executor.env"
    with ssh.open_sftp() as sftp:
        ensure_file(sftp, executor_env, (
            "XXL_JOB_ENABLED=true\n"
            "XXL_JOB_ADMIN_ADDRESSES=http://xxl-job-admin:8080/xxl-job-admin\n"
            "XXL_JOB_ACCESS_TOKEN=" + values["XXL_JOB_ACCESS_TOKEN"] + "\n"
            "XXL_JOB_EXECUTOR_ADDRESS=http://merchant:9997\n"
            "XXL_JOB_EXECUTOR_PORT=9997\n"))
    with forward(ssh, shared.container_network_ip(ssh, "roamly-cloud-mysql-1"), 3306) as port:
        with pymysql.connect(host="127.0.0.1", port=port, autocommit=True,
                user="roamly_xxl_job", password=values["XXL_JOB_DB_PASSWORD"],
                database="roamly_xxl_job") as database:
            with database.cursor() as cursor:
                cursor.execute("SELECT id FROM xxl_job_group WHERE app_name='roamly-merchant'")
                group = cursor.fetchone()
                if group is None: raise RuntimeError("Verified Merchant XXL executor group is absent")
                cursor.execute("""INSERT INTO xxl_job_info(job_group,job_desc,add_time,update_time,author,
                  alarm_email,schedule_type,schedule_conf,misfire_strategy,executor_route_strategy,
                  executor_handler,executor_param,executor_block_strategy,executor_timeout,
                  executor_fail_retry_count,glue_type,glue_source,glue_remark,glue_updatetime,
                  child_jobid,trigger_status,trigger_last_time,trigger_next_time)
                  SELECT %s,'商户门店发现Outbox投递',NOW(),NOW(),'roamly','','CRON',%s,'DO_NOTHING',
                  'FIRST',%s,'','SERIAL_EXECUTION',60,2,'BEAN','','初始化',NOW(),'',0,0,0
                  WHERE NOT EXISTS(SELECT 1 FROM xxl_job_info WHERE executor_handler=%s)""",
                  (group[0], JOB_SCHEDULE, JOB_HANDLER, JOB_HANDLER))
                cursor.execute("""SELECT id,job_group,schedule_type,schedule_conf,
                  executor_route_strategy,executor_block_strategy,executor_timeout,
                  executor_fail_retry_count,trigger_status FROM xxl_job_info
                  WHERE executor_handler=%s""", (JOB_HANDLER,))
                job = cursor.fetchone()
    expected = (group[0], "CRON", JOB_SCHEDULE, "FIRST", "SERIAL_EXECUTION", 60, 2)
    if job is None or job[1:8] != expected or job[8] not in (0, 1):
        raise RuntimeError("Merchant Discovery XXL definition differs from the reviewed contract")
    return executor_env, job[0], bool(job[8])


def set_job_enabled(ssh, job_id: int, enabled: bool) -> None:
    _, _, values = ensure_xxl_job_env(ssh)
    with forward(ssh, shared.container_network_ip(ssh, "roamly-cloud-mysql-1"), 3306) as port:
        with pymysql.connect(host="127.0.0.1", port=port, autocommit=True,
                user="roamly_xxl_job", password=values["XXL_JOB_DB_PASSWORD"],
                database="roamly_xxl_job") as database:
            with database.cursor() as cursor:
                cursor.execute("UPDATE xxl_job_info SET trigger_status=%s,update_time=NOW() WHERE id=%s",
                               (1 if enabled else 0, job_id))
                cursor.execute("UPDATE xxl_job_info SET trigger_next_time=%s WHERE id=%s",
                               (int(time.time() * 1000) + 1000 if enabled else 0, job_id))
                if cursor.rowcount != 1: raise RuntimeError("XXL job state update did not affect one row")


def wait_until(label: str, supplier, expected, timeout=90):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        value = supplier()
        if expected(value): return value
        time.sleep(1)
    raise AssertionError(label + " timed out")


def gateway_request(method: str, path: str, body=None, token=None, expected=200, headers=None):
    request_headers = {"Content-Type": "application/json", **(headers or {})}
    if token: request_headers["Authorization"] = "Bearer " + token
    value = urllib.request.Request(f"http://{HOST}:18080/api" + path,
        data=None if body is None else json.dumps(body, ensure_ascii=False).encode(),
        headers=request_headers, method=method)
    try: response = urllib.request.urlopen(value, timeout=30)
    except urllib.error.HTTPError as error: response = error
    with response:
        raw = response.read()
        if response.status != expected:
            code = json.loads(raw).get("code") if raw else None
            raise AssertionError(f"{method} {path}: expected {expected}, got {response.status}; code={code}")
        return json.loads(raw) if raw else None


def scalar(database, sql: str, args=()):
    with database.cursor() as cursor:
        cursor.execute(sql, args); row = cursor.fetchone()
        return None if row is None else row[0]


def one(database, sql: str, args=()):
    """Return one complete row so multi-column runtime assertions stay exact."""
    with database.cursor() as cursor:
        cursor.execute(sql, args)
        return cursor.fetchone()


def wait_projection(databases, shop_id: int, version: int, status: str | None = None):
    def current():
        with databases["discovery"].cursor() as cursor:
            cursor.execute("SELECT aggregate_version,status FROM shop_discovery_projection WHERE shop_id=%s",
                           (shop_id,)); return cursor.fetchone()
    return wait_until("shop projection", current,
        lambda row: row is not None and row[0] == version and (status is None or row[1] == status), 120)


def latest_outbox(databases, shop_id: int):
    with databases["merchant"].cursor() as cursor:
        cursor.execute("""SELECT event_id,aggregate_version,delivery_state,attempts,lease_token,lease_until,payload
          FROM event_outbox WHERE producer_service='roamly-merchant' AND event_type=%s
          AND aggregate_id=%s
          ORDER BY aggregate_version DESC,created_at DESC,event_id DESC LIMIT 1""",
          (EVENT_TYPE, str(shop_id)))
        return cursor.fetchone()


def insert_synthetic_shop_event(database, shop_id: int, event_id: str, version: int,
                                name: str, occurred_at: datetime, trace_id: str) -> None:
    """Insert an owned committed envelope through the real Merchant Outbox publisher."""
    with database.cursor() as cursor:
        cursor.execute("""SELECT topic,payload FROM event_outbox
            WHERE producer_service='roamly-merchant' AND event_type=%s AND aggregate_id=%s
            ORDER BY aggregate_version DESC,created_at DESC,event_id DESC LIMIT 1""",
            (EVENT_TYPE, str(shop_id)))
        row = cursor.fetchone()
        if row is None:
            raise AssertionError("Synthetic shop event requires an owned authority snapshot")
        payload = row[1]
        if isinstance(payload, (bytes, bytearray)):
            payload = payload.decode()
        if isinstance(payload, str):
            payload = json.loads(payload)
        payload.update(name=name, aggregateVersion=version,
                       occurredAt=occurred_at.replace(tzinfo=None).isoformat())
        cursor.execute("""INSERT INTO event_outbox(event_id,event_type,aggregate_type,aggregate_id,
            aggregate_version,occurred_at,trace_id,producer_service,topic,payload,global_outcome,
            delivery_state,attempts,available_at) VALUES(%s,%s,'Shop',%s,%s,%s,%s,
            'roamly-merchant',%s,%s,'COMMITTED','PENDING',0,NOW(6))""",
            (event_id, EVENT_TYPE, str(shop_id), version, occurred_at.replace(tzinfo=None),
             trace_id, row[0], json.dumps(payload, ensure_ascii=False, separators=(",", ":"))))


def verify_full_snapshot(databases, shop_id: int, outbox) -> None:
    payload = outbox[6]
    if isinstance(payload, (bytes, bytearray)): payload = payload.decode()
    if isinstance(payload, str): payload = json.loads(payload)
    with databases["discovery"].cursor() as cursor:
        cursor.execute("""SELECT shop_id,name,type_id,category_id,category_name,type_name,city_code,
          district_code,images,area,address,longitude,latitude,avg_price,sold,comments,score,
          open_hours,status,aggregate_version,occurred_at FROM shop_discovery_projection WHERE shop_id=%s""",
          (shop_id,))
        projection = cursor.fetchone()
    keys = ("shopId", "name", "typeId", "categoryId", "categoryName", "typeName", "cityCode",
            "districtCode", "images", "area", "address", "longitude", "latitude", "avgPrice",
            "sold", "comments", "score", "openHours", "status", "aggregateVersion")
    if projection is None or tuple(payload.get(key) for key in keys) != projection[:20]:
        raise AssertionError("Shop projection does not equal the complete committed event snapshot")
    if projection[20] != datetime.fromisoformat(payload["occurredAt"]):
        raise AssertionError("Shop projection occurredAt differs from the committed event snapshot")


def wait_event(databases, shop_id: int, version: int):
    def state():
        row = latest_outbox(databases, shop_id)
        if row is None: return None
        inbox = scalar(databases["discovery"],
            "SELECT COUNT(*) FROM event_consumption WHERE consumer_name=%s AND event_id=%s",
            (CONSUMER, row[0]))
        return row, inbox
    value = wait_until("shop event", state,
        lambda value: value is not None and value[0][1] == version
        and value[0][2] == "CONFIRMED" and value[1] == 1, 120)
    verify_full_snapshot(databases, shop_id, value[0])
    return value


def verify_business_flows(ssh, databases, nonce: str) -> dict:
    """Run exact owned Gateway creation, governance and review mutations."""
    password_hash = "$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO"
    # admin_user.username is varchar(32); retain the full 64-bit nonce while
    # keeping a readable fixture prefix.
    username = "disc-review-" + nonce
    merchant_phone = "139" + str(int(nonce[:8], 16) % 100_000_000).zfill(8)
    user_phone = "138" + str(int(nonce[8:16], 16) % 100_000_000).zfill(8)
    owned = {"admin": None, "adminToken": None, "account": None, "application": None,
             "media": None, "shop": None, "user": None, "userToken": None,
             "voucher": None, "reviews": [], "events": [], "syntheticEvents": []}
    hours = json.dumps([{"dayOfWeek": day, "closed": False,
                         "periods": [{"open": "09:00", "close": "21:00"}]}
                        for day in ("MONDAY","TUESDAY","WEDNESDAY","THURSDAY","FRIDAY","SATURDAY","SUNDAY")],
                       separators=(",", ":"))
    try:
        with databases["identity"].cursor() as cursor:
            cursor.execute("""INSERT INTO admin_user(username,password_hash,display_name,role,status,
              force_password_change,version) VALUES(%s,%s,'发现验收审核员','MERCHANT_REVIEWER','ACTIVE',0,0)""",
              (username, password_hash)); owned["admin"] = cursor.lastrowid
            cursor.execute("INSERT INTO user(phone,password_hash,nick_name,icon) VALUES(%s,%s,%s,'')",
              (user_phone, password_hash, ("发现验收" + nonce)[:16])); owned["user"] = cursor.lastrowid
        with databases["merchant"].cursor() as cursor:
            cursor.execute("""INSERT INTO merchant_account(phone,password_hash,nickname,role,status,version)
              VALUES(%s,%s,'发现验收商户','VISITOR','PENDING',1)""", (merchant_phone, password_hash))
            owned["account"] = cursor.lastrowid
            cursor.execute("""INSERT INTO merchant_application(merchant_account_id,status,shop_name,
              license_number,legal_representative,contact_name,contact_phone,shop_type_id,city_code,
              district,address,longitude,latitude,business_hours_json,license_media_id,
              gallery_media_ids_json,settlement_account_name,settlement_bank_name,
              settlement_account_suffix,submission_idempotency_key,submitted_at,version)
              VALUES(%s,'PENDING',%s,'91330100DISCOVERY','验收法人','验收联系人',%s,106,'330100',
              '西湖区','发现验收地址',120.1,30.2,%s,1,'[]','验收户名','验收银行','1234',%s,NOW(),1)""",
              (owned["account"], "发现验收门店" + nonce, merchant_phone, hours, "submit-" + nonce))
            owned["application"] = cursor.lastrowid
            # Point the application to the exact owned media row after its ID is known.
        with databases["platform"].cursor() as cursor:
            cursor.execute("""INSERT INTO business_media_asset(uploader_merchant_account_id,purpose,status,
              bucket_name,object_key,original_filename,mime_type,byte_size,width,height,owner_type,
              owner_id,sort_order,bound_at) VALUES(%s,'LICENSE','BOUND','roamly-private',%s,
              'license.png','image/png',1,1,1,'MERCHANT_APPLICATION',%s,0,NOW())""",
              (owned["account"], "acceptance/" + nonce, owned["application"]))
            owned["media"] = cursor.lastrowid
        with databases["merchant"].cursor() as cursor:
            cursor.execute("UPDATE merchant_application SET license_media_id=%s WHERE id=%s",
                           (owned["media"], owned["application"]))
        admin = gateway_request("POST", "/v1/admin/auth/login",
            {"username": username, "password": "Roamly123"})["data"]["token"]
        owned["adminToken"] = admin
        approved = gateway_request("POST", f"/v1/admin/merchant-applications/{owned['application']}/approval",
            {"version": 1}, admin, headers={"Idempotency-Key": "discover-approve-" + nonce})["data"]
        owned["shop"] = int(approved["shop"]["id"])
        wait_event(databases, owned["shop"], 1); wait_projection(databases, owned["shop"], 1, "ACTIVE")
        creation_event = latest_outbox(databases, owned["shop"])[0]; owned["events"].append(creation_event)

        suspended = gateway_request("POST", f"/v1/admin/shops/{owned['shop']}/suspension",
            {"version": 0, "reason": "发现验收停用"}, admin,
            headers={"Idempotency-Key": "discover-suspend-" + nonce})["data"]
        if suspended["status"] != "SUSPENDED": raise AssertionError("suspension result changed")
        wait_event(databases, owned["shop"], 2); wait_projection(databases, owned["shop"], 2, "SUSPENDED")
        event_count = scalar(databases["merchant"],
            "SELECT COUNT(*) FROM event_outbox WHERE event_type=%s AND aggregate_id=%s",
            (EVENT_TYPE, str(owned["shop"])))
        gateway_request("POST", f"/v1/admin/shops/{owned['shop']}/suspension",
            {"version": 0, "reason": "发现验收停用"}, admin,
            headers={"Idempotency-Key": "discover-suspend-" + nonce})
        if scalar(databases["merchant"],
            "SELECT COUNT(*) FROM event_outbox WHERE event_type=%s AND aggregate_id=%s",
            (EVENT_TYPE, str(owned["shop"]))) != event_count:
            raise AssertionError("governance replay duplicated discovery event")
        gateway_request("POST", f"/v1/admin/shops/{owned['shop']}/activation",
            {"version": 1, "reason": "发现验收恢复"}, admin,
            headers={"Idempotency-Key": "discover-activate-" + nonce})
        wait_event(databases, owned["shop"], 3); wait_projection(databases, owned["shop"], 3, "ACTIVE")

        with databases["trade"].cursor() as cursor:
            cursor.execute("""INSERT INTO user_voucher(user_id,order_id,sequence_no,product_id,shop_id,
              voucher_code,total_use_count,remaining_use_count,status,use_time)
              VALUES(%s,%s,1,3001,%s,%s,1,0,'USED',NOW())""",
              (owned["user"], 8_900_000_000 + int(nonce[:6], 16), owned["shop"], "DISC-" + nonce))
            owned["voucher"] = cursor.lastrowid
        user_token = gateway_request("POST", "/v1/auth/password-sessions",
            {"phone": user_phone, "password": "Roamly123"})["data"]["accessToken"]
        owned["userToken"] = user_token
        created = gateway_request("POST", f"/v1/shops/{owned['shop']}/reviews",
            {"score": 5, "content": "发现验收创建", "mediaIds": []}, user_token, 201)["data"]
        owned["reviews"].append(int(created["id"]))
        wait_event(databases, owned["shop"], 4); wait_projection(databases, owned["shop"], 4)

        # Discovery outage: business commits and Broker confirms; restart catches up once.
        quiet(ssh, "docker stop roamly-cloud-discovery-1")
        gateway_request("PUT", f"/v1/shops/{owned['shop']}/reviews/me",
            {"score": 4, "content": "发现验收离线追平", "mediaIds": []}, user_token)
        row = wait_until("merchant event during discovery outage",
            lambda: latest_outbox(databases, owned["shop"]),
            lambda value: value is not None and value[1] == 5 and value[2] == "CONFIRMED", 120)
        if scalar(databases["discovery"],
            "SELECT COUNT(*) FROM event_consumption WHERE consumer_name=%s AND event_id=%s",
            (CONSUMER, row[0])) != 0: raise AssertionError("stopped consumer processed event")
        quiet(ssh, "docker start roamly-cloud-discovery-1"); shared.wait_services(ssh, ("discovery",))
        wait_event(databases, owned["shop"], 5); wait_projection(databases, owned["shop"], 5)

        # Broker outage: local merchant fact stays committed, original eventId is retried.
        quiet(ssh, "docker stop roamly-cloud-rocketmq-broker-1")
        gateway_request("PUT", f"/v1/shops/{owned['shop']}/reviews/me",
            {"score": 3, "content": "发现验收Broker恢复", "mediaIds": []}, user_token)
        failed = wait_until("outbox retained while broker stopped",
            lambda: latest_outbox(databases, owned["shop"]),
            lambda value: value is not None and value[1] == 6 and value[2] == "SENT"
            and value[3] > 0 and value[4] is None and value[5] is None, 120)
        quiet(ssh, "docker start roamly-cloud-rocketmq-broker-1")
        shared.wait_services(ssh, ("merchant", "discovery"))
        wait_event(databases, owned["shop"], 6); wait_projection(databases, owned["shop"], 6)
        if latest_outbox(databases, owned["shop"])[0] != failed[0]:
            raise AssertionError("broker recovery changed eventId")
        gateway_request("DELETE", f"/v1/shops/{owned['shop']}/reviews/me",
                        token=user_token, expected=204)
        wait_event(databases, owned["shop"], 7); wait_projection(databases, owned["shop"], 7)
        business = latest_outbox(databases, owned["shop"])
        before = one(databases["discovery"], """SELECT name,aggregate_version,occurred_at,projected_at
            FROM shop_discovery_projection WHERE shop_id=%s""", (owned["shop"],))

        # Requeue the exact real eventId; Inbox must acknowledge it without a second effect.
        with databases["merchant"].cursor() as cursor:
            cursor.execute("""UPDATE event_outbox SET delivery_state='PENDING',confirmed_at=NULL,
                lease_token=NULL,lease_until=NULL,available_at=NOW(6) WHERE event_id=%s
                AND delivery_state='CONFIRMED'""", (business[0],))
            if cursor.rowcount != 1:
                raise AssertionError("Exact shop event could not be requeued")
        wait_until("duplicate shop event confirmation", lambda: one(databases["merchant"],
            "SELECT delivery_state,attempts FROM event_outbox WHERE event_id=%s", (business[0],)),
            lambda row: row is not None and row[0] == "CONFIRMED" and row[1] >= 2, 120)
        if one(databases["discovery"], """SELECT
            (SELECT COUNT(*) FROM event_consumption WHERE consumer_name=%s AND event_id=%s),
            (SELECT name FROM shop_discovery_projection WHERE shop_id=%s),
            (SELECT aggregate_version FROM shop_discovery_projection WHERE shop_id=%s),
            (SELECT occurred_at FROM shop_discovery_projection WHERE shop_id=%s),
            (SELECT projected_at FROM shop_discovery_projection WHERE shop_id=%s)""",
            (CONSUMER, business[0], owned["shop"], owned["shop"], owned["shop"],
             owned["shop"])) != (1, before[0], before[1], before[2], before[3]):
            raise AssertionError("Duplicate shop event changed its durable effect")

        projected_at = before[2].replace(tzinfo=timezone.utc)
        synthetic = []
        stale = str(uuid.uuid4()); synthetic.append(stale)
        insert_synthetic_shop_event(databases["merchant"], owned["shop"], stale, 6,
                                    "旧版本不得覆盖", projected_at + timedelta(minutes=3), nonce)
        older = str(uuid.uuid4()); synthetic.append(older)
        insert_synthetic_shop_event(databases["merchant"], owned["shop"], older, 7,
                                    "同版本旧时间不得覆盖",
                                    projected_at - timedelta(microseconds=1), nonce)
        for event_id in (stale, older):
            wait_until("synthetic shop fence", lambda value=event_id: one(databases["discovery"],
                "SELECT COUNT(*) FROM event_consumption WHERE consumer_name=%s AND event_id=%s",
                (CONSUMER, value)), lambda row: row == (1,), 120)
        if one(databases["discovery"],
               "SELECT name,aggregate_version FROM shop_discovery_projection WHERE shop_id=%s",
               (owned["shop"],)) != (before[0], 7):
            raise AssertionError("Old shop version/time event overwrote projection")

        newer = str(uuid.uuid4()); synthetic.append(newer)
        newer_name = "同版本新时间-" + nonce
        insert_synthetic_shop_event(databases["merchant"], owned["shop"], newer, 7,
                                    newer_name, projected_at + timedelta(microseconds=1), nonce)
        wait_until("same-version newer shop event", lambda: one(databases["discovery"],
            "SELECT name,aggregate_version FROM shop_discovery_projection WHERE shop_id=%s",
            (owned["shop"],)), lambda row: row == (newer_name, 7), 120)

        # A valid envelope with an overlong DB effect must roll back Inbox and projection together.
        failed = str(uuid.uuid4()); synthetic.append(failed)
        failure_log_start = datetime.now(timezone.utc).isoformat()
        insert_synthetic_shop_event(databases["merchant"], owned["shop"], failed, 8,
                                    "失" * 129, projected_at + timedelta(microseconds=2), nonce)
        wait_until("shop effect-failure accepted by Broker", lambda: one(databases["merchant"],
            "SELECT delivery_state FROM event_outbox WHERE event_id=%s", (failed,)),
            lambda row: row == ("CONFIRMED",), 120)
        time.sleep(8)
        if one(databases["discovery"], """SELECT
            (SELECT COUNT(*) FROM event_consumption WHERE consumer_name=%s AND event_id=%s),
            (SELECT name FROM shop_discovery_projection WHERE shop_id=%s),
            (SELECT aggregate_version FROM shop_discovery_projection WHERE shop_id=%s)""",
            (CONSUMER, failed, owned["shop"], owned["shop"])) != (0, newer_name, 7):
            raise AssertionError("Shop Inbox/effect transaction did not roll back together")
        failure_logs = quiet(ssh, "docker logs --since " + shlex.quote(failure_log_start)
                             + " --tail 300 roamly-cloud-discovery-1 2>&1")
        if "[发现门店投影]" not in failure_logs or "消息处理失败" not in failure_logs:
            raise AssertionError("Shop effect failure was not observed by the consumer")
        with databases["discovery"].cursor() as cursor:
            cursor.execute("""INSERT INTO event_consumption
                (consumer_name,event_id,aggregate_type,aggregate_id,aggregate_version)
                VALUES(%s,%s,'Shop',%s,8)""", (CONSUMER, failed, str(owned["shop"])))
        time.sleep(8)
        if one(databases["discovery"],
               "SELECT name,aggregate_version FROM shop_discovery_projection WHERE shop_id=%s",
               (owned["shop"],)) != (newer_name, 7):
            raise AssertionError("Shop poison replay guard allowed a projection effect")
        owned["syntheticEvents"].extend(synthetic)
        return {"shopId": owned["shop"], "finalVersion": 7,
                "creation": True, "governance": True, "reviewCreate": True,
                "reviewUpdate": True, "reviewDelete": True,
                "discoveryOutageCatchup": True, "brokerOutageRetention": True,
                "brokerRecovery": True, "sameEventIdAfterRecovery": True,
                "noOpDoesNotIncrement": True, "duplicateEventIdDeduplicated": True,
                "staleVersionRejected": True, "sameVersionOlderOccurredAtRejected": True,
                "sameVersionNewerOccurredAtApplied": True,
                "inboxEffectFailureRolledBack": True, "owned": owned}
    except BaseException as failure:
        failure.ownedFixtures = owned
        raise


def cleanup_business_flows(databases, result: dict | None) -> dict:
    if not result: return {"ownedRowsRemaining": 0, "outboxRowsRemaining": 0}
    owned = result.get("owned", result)
    if owned.get("userToken"):
        with contextlib.suppress(Exception):
            gateway_request("DELETE", "/v1/auth/session", token=owned["userToken"], expected=204)
    if owned.get("adminToken"):
        with contextlib.suppress(Exception):
            gateway_request("POST", "/v1/admin/auth/logout", token=owned["adminToken"], expected=204)
    shop_id = owned["shop"]
    if shop_id is None:
        with databases["merchant"].cursor() as cursor:
            if owned["application"]: cursor.execute("DELETE FROM merchant_application WHERE id=%s", (owned["application"],))
            if owned["account"]: cursor.execute("DELETE FROM merchant_account WHERE id=%s", (owned["account"],))
        with databases["identity"].cursor() as cursor:
            if owned["user"]: cursor.execute("DELETE FROM user WHERE id=%s", (owned["user"],))
            if owned["admin"]: cursor.execute("DELETE FROM admin_user WHERE id=%s", (owned["admin"],))
        with databases["platform"].cursor() as cursor:
            if owned["media"]: cursor.execute("DELETE FROM business_media_asset WHERE id=%s", (owned["media"],))
        return {"ownedRowsRemaining": 0, "outboxRowsRemaining": 0}
    with databases["merchant"].cursor() as cursor:
        aggregate_ids = [str(value) for value in [shop_id, owned["application"], *owned["reviews"]]
                         if value is not None]
        cursor.execute("SELECT event_id FROM event_outbox WHERE producer_service='roamly-merchant' "
                       "AND aggregate_id IN (" + ",".join(["%s"] * len(aggregate_ids)) + ")",
                       tuple(aggregate_ids))
        event_ids = [row[0] for row in cursor.fetchall()]
        if owned["reviews"]:
            cursor.execute("DELETE FROM shop_review_media WHERE review_id IN (" +
                           ",".join(["%s"] * len(owned["reviews"])) + ")", tuple(owned["reviews"]))
            cursor.execute("DELETE FROM shop_review WHERE id IN (" +
                           ",".join(["%s"] * len(owned["reviews"])) + ")", tuple(owned["reviews"]))
        if event_ids:
            cursor.execute("DELETE FROM command_deduplication WHERE idempotency_key IN (" +
                           ",".join(["%s"] * len(event_ids)) + ")", tuple(event_ids))
            cursor.execute("DELETE FROM event_outbox WHERE event_id IN (" +
                           ",".join(["%s"] * len(event_ids)) + ")", tuple(event_ids))
        if owned["application"]: cursor.execute("DELETE FROM merchant_application WHERE id=%s", (owned["application"],))
        if owned["account"]: cursor.execute("DELETE FROM merchant_account WHERE id=%s", (owned["account"],))
        cursor.execute("DELETE FROM shop WHERE id=%s", (shop_id,))
    with databases["discovery"].cursor() as cursor:
        cursor.execute("DELETE FROM shop_discovery_projection WHERE shop_id=%s", (shop_id,))
    with databases["trade"].cursor() as cursor:
        if owned["voucher"]: cursor.execute("DELETE FROM user_voucher WHERE id=%s", (owned["voucher"],))
    with databases["identity"].cursor() as cursor:
        if owned["user"]: cursor.execute("DELETE FROM user WHERE id=%s", (owned["user"],))
        if owned["admin"]: cursor.execute("DELETE FROM admin_user WHERE id=%s", (owned["admin"],))
    with databases["platform"].cursor() as cursor:
        if owned["reviews"]:
            cursor.execute("DELETE FROM media_review_binding_state WHERE review_id IN (" +
                           ",".join(["%s"] * len(owned["reviews"])) + ")", tuple(owned["reviews"]))
        if event_ids:
            cursor.execute("DELETE FROM event_consumption WHERE event_id IN (" +
                           ",".join(["%s"] * len(event_ids)) + ")", tuple(event_ids))
        cursor.execute("DELETE FROM operation_audit_log WHERE (object_type='SHOP' AND object_id=%s) "
                       "OR (object_type='MERCHANT_APPLICATION' AND object_id=%s)",
                       (str(shop_id), str(owned["application"])))
        if owned["media"]: cursor.execute("DELETE FROM business_media_asset WHERE id=%s", (owned["media"],))
    remaining = sum(scalar(databases[name], sql, args) for name, sql, args in (
        ("merchant", "SELECT COUNT(*) FROM shop WHERE id=%s", (shop_id,)),
        ("merchant", "SELECT COUNT(*) FROM merchant_application WHERE id=%s", (owned["application"],)),
        ("merchant", "SELECT COUNT(*) FROM merchant_account WHERE id=%s", (owned["account"],)),
        ("identity", "SELECT COUNT(*) FROM user WHERE id=%s", (owned["user"],)),
        ("identity", "SELECT COUNT(*) FROM admin_user WHERE id=%s", (owned["admin"],)),
        ("trade", "SELECT COUNT(*) FROM user_voucher WHERE id=%s", (owned["voucher"],)),
        ("platform", "SELECT COUNT(*) FROM business_media_asset WHERE id=%s", (owned["media"],)),
        ("discovery", "SELECT COUNT(*) FROM shop_discovery_projection WHERE shop_id=%s", (shop_id,)),
    ))
    outbox = scalar(databases["merchant"],
        "SELECT COUNT(*) FROM event_outbox WHERE event_type=%s AND aggregate_id=%s",
        (EVENT_TYPE, str(shop_id)))
    return {"ownedRowsRemaining": remaining, "outboxRowsRemaining": outbox}


def verify_docs_and_isolation(ssh, images: dict[str, str], untouched: dict) -> dict:
    documents = {name: shared.actual_service_openapi(ssh, name) for name in SERVICES}
    for document in documents.values(): verify_refs(document)
    if "/v1/shops/discovery" not in documents["discovery"].get("paths", {}):
        raise AssertionError("Discovery public route missing")
    for name in SERVICES:
        with forward(ssh, shared.container_network_ip(ssh, CONTAINERS[name]), 8080) as port:
            with urllib.request.urlopen(f"http://127.0.0.1:{port}/doc.html", timeout=20) as response:
                if response.status != 200: raise AssertionError(name + " Knife4j unavailable")
        state = shared.container_state(ssh, CONTAINERS[name])
        if state["image"] != images[name] or state["health"] != "healthy" \
                or not state["readOnlyRoot"] or state["portBindings"]:
            raise AssertionError(name + " runtime isolation differs")
    shared.require_gateway_only(quiet(ssh, "docker ps --format '{{.Names}}|{{.Ports}}'"))
    try:
        response = urllib.request.urlopen(
            f"http://{HOST}:18080/api/internal/v1/discovery/bootstrap/shops?afterId=0&limit=1",
            timeout=20)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        response.read()
        if response.status != 404: raise AssertionError("Gateway exposed internal bootstrap")
    if shared.application_snapshot(ssh) != untouched:
        raise AssertionError("An unrelated container changed")
    return documents


def restore_previous(ssh, previous: dict[str, str], pointers: dict[str, dict]) -> dict:
    failures = []
    for name in SERVICES:
        try:
            target(ssh, previous[name], name)
            state = shared.container_state(ssh, CONTAINERS[name])
            if state["image"] != pointers[name]["imageId"] or state["health"] != "healthy":
                raise AssertionError("previous image not healthy")
        except Exception:
            failures.append(name)
    if failures:
        raise RuntimeError("Previous release restore failed: " + ",".join(failures))
    shared.wait_services(ssh, SERVICES)
    return {"merchantOldShaHealthy": True, "discoveryOldShaHealthy": True}


def build_images(ssh, sha: str, release: str, base_image: str) -> dict[str, str]:
    with ssh.open_sftp() as sftp:
        for directory in (f"{REMOTE_ROOT}/releases/{sha}", release,
                          *(release + "/" + name for name in SERVICES)):
            try: sftp.mkdir(directory, mode=0o700)
            except IOError: sftp.stat(directory)
        for name in SERVICES:
            directory = release + "/" + name
            sftp.put(str(JARS[name]), directory + "/application.jar")
            sftp.put(str(ROOT / "deploy/Dockerfile.runtime"), directory + "/Dockerfile")
            sftp.put(str(ROOT / ".runtime/Healthcheck.class"), directory + "/Healthcheck.class")
    images = {}
    for name in SERVICES:
        quiet(ssh, f"cd {release}/{name} && docker build --build-arg JAVA_RUNTIME_IMAGE={base_image} "
              f"--label org.opencontainers.image.revision={sha} -t roamly-{name}:{sha} .", 900)
        images[name] = quiet(ssh, f"docker image inspect roamly-{name}:{sha} --format '{{{{.Id}}}}'")
        if not re.fullmatch(r"sha256:[a-f0-9]{64}", images[name]):
            raise RuntimeError("Built image identity is invalid")
    return images


def main(argv=None):
    parse_args(argv)
    sha = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    if not re.fullmatch(r"[a-f0-9]{40}", sha): raise SystemExit("Invalid Git revision")
    if subprocess.check_output(["git", "status", "--porcelain", "--", *SOURCES],
                               cwd=ROOT, text=True).strip():
        raise SystemExit("Commit Merchant/Discovery sources and this verifier first")
    maven = shutil.which("mvn.cmd") or shutil.which("mvn")
    if not maven: raise SystemExit("Maven executable not found")
    subprocess.run([maven, "--no-transfer-progress", "-pl", "roamly-merchant,roamly-discovery",
                    "-am", "clean", "package", "-DskipTests"], cwd=ROOT, check=True)
    verify_local_artifacts()
    subprocess.run(["javac", "--release", "21", "-d", str(ROOT / ".runtime"),
                    str(ROOT / "deploy/Healthcheck.java")], check=True)

    # Reuse bounded helpers with this verifier's two-service identities.
    shared.SERVICES = SERVICES
    shared.CONTAINERS = CONTAINERS
    shared.JARS = JARS
    shared.EMBEDDED_MODULES = EMBEDDED
    with connect() as ssh:
        disk_before = shared.preflight_runtime(ssh)
        with ssh.open_sftp() as sftp:
            pointers = {name: json.loads(sftp.open(f"{REMOTE_ROOT}/{name}-verified.json").read())
                        for name in SERVICES}
            product_pointer = json.loads(sftp.open(f"{REMOTE_ROOT}/product-verified.json").read())
            finance_pointer = json.loads(sftp.open(f"{REMOTE_ROOT}/finance-verified.json").read())
            broker_pointer = json.loads(sftp.open(f"{REMOTE_ROOT}/rocketmq-verified.json").read())
            gateway_pointer = json.loads(sftp.open(f"{REMOTE_ROOT}/gateway-verified.json").read())
            previous = {name: pointers[name]["release"] for name in SERVICES}
            merchant_compose = yaml.safe_load(
                sftp.open(previous["merchant"] + "/compose.yaml").read())
            discovery_compose = yaml.safe_load(
                sftp.open(previous["discovery"] + "/compose.yaml").read())
            compose = merge_verified_compose(merchant_compose, discovery_compose)
        for path in previous.values():
            if not re.fullmatch(re.escape(REMOTE_ROOT) + r"/releases/[a-f0-9]{40}/[^\s]+", path):
                raise RuntimeError("Previous release path is unsafe")
        untouched = shared.application_snapshot(ssh)
        finance_before = shared.finance_runtime_guard(ssh, finance_pointer)
        product_before = shared.container_state(ssh, "roamly-cloud-product-1")
        if product_before["image"] != product_pointer["imageId"]:
            raise RuntimeError("Product runtime differs from its verified pointer")
        before_shops = []
        tunnel, databases = open_databases(ssh)
        try:
            with databases["merchant"].cursor() as cursor:
                cursor.execute("SELECT id,version,update_time FROM shop ORDER BY id")
                before_shops = list(cursor.fetchall())
        finally:
            for database in databases.values(): database.close()
            tunnel.__exit__(None, None, None)

        release = f"{REMOTE_ROOT}/releases/{sha}/discovery-shop-events"
        base_image = gateway_pointer["baseImage"]
        images = build_images(ssh, sha, release, base_image)
        disk_after = shared.preflight_runtime(ssh)
        producer_env, consumer_env, dead_letter_env = ensure_acl(
            ssh, release, broker_pointer["imageId"])
        executor_env, discovery_job_id, job_was_enabled = ensure_discovery_job(ssh)
        configure_compose(compose, images, producer_env, consumer_env,
                          dead_letter_env, executor_env)
        with ssh.open_sftp() as sftp, sftp.open(release + "/compose.yaml", "w") as stream:
            stream.write(yaml.safe_dump(compose, sort_keys=False))
        command = f"cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env"
        evidence = evidence_skeleton(sha, release, previous)
        evidence["isolation"].update(diskPreflight=disk_before, diskPostBuild=disk_after)
        restored = False
        cleanup = {"ownedRowsRemaining": -1, "outboxRowsRemaining": -1}
        flow = None
        empty_migration = None
        previous_documents = {name: shared.actual_service_openapi(ssh, name) for name in SERVICES}
        try:
            quiet(ssh, command + " config --quiet")
            quiet(ssh, command + " up -d --no-deps --wait --wait-timeout 240 discovery merchant", 300)
            shared.wait_services(ssh, SERVICES)
            set_job_enabled(ssh, discovery_job_id, True)
            # Verify the exact ACL again after both real clients have joined.
            ensure_acl(ssh, release, broker_pointer["imageId"])
            tunnel, databases = open_databases(ssh)
            try:
                history = verify_migrations(databases["merchant"], databases["discovery"], before_shops)
                empty_migration = verify_empty_merchant_migration(
                    ssh, images["merchant"], release, secrets.token_hex(6))
                nonce = secrets.token_hex(8)
                try:
                    flow = verify_business_flows(ssh, databases, nonce)
                except Exception as scenario_error:
                    partial = getattr(scenario_error, "ownedFixtures", None)
                    if partial: cleanup = cleanup_business_flows(databases, partial)
                    raise
                cleanup = cleanup_business_flows(databases, flow)
                if cleanup != {"ownedRowsRemaining": 0, "outboxRowsRemaining": 0}:
                    raise AssertionError("Exact business fixture cleanup did not reach zero")
            finally:
                for database in databases.values(): database.close()
                tunnel.__exit__(None, None, None)
            documents = verify_docs_and_isolation(ssh, images, untouched)
            rollback = restore_previous(ssh, previous, pointers)
            for name in SERVICES:
                old = shared.actual_service_openapi(ssh, name)
                if any(old.get(key) != previous_documents[name].get(key) for key in ("paths", "components")):
                    raise AssertionError(name + " previous OpenAPI did not restore")
            for name in SERVICES: target(ssh, release, name)
            shared.wait_services(ssh, SERVICES)
            restored_documents = verify_docs_and_isolation(ssh, images, untouched)
            if any(restored_documents[name] != documents[name] for name in SERVICES):
                raise AssertionError("Current OpenAPI did not restore byte-for-byte")
            restored = True
            if shared.finance_runtime_guard(ssh, finance_pointer) != finance_before:
                raise AssertionError("Finance V9 runtime changed")
            product_after = shared.container_state(ssh, "roamly-cloud-product-1")
            if product_after != product_before:
                raise AssertionError("Product runtime changed")
        except Exception as original:
            with contextlib.suppress(Exception): quiet(ssh, "docker start roamly-cloud-rocketmq-broker-1")
            with contextlib.suppress(Exception): quiet(ssh, "docker start roamly-cloud-discovery-1")
            try:
                restore_previous(ssh, previous, pointers); prior_restored = True
            except Exception:
                prior_restored = False
            with contextlib.suppress(Exception): set_job_enabled(ssh, discovery_job_id, job_was_enabled)
            attempt = {"gitSha": sha, "verifiedAt": datetime.now(timezone.utc).isoformat(),
                       "allPassed": False, "failureType": type(original).__name__,
                       "previousReleasesRestored": prior_restored, "databaseDowngraded": False,
                       "volumesRemoved": False, "credentialsExposed": False,
                       "cleanup": cleanup, "diskPreflight": disk_before, "diskPostBuild": disk_after}
            path = ROOT / "docs/verification" / ("discovery-shop-events-attempt-"
                + datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ") + ".json")
            path.write_text(json.dumps(attempt, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
            raise
        finally:
            if restored:
                set_job_enabled(ssh, discovery_job_id, True)

        now = datetime.now(timezone.utc).isoformat()
        evidence.update(verifiedAt=now, imageIds=images)
        evidence["migrations"].update(upgradeBackfill=True, freshV1ToV5=True,
                                      flywayHistory=history,
                                      existingShopUpdateTimePreserved=True,
                                      emptyMigration=empty_migration)
        evidence["notVerified"].remove("fresh empty Merchant V1 through V5 migration")
        evidence["acl"].update(producerPublishOnly=True, consumerGroupSubscribeOnly=True,
                               crossTopicDenied=True, crossGroupDenied=True,
                               administrationDenied=True, deadLetterPublishOnly=True,
                               deadLetterBusinessTopicDenied=True,
                               deadLetterReadDenied=True,
                               deadLetterAdministrationDenied=True)
        evidence["transport"].update(creation=flow["creation"], governance=flow["governance"],
            reviewCreate=flow["reviewCreate"], reviewUpdate=flow["reviewUpdate"],
            reviewDelete=flow["reviewDelete"], fullSnapshot=True, brokerAccepted=True,
            outboxConfirmed=True, inboxConsumed=True, projectionApplied=True)
        evidence["versioning"].update(independentVersion=True, exactIncrement=True,
            noOpDoesNotIncrement=flow["noOpDoesNotIncrement"],
            duplicateEventIdDeduplicated=flow["duplicateEventIdDeduplicated"],
            staleVersionRejected=flow["staleVersionRejected"],
            sameVersionOlderOccurredAtRejected=flow["sameVersionOlderOccurredAtRejected"],
            sameVersionNewerOccurredAtApplied=flow["sameVersionNewerOccurredAtApplied"],
            inboxEffectFailureRolledBack=flow["inboxEffectFailureRolledBack"])
        for item in ("synthetic duplicate and out-of-order event injection",
                     "Inbox effect-failure rollback injection"):
            evidence["notVerified"].remove(item)
        evidence["recovery"].update(discoveryOutageCatchup=flow["discoveryOutageCatchup"],
            brokerOutageOutboxRetention=flow["brokerOutageRetention"],
            brokerRecovery=flow["brokerRecovery"])
        evidence["scheduling"].update(registered=True, firstNode=True, serial=True,
                                      enabledAfterVerification=True)
        evidence["documentation"].update(merchantOpenApi=True, discoveryOpenApi=True,
            merchantKnife4j=True, discoveryKnife4j=True, gatewayInternalDenied=True)
        evidence["isolation"].update(productUnchanged=True, financeV9Unchanged=True,
            onlyGatewayPublished=True, readOnlyRoots=True, unrelatedContainersUnchanged=True)
        evidence["rollback"].update(**rollback, currentShaRestored=True)
        evidence["cleanup"].update(**cleanup, inboxReplayGuardsRetained=True)
        evidence["checks"] = [
            "Merchant V4 to V5 backfill preserved every existing shop update_time",
            "disposable empty Merchant database migrated V1 through V5 and was removed with its account/container",
            "dedicated Pub-only producer and Topic+Group Sub-only consumer ACL verified",
            "Gateway approval, governance and review create/update/delete reached Outbox, Inbox and projection",
            "governance replay created no additional discovery event",
            "exact duplicate, stale version, same-version time fence and Inbox/effect rollback verified",
            "Discovery outage caught up and Broker outage retained the original eventId",
            "Merchant and Discovery previous images restored on forward schema, then current images restored",
            "Product and Finance V9 remained unchanged; only Gateway 18080 is published",
            "exact owned business/projection/Outbox fixtures cleaned to zero; Inbox replay guards retained",
        ]
        evidence["allPassed"] = True
        pointer_values = {}
        for name in SERVICES:
            value = {**pointers[name], "gitSha": sha, "runtimeGitSha": sha,
                     "verificationToolGitSha": sha, "imageId": images[name], "release": release,
                     "verifiedAt": now, "latestVerificationEvidence":
                     "docs/verification/discovery-shop-events.json",
                     "deployedOpenApiVerified": True, "rollbackVerified": True}
            if name == "merchant":
                value.update(databaseMigration="V5", flywayVersions=["1","2","3","4","5"],
                             shopDiscoveryPublisherImplemented=True,
                             shopDiscoveryPublisherVerified=True)
            else:
                value.update(databaseMigration="V4", flywayVersions=["1","2","3","4"],
                             shopDiscoveryConsumerImplemented=True,
                             shopDiscoveryConsumerVerified=True)
            pointer_values[name] = value
        shared.publish_verified_pointers(ssh, pointer_values)
        EVIDENCE.write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n",
                            encoding="utf-8")
        for name, document in documents.items():
            (ROOT / f"docs/openapi/{name}-deployed.json").write_text(
                json.dumps(document, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print(json.dumps({"gitSha": sha, "checks": len(evidence["checks"]),
                          "allPassed": True, "fixturesRemaining": 0}, indent=2))


if __name__ == "__main__":
    main()
