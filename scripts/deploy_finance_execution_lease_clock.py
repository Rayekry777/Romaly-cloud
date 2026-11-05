"""Verify finance V9 and absolute refund/settlement leases on the authorized VM.

Import and unit tests are offline. Only finance is replaced. After maintenance
begins, recovery always uses the current image with workers disabled, or stops
finance; the legacy image is never a worker-capable fallback after V9.
"""
from contextlib import ExitStack
from datetime import datetime, timezone
import copy
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import time
import urllib.error
import urllib.parse
import urllib.request
import zipfile

import pymysql
from pymysql.constants import CLIENT
import yaml

from artifact_integrity import require_embedded_dependencies
from deploy_merchant_after_sales_queries import (
    actual_openapi_stable, attach_note, effective_env, migrations, query_one, rows,
    read_core, target_retry)
from deploy_trade_redemption_confirmation import capture, wait_for_discovery
from remote import connect, execute, REMOTE_ROOT, HOST
from verify_nacos import call as nacos_call
from verify_finance_refund_query import verify_refs
from verify_vm_recovery import snapshot
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
CONTAINER = 'roamly-cloud-finance-1'
PREVIOUS_SHA = 'eb2c66e851e9e8d88a4b6ec0ceeee3d27ef302ae'
EXPECTED_SHA = '0841f65224a7a2f6ea32519bcffdd69dc82f613b'
SOURCE_PATHS = ('roamly-api', 'roamly-clients', 'roamly-infrastructure',
                'roamly-finance', 'pom.xml', 'deploy/Dockerfile.runtime', 'deploy/Healthcheck.java')
TABLES = {'refund': 'voucher_refund_attempt', 'settlement': 'settlement_attempt'}
CASES = ('far', 'valid', 'waiting', 'retry', 'terminal', 'expired')
MARKER = 'ROAMLY_LEASE_PROBE_RESULT '

# This isolated verifier uses the exact packaged finance classes. Negative result
# guards return before external services; no channel call or success is simulated.
PROBE_SOURCE = r'''
import com.roamly.finance.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.apache.seata.core.context.RootContext;
import org.flywaydb.core.Flyway;
import tools.jackson.databind.json.JsonMapper;
import org.apache.rocketmq.tools.admin.DefaultMQAdminExt;
import org.apache.rocketmq.acl.common.AclClientRPCHook;
import org.apache.rocketmq.acl.common.SessionCredentials;
import org.apache.rocketmq.client.exception.MQClientException;
import org.apache.rocketmq.client.exception.MQBrokerException;
import org.apache.rocketmq.remoting.protocol.ResponseCode;

class FinanceExecutionLeaseProbe {
 public static void main(String[] args) {
  try {
   if(args[2].equals("mq")) {
    var admin = new DefaultMQAdminExt(new AclClientRPCHook(new SessionCredentials(
      System.getenv("ROAMLY_LEASE_MQ_USER"),System.getenv("ROAMLY_LEASE_MQ_PASSWORD"))),5000);
    admin.setInstanceName("lease-clock-"+UUID.randomUUID());
    admin.setNamesrvAddr("127.0.0.1:1");
    try {
     admin.start();
     int connections;
     try { connections=admin.examineConsumerConnectionInfo(
       "roamly-finance-refund-consumer","127.0.0.1:"+args[0]).getConnectionSet().size(); }
     catch(MQClientException error) {
      if(error.getResponseCode()!=ResponseCode.CONSUMER_NOT_ONLINE)throw error;
      connections=0;
     } catch(MQBrokerException error) {
      if(error.getResponseCode()!=ResponseCode.CONSUMER_NOT_ONLINE)throw error;
      connections=0;
     }
     emit(Map.of("ok",true,"consumerConnections",connections));
    } finally { admin.shutdown(); }
    return;
   }
   var ds = new DriverManagerDataSource();
   ds.setUrl("jdbc:mysql://127.0.0.1:" + args[0] + "/" + args[1]
     + "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=UTF-8");
   ds.setUsername(System.getenv("ROAMLY_LEASE_DB_USER"));
   ds.setPassword(System.getenv("ROAMLY_LEASE_DB_PASSWORD"));
   if (args[2].equals("migrate")) {
    var f = Flyway.configure().dataSource(ds).locations("filesystem:" + args[3]).load();
    var result = f.migrate();
    emit(Map.of("ok", true, "migrationsExecuted", result.migrationsExecuted));
    return;
   }
   if(args[2].equals("race")) {
    var barrier = new java.util.concurrent.CyclicBarrier(2);
    var clock = Clock.system(ZoneId.of("Asia/Shanghai"));
    try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {
     var futures=new ArrayList<java.util.concurrent.Future<Boolean>>();
     for(int index=0;index<2;index++) {
      String owner=args[5]+index;
      futures.add(pool.submit(() -> new TransactionTemplate(new DataSourceTransactionManager(ds)).execute(state -> {
       // DataSourceTransactionManager has acquired each independent connection
       // before this real SQL contention barrier; application SQL is not copied.
       try { barrier.await(10,java.util.concurrent.TimeUnit.SECONDS); }
       catch(Exception error) { throw new IllegalStateException(error); }
       var jdbc=new JdbcTemplate(ds);
       Object task=args[3].equals("refund")
        ? new FinanceRefundExecutionLeaseService(new FinanceRefundRepository(jdbc),clock,Integer.parseInt(args[6]))
          .claim(Long.parseLong(args[4]),owner)
        : new FinanceSettlementExecutionLeaseService(new FinanceSettlementCommandRepository(jdbc),clock,Integer.parseInt(args[6]))
          .claim(Long.parseLong(args[4]),owner);
       return task!=null;
      })));
     }
     int winners=0;
     for(var future:futures)if(future.get(25,java.util.concurrent.TimeUnit.SECONDS))winners++;
     emit(Map.of("ok",true,"claimWinners",winners,"independentConnections",2,"barrierBeforeClaim",true));
    }
    return;
   }
   var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
   Map<String,Object> answer = tx.execute(state -> {
    var jdbc = new JdbcTemplate(ds);
    if (args[7].equals("+08:00")) jdbc.execute("SET SESSION time_zone='+08:00'");
    var refund = new FinanceRefundRepository(jdbc);
    var settle = new FinanceSettlementCommandRepository(jdbc);
    var clock = Clock.system(ZoneId.of("Asia/Shanghai"));
    long id = Long.parseLong(args[4]);
    int seconds = Integer.parseInt(args[6]);
    boolean isRefund = args[3].equals("refund");
    var out = new LinkedHashMap<String,Object>();
    out.put("ok", true);
    out.put("sessionZone", jdbc.queryForObject("SELECT @@session.time_zone", String.class));
    out.put("databaseOffsetSeconds", jdbc.queryForObject(
      "SELECT TIMESTAMPDIFF(SECOND,UTC_TIMESTAMP(),CURRENT_TIMESTAMP())", Long.class));
    out.put("businessZone", clock.getZone().toString());
    String mode = args[2];
    if (mode.equals("scan")) {
     var ids = isRefund ? refund.findRunnableAttemptIds(
       refund.findExecutionAttempt(id).refundId(), 100, LocalDateTime.now(clock))
       : settle.findRunnableAttemptIds(1000, LocalDateTime.now(clock));
     out.put("runnable", ids.contains(id));
    } else if (mode.equals("claim")) {
     Object task = isRefund ? new FinanceRefundExecutionLeaseService(refund,clock,seconds).claim(id,args[5])
       : new FinanceSettlementExecutionLeaseService(settle,clock,seconds).claim(id,args[5]);
     out.put("claimed", task != null);
    } else if (mode.equals("reject")) {
     boolean applied;
     if (isRefund) {
      // Thread-local prerequisite only: the negative guard returns before any
      // global branch, event or financial mutation; this is not a Seata success test.
      RootContext.bind("finance-lease-negative-guard-probe");
      try {
       applied = new FinanceRefundExecutionResultTransaction(refund,null,null,null,clock,3)
         .apply(id,args[5],null).applied();
      } finally { RootContext.unbind(); }
     } else applied = new FinanceSettlementExecutionResultTransaction(settle,null,clock)
         .apply(id,args[5],null);
     out.put("applied", applied);
    } else if (!mode.equals("read")) throw new IllegalArgumentException("Unknown probe mode");
    String table = isRefund ? "voucher_refund_attempt" : "settlement_attempt";
    out.put("remainingSeconds", jdbc.queryForObject("SELECT TIMESTAMPDIFF(SECOND,CURRENT_TIMESTAMP(6),lease_until) FROM "
       + table + " WHERE id=?", Long.class,id));
    out.put("leaseActive", isRefund ? refund.findExecutionAttempt(id).leaseActive()
       : settle.findAttempt(id,false).leaseActive());
    return out;
   });
   emit(answer);
  } catch (Throwable error) {
   var classes = new ArrayList<String>();
   String sqlState = null;
   for(Throwable next=error; next!=null && classes.size()<8; next=next.getCause()) {
    classes.add(next.getClass().getName());
    if(next instanceof java.sql.SQLException sql) sqlState=sql.getSQLState();
   }
   var value = new LinkedHashMap<String,Object>();
   value.put("ok",false); value.put("exceptionClasses",classes); value.put("sqlState",sqlState);
   emit(value); System.exit(2);
  }
 }
 static void emit(Object value) {
  System.out.println("ROAMLY_LEASE_PROBE_RESULT " + new JsonMapper().writeValueAsString(value));
 }
}
'''


def write_json(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2, default=str) + '\n', encoding='utf-8')


def quiesced_compose(compose, image):
    """Keep the source unchanged and disable the two actual Spring configuration gates."""
    result = copy.deepcopy(compose)
    service = result['services']['finance']
    service['image'], service['pull_policy'] = image, 'never'
    env = service.setdefault('environment', {})
    if not isinstance(env, dict):
        raise RuntimeError('Finance environment must use a mapping')
    if service.get('command') or service.get('entrypoint'):
        raise RuntimeError('Review existing finance command overrides before maintenance')
    env['XXL_JOB_ENABLED'] = 'false'
    env['RAY_ROCKETMQ_REFUND_CONSUMER_ENABLED'] = 'false'
    env['RAY_ROCKETMQ_FINANCE_PRODUCER_ENABLED'] = 'false'
    env['SEATA_ENABLED'] = 'false'
    env['SPRING_CLOUD_NACOS_DISCOVERY_ENABLED'] = 'false'
    # Exposed only on the private management port in maintenance compositions.
    env['MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_INCLUDE'] = 'health,prometheus,conditions'
    # CLI properties outrank optional environment JSON as a startup safety fence.
    service['command'] = ['--ray.job.enabled=false',
        '--ray.rocketmq.refund-consumer-enabled=false',
        '--ray.rocketmq.finance-producer-enabled=false', '--seata.enabled=false',
        '--spring.cloud.nacos.discovery.enabled=false',
        '--management.endpoints.web.exposure.include=health,prometheus,conditions']
    return result


def disk_check(ssh):
    fields = capture(ssh, 'df -B1 --output=size,used,avail,pcent /').splitlines()[-1].split()
    if len(fields) != 4 or not all(re.fullmatch(r'\d+%?', value) for value in fields):
        raise RuntimeError('Disk preflight format differs')
    value = dict(zip(('sizeBytes', 'usedBytes', 'availableBytes', 'usePercent'),
                     (int(item.rstrip('%')) for item in fields)))
    if value['usePercent'] >= 91 or value['availableBytes'] < 15 * 1024 ** 3:
        raise RuntimeError('Lease verification requires disk below91% and at least15GiB free')
    return value


def migration_counts(database):
    result = {}
    for table in TABLES.values():
        result[table] = dict(zip(('processing', 'farFuture', 'waitingOwnership'), query_one(database,
            f"SELECT SUM(status='PROCESSING'),SUM(status='PROCESSING' AND lease_until>TIMESTAMPADD(SECOND,300,CURRENT_TIMESTAMP(6))),"
            f"SUM(status IN ('WAITING','RETRY_WAITING') AND (lease_owner IS NOT NULL OR lease_until IS NOT NULL)) FROM {table}")))
        result[table] = {key: int(value or 0) for key, value in result[table].items()}
    return result


def no_inflight(database, root):
    counts = migration_counts(database)
    if any(value['processing'] for value in counts.values()):
        raise RuntimeError('Existing PROCESSING attempts prevent the maintenance transition')
    if query_one(root, "SELECT COUNT(*) FROM roamly_seata.global_table WHERE application_id='roamly-finance'") != (0,):
        raise RuntimeError('Finance global transactions have not drained')
    for table in ('branch_table', 'lock_table'):
        if query_one(root, f'SELECT COUNT(*) FROM roamly_seata.{table} WHERE resource_id LIKE %s', ('%/roamly_finance%',)) != (0,):
            raise RuntimeError('Finance Seata branch/lock facts have not drained')
    if query_one(database, 'SELECT COUNT(*) FROM undo_log') != (0,) \
            or query_one(database, "SELECT COUNT(*) FROM event_outbox WHERE global_outcome='UNKNOWN'") != (0,):
        raise RuntimeError('Finance undo or UNKNOWN global Outbox facts prevent maintenance')
    return counts


def pause_jobs(root):
    root.begin()
    try:
        values = rows(root, "SELECT id,executor_handler,trigger_status,trigger_next_time,trigger_last_time FROM roamly_xxl_job.xxl_job_info WHERE executor_handler IN ('financeOutboxDelivery','financeRefundExecution','financeSettlementGeneration') ORDER BY id FOR UPDATE")
        if len(values) != 3:
            raise RuntimeError('Exactly three known finance schedules are required')
        with root.cursor() as cursor:
            for identifier, handler, *_ in values:
                cursor.execute('UPDATE roamly_xxl_job.xxl_job_info SET trigger_status=0 WHERE id=%s AND executor_handler=%s', (identifier, handler))
                if cursor.rowcount != 1:
                    raise RuntimeError('Finance schedule identity changed while pausing')
        root.commit()
        return values
    except BaseException as primary:
        try:
            root.rollback()
        except Exception as secondary:
            attach_note(primary, 'Schedule pause rollback failed: ' + type(secondary).__name__)
        raise


def assert_finance_withdrawn(ssh, timeout=100):
    """Require both registry withdrawal and Gateway failure before maintenance SQL."""
    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/nacos/client.env') as stream:
        credentials = dict(line.split('=', 1) for line in stream.read().decode().splitlines() if '=' in line)
    deadline, consecutive = time.monotonic() + timeout, 0
    with forward(ssh, container_ip(ssh, 'roamly-cloud-nacos-1'), 8848) as port:
        base = f'http://127.0.0.1:{port}/nacos'
        _, login = nacos_call(base, 'POST', '/v3/auth/user/login',
            {'username': credentials['NACOS_USERNAME'], 'password': credentials['NACOS_PASSWORD']})
        query = urllib.parse.urlencode({'serviceName': 'roamly-finance', 'groupName': 'ROAMLY',
            'namespaceId': 'roamly-dev', 'healthyOnly': 'false'})
        while time.monotonic() < deadline:
            _, instances = nacos_call(base, 'GET', '/v1/ns/instance/list?' + query, token=login['accessToken'])
            try:
                with urllib.request.urlopen(f'http://{HOST}:18080/api/v1/admin/refunds?page=1&size=1', timeout=15) as response:
                    status = response.status
            except urllib.error.HTTPError as error:
                status = error.code
                error.close()
            except (urllib.error.URLError, TimeoutError):
                status = None
            consecutive = consecutive + 1 if not instances.get('hosts') and status == 503 else 0
            if consecutive >= 3:
                return {'nacosInstances': 0, 'gatewayFinanceStatus': 503, 'consecutiveChecks': consecutive}
            time.sleep(2)
    raise AssertionError('Finance must be absent from Nacos and Gateway finance route must return503')


def restore_jobs(root, values):
    with root.cursor() as cursor:
        for identifier, handler, status, next_time, last_time in values:
            cursor.execute('UPDATE roamly_xxl_job.xxl_job_info SET trigger_status=%s,trigger_next_time=%s,trigger_last_time=%s WHERE id=%s AND executor_handler=%s', (status, next_time, last_time, identifier, handler))
    restored = rows(root, "SELECT id,executor_handler,trigger_status,trigger_next_time,trigger_last_time FROM roamly_xxl_job.xxl_job_info WHERE executor_handler IN ('financeOutboxDelivery','financeRefundExecution','financeSettlementGeneration') ORDER BY id")
    # Scheduler next/last times may advance immediately after re-enabling; status/identity must match.
    if [row[:3] for row in restored] != [row[:3] for row in values]:
        raise AssertionError('Original finance schedule states were not restored')


def offline_legacy_contract(ssh, image, release, suffix, old_api):
    """Never start the legacy application or connect its container to any network."""
    name = 'roamly-finance-offline-' + suffix
    if not re.fullmatch(r'roamly-finance-offline-[a-f0-9]{10}', name):
        raise RuntimeError('Unsafe offline legacy artifact container name')
    created, primary = False, None
    try:
        capture(ssh, f'docker create --name {name} --network none --read-only {image}')
        created = True
        state = json.loads(capture(ssh, f"docker inspect {name} --format '{{{{json .State}}}}'"))
        network = capture(ssh, f"docker inspect {name} --format '{{{{.HostConfig.NetworkMode}}}}'")
        if state['Running'] or state['Status'] != 'created' or network != 'none':
            raise AssertionError('Legacy artifact container must remain unstarted and network-none')
        remote_jar = release + '/legacy-contract.jar'
        capture(ssh, f'docker cp {name}:/app/application.jar {remote_jar}')
        local = ROOT / '.runtime' / ('legacy-finance-' + suffix + '.jar')
        with ssh.open_sftp() as sftp:
            sftp.get(remote_jar, str(local))
        with zipfile.ZipFile(local) as archive:
            repository = archive.read('BOOT-INF/classes/com/roamly/finance/FinanceRefundRepository.class')
            controller = archive.read('BOOT-INF/classes/com/roamly/finance/ManagedRefundController.class')
            if b'lease_active' in repository or any(value.encode() not in controller for value in (
                    'createAdminRefund', 'retryAdminRefund', 'createMerchantAfterSale')) \
                    or any(name.startswith('BOOT-INF/classes/db/migration/V9__') for name in archive.namelist()):
                raise AssertionError('Offline legacy artifact does not match the expected V8 managed-refund contract')
        return {'mode': 'offline immutable artifact anchored to pre-maintenance actual OpenAPI',
                'containerNeverStarted': True, 'network': 'none', 'legacyJarSha256': hashlib.sha256(local.read_bytes()).hexdigest(),
                'baselineOpenApiOperations': sum(method in ('get', 'post', 'put', 'patch', 'delete')
                    for item in old_api['paths'].values() for method in item),
                'quiescedCompatibilityCheck': True, 'workerRollbackVerified': False}
    except BaseException as error:
        primary = error
        raise
    finally:
        if created:
            try:
                capture(ssh, 'docker rm ' + name)
            except Exception as error:
                if primary is not None:
                    attach_note(primary, 'Owned offline artifact container cleanup failed: ' + type(error).__name__)
                else:
                    raise RuntimeError('Owned offline artifact container cleanup failed') from error


def assert_quiesced(ssh):
    env = effective_env(ssh, CONTAINER)
    flags = ('XXL_JOB_ENABLED', 'RAY_ROCKETMQ_REFUND_CONSUMER_ENABLED',
             'RAY_ROCKETMQ_FINANCE_PRODUCER_ENABLED', 'SEATA_ENABLED',
             'SPRING_CLOUD_NACOS_DISCOVERY_ENABLED')
    if any(env.get(key, '').lower() != 'false' for key in flags):
        raise AssertionError('Maintenance finance environment does not disable workers and external participation')
    with forward(ssh, container_ip(ssh, CONTAINER), 9090) as port:
        with urllib.request.urlopen(f'http://127.0.0.1:{port}/actuator/conditions', timeout=25) as response:
            conditions = json.load(response)
    negative, positive = set(), set()
    for context in conditions.get('contexts', {}).values():
        negative.update(context.get('negativeMatches', {}))
        positive.update(context.get('positiveMatches', {}))
    for name in ('FinanceXxlJobConfiguration', 'RocketMqFinanceRefundConfiguration', 'RocketMqFinanceProducerConfiguration'):
        if not any(key.endswith(name) for key in negative) or any(key.endswith(name) for key in positive):
            raise AssertionError('Spring effective worker condition is not negative: ' + name)
    threads = capture(ssh, 'docker exec ' + CONTAINER + ' jcmd 1 Thread.print')
    if re.search(r'xxl-job, executor|ConsumeMessageThread_roamly-finance-refund-consumer', threads):
        raise AssertionError('Disabled finance still has executor or refund consumer threads')
    return {'springConditionsNegative': True, 'xxlExecutorThreads': 0, 'refundConsumerThreads': 0}


def document(ssh):
    value = actual_openapi_stable(ssh, 'finance')
    verify_refs(value)
    with forward(ssh, container_ip(ssh, CONTAINER), 8080) as port:
        with urllib.request.urlopen(f'http://127.0.0.1:{port}/doc.html', timeout=25) as response:
            if response.status != 200:
                raise AssertionError('Finance Knife4j is unavailable')
    return value


def prepare_probe(jar, sha):
    """Extract only the trusted built jar and compile a standalone verifier, never app source."""
    work = ROOT / '.runtime' / ('finance-lease-' + sha)
    classes, libraries = work / 'classes', work / 'lib'
    classes.mkdir(parents=True, exist_ok=True)
    libraries.mkdir(exist_ok=True)
    with zipfile.ZipFile(jar) as archive:
        for member in archive.infolist():
            if member.is_dir():
                continue
            if member.filename.startswith('BOOT-INF/classes/'):
                target = classes / member.filename.removeprefix('BOOT-INF/classes/')
                anchor = classes
            elif member.filename.startswith('BOOT-INF/lib/') and member.filename.endswith('.jar'):
                target = libraries / Path(member.filename).name
                anchor = libraries
            else:
                continue
            if not target.resolve().is_relative_to(anchor.resolve()):
                raise RuntimeError('Packaged probe extraction path is unsafe')
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(archive.read(member))
    source = work / 'FinanceExecutionLeaseProbe.java'
    source.write_text(PROBE_SOURCE, encoding='utf-8')
    tools_jar = Path.home() / '.m2/repository/org/apache/rocketmq/rocketmq-tools/5.3.1/rocketmq-tools-5.3.1.jar'
    if not tools_jar.is_file():
        raise RuntimeError('Existing RocketMQ5.3.1 admin tool dependency is required for read-only online-state checks')
    classpath = os.pathsep.join((str(classes), str(libraries / '*'), str(tools_jar)))
    result = subprocess.run(['javac', '--release', '21', '-cp', classpath, '-d', str(classes), str(source)],
                            capture_output=True, text=True)
    if result.returncode:
        raise RuntimeError('Standalone finance verifier compilation failed: ' + result.stderr[-1800:])
    return classes, classpath


def java_probe(classpath, port, database, user, password, mode, kind='refund', attempt=0,
               token='probe', seconds=30, session='SYSTEM', location=None):
    env = os.environ.copy()
    env.update(ROAMLY_LEASE_DB_USER=user, ROAMLY_LEASE_DB_PASSWORD=password)
    args = [str(port), database, mode, str(location)] if mode == 'migrate' else [
        str(port), database, mode, kind, str(attempt), token, str(seconds), session]
    completed = subprocess.run(['java', '-Duser.timezone=Asia/Shanghai', '-cp', classpath,
        'FinanceExecutionLeaseProbe', *args], env=env, capture_output=True, text=True, timeout=80)
    lines = [line[len(MARKER):] for line in completed.stdout.splitlines() if line.startswith(MARKER)]
    if len(lines) != 1:
        raise RuntimeError('Finance verifier result marker missing; subprocess output suppressed')
    value = json.loads(lines[0])
    if completed.returncode or not value.get('ok'):
        raise RuntimeError('Finance verifier failed: ' + json.dumps(value, separators=(',', ':')))
    return value


def mq_connections(classpath, broker_port, credential):
    env = os.environ.copy()
    env.update(ROAMLY_LEASE_MQ_USER=credential['username'], ROAMLY_LEASE_MQ_PASSWORD=credential['password'])
    completed = subprocess.run(['java', '-cp', classpath, 'FinanceExecutionLeaseProbe',
        str(broker_port), 'unused', 'mq'], env=env, capture_output=True, text=True, timeout=35)
    values = [json.loads(line[len(MARKER):]) for line in completed.stdout.splitlines() if line.startswith(MARKER)]
    if len(values) != 1 or completed.returncode or not values[0].get('ok'):
        raise RuntimeError('Read-only Broker consumer online-state probe failed; output suppressed')
    return values[0]['consumerConnections']


def seed(database, base, prefix, fixtures):
    """Create strictly owned facts only after all legacy workers are disabled."""
    with database.cursor() as cursor:
        for kind, table in TABLES.items():
            fixtures[kind] = {}
            for index, case in enumerate(CASES):
                parent = base + (100 if kind == 'refund' else 200) + index * 4
                attempt = parent + 1
                parent_table = 'voucher_refund' if kind == 'refund' else 'settlement_batch'
                if query_one(database, f'SELECT COUNT(*) FROM {parent_table} WHERE id=%s', (parent,)) != (0,) \
                        or query_one(database, f'SELECT COUNT(*) FROM {table} WHERE id=%s', (attempt,)) != (0,):
                    raise AssertionError('Owned fixture identity unexpectedly exists')
                # Mutate caller ownership before insertion so partial creation is recoverable.
                fixtures[kind][case] = (parent, attempt)
                key = prefix + kind + '-' + case
                if kind == 'refund':
                    cursor.execute("INSERT INTO voucher_refund(id,voucher_id,order_id,user_id,shop_id,amount,status,decision_status,execution_status,idempotency_key) VALUES(%s,%s,%s,7,%s,700,'PROCESSING','MANUAL_APPROVED','PROCESSING',%s)",
                                   (parent, parent + 2, parent + 3, base, key))
                else:
                    cursor.execute("INSERT INTO settlement_batch(id,shop_id,settlement_date,status,total_amount,version) VALUES(%s,%s,'2026-01-01','PROCESSING',700,0)", (parent, base + index + 1))
                status = {'waiting': 'WAITING', 'retry': 'RETRY_WAITING', 'terminal': 'SUCCESS'}.get(case, 'PROCESSING')
                seconds = {'far': 28800, 'valid': 240, 'waiting': 28800,
                           'retry': 28800, 'terminal': 28800, 'expired': -5}[case]
                column = 'refund_id' if kind == 'refund' else 'batch_id'
                cursor.execute(f"INSERT INTO {table}(id,{column},idempotency_key,status,request_amount,mock_scenario,retry_count,lease_owner,lease_until,next_retry_at) VALUES(%s,%s,%s,%s,700,'SUCCESS',2,'fixture-owner',TIMESTAMPADD(SECOND,%s,CURRENT_TIMESTAMP(6)),NULL)",
                               (attempt, parent, key, status, seconds))
    return fixtures


def attempt_snapshot(database, fixtures):
    result = {}
    for kind, table in TABLES.items():
        for case, (_, attempt) in fixtures[kind].items():
            result[kind + ':' + case] = query_one(database,
                f'SELECT status,request_amount,retry_count,idempotency_key,lease_owner,UNIX_TIMESTAMP(lease_until),UNIX_TIMESTAMP(next_retry_at) FROM {table} WHERE id=%s', (attempt,))
    return result


def migration_assertions(database, fixtures, before):
    after = attempt_snapshot(database, fixtures)
    for key, original in before.items():
        current = after[key]
        case = key.split(':')[1]
        if current[:4] != original[:4] or current[6] != original[6]:
            raise AssertionError('V9 changed owned business status/amount/key/retries/retry timing')
        if case in ('waiting', 'retry'):
            if current[4:6] != (None, None):
                raise AssertionError('V9 did not clear stale waiting ownership')
        elif case == 'far':
            if current[4] != original[4] or current[5] > query_one(database, 'SELECT UNIX_TIMESTAMP()')[0]:
                raise AssertionError('V9 did not expire the legacy far-future lease')
        elif current != original:
            raise AssertionError('V9 changed a valid/expired/terminal lease outside its predicate')
    return {'rowsChecked': len(before), 'businessFieldsUnchanged': True,
            'farFutureExpired': 2, 'waitingOwnershipCleared': 4}


def cleanup(database, fixtures):
    for kind, table in TABLES.items():
        ids = tuple(pair[1] for pair in fixtures.get(kind, {}).values())
        parents = tuple(pair[0] for pair in fixtures.get(kind, {}).values())
        if not ids:
            continue
        with database.cursor() as cursor:
            cursor.execute(f'DELETE FROM {table} WHERE id IN %s', (ids,))
            parent_table = 'voucher_refund' if kind == 'refund' else 'settlement_batch'
            cursor.execute(f'DELETE FROM {parent_table} WHERE id IN %s', (parents,))
        if query_one(database, f'SELECT COUNT(*) FROM {table} WHERE id IN %s', (ids,)) != (0,) \
                or query_one(database, f'SELECT COUNT(*) FROM {parent_table} WHERE id IN %s', (parents,)) != (0,):
            raise AssertionError('Owned finance lease fixtures remain')


def stop_after_routing_failure(ssh, primary, delivery):
    """Return whether fact cleanup is safe after an unexpected maintenance route."""
    try:
        capture(ssh, 'docker stop ' + CONTAINER)
        if snapshot(ssh)['finance']['running']:
            raise RuntimeError('Maintenance finance remains running after routing isolation failure')
        return True
    except Exception as secondary:
        delivery['fixtureFactsPreservedForRoutingSafety'] = True
        attach_note(primary, 'Immediate maintenance stop failed: ' + type(secondary).__name__)
        return False


def cleanup_owned_if_safe(database, fixtures, permitted, delivery):
    """Keep recovery facts when a potentially reachable finance cannot be stopped."""
    if permitted:
        cleanup(database, fixtures)
        delivery['fixturesRemaining'] = 0
    else:
        delivery['fixturesRemaining'] = 'preserved-for-safe-manual-recovery'


def empty_migration(root, port, classpath, location, suffix):
    name = 'roamly_lease_clock_' + suffix
    user = 'lease_clock_' + suffix
    if not re.fullmatch(r'roamly_lease_clock_[a-f0-9]{10}', name) or not re.fullmatch(r'lease_clock_[a-f0-9]{10}', user):
        raise RuntimeError('Unsafe disposable database identity')
    password = secrets.token_urlsafe(32)
    created_db = created_user = False
    primary = None
    try:
        with root.cursor() as cursor:
            cursor.execute('CREATE DATABASE `' + name + '` CHARACTER SET utf8mb4')
            created_db = True
            cursor.execute('CREATE USER %s@%s IDENTIFIED BY %s', (user, '%', password))
            created_user = True
            cursor.execute('GRANT ALL PRIVILEGES ON `' + name + '`.* TO %s@%s', (user, '%'))
        value = java_probe(classpath, port, name, user, password, 'migrate', location=location)
        versions = rows(root, f'SELECT version,success FROM `{name}`.flyway_schema_history ORDER BY installed_rank')
        if versions != tuple((str(number), 1) for number in range(1, 10)):
            raise AssertionError('Disposable empty database did not migrate1..9')
        real = rows(root, "SELECT table_name FROM information_schema.tables WHERE table_schema='roamly_finance' ORDER BY table_name")
        temp = rows(root, 'SELECT table_name FROM information_schema.tables WHERE table_schema=%s ORDER BY table_name', (name,))
        if real != temp:
            raise AssertionError('Empty and upgraded finance table sets differ')
        return {'versions': versions, 'tables': len(temp), 'migrationsExecuted': value['migrationsExecuted'],
                'disposableDatabaseDropped': True, 'disposableAccountDropped': True}
    except BaseException as error:
        primary = error
        raise
    finally:
        # These exact identities were just created here; never touch a service database/account.
        failures = []
        for owned, sql, values in ((created_db, 'DROP DATABASE `' + name + '`', None),
                                   (created_user, 'DROP USER %s@%s', (user, '%'))):
            if not owned:
                continue
            try:
                with root.cursor() as cursor:
                    cursor.execute(sql, values)
            except Exception as error:
                failures.append(error)
        if failures:
            if primary is not None:
                for error in failures:
                    attach_note(primary, 'Disposable database/account cleanup failed: ' + type(error).__name__)
            else:
                raise RuntimeError('Disposable database/account cleanup failed') from failures[0]


def verify_leases(database, port, classpath, password, fixtures, seconds):
    results = {}
    for kind, table in TABLES.items():
        _, attempt = fixtures[kind]['expired']
        def probe(mode, token='lease-clock-owner', session='SYSTEM'):
            return java_probe(classpath, port, 'roamly_finance', 'roamly_finance', password,
                              mode, kind, attempt, token, seconds[kind], session)
        with database.cursor() as cursor:
            cursor.execute(f"UPDATE {table} SET status='PROCESSING',lease_owner='old-owner',lease_until=TIMESTAMPADD(SECOND,90,CURRENT_TIMESTAMP(6)) WHERE id=%s", (attempt,))
        future = probe('read')
        if future['databaseOffsetSeconds'] != 0 or not future['leaseActive'] \
                or probe('scan')['runnable'] or probe('claim')['claimed']:
            raise AssertionError(kind + ' UTC SQL future lease was not protected')
        with database.cursor() as cursor:
            cursor.execute(f'UPDATE {table} SET lease_until=TIMESTAMPADD(SECOND,-5,CURRENT_TIMESTAMP(6)) WHERE id=%s', (attempt,))
        if not probe('scan')['runnable']:
            raise AssertionError(kind + ' SQL expired lease was not runnable')
        first = probe('claim', 'lease-clock-first')
        if not first['claimed'] or not first['leaseActive'] \
                or not max(1, seconds[kind] - 3) <= first['remainingSeconds'] <= seconds[kind]:
            raise AssertionError(kind + ' claim duration differs from configured seconds')
        alternate = probe('read', session='+08:00')
        if alternate['databaseOffsetSeconds'] != 28800 or not alternate['leaseActive']:
            raise AssertionError(kind + ' lease validity differs in alternate SQL session timezone')
        before = query_one(database, f'SELECT status,retry_count,lease_owner,UNIX_TIMESTAMP(lease_until) FROM {table} WHERE id=%s', (attempt,))
        if probe('reject', 'old-owner')['applied']:
            raise AssertionError(kind + ' old owner submitted a result')
        if before != query_one(database, f'SELECT status,retry_count,lease_owner,UNIX_TIMESTAMP(lease_until) FROM {table} WHERE id=%s', (attempt,)):
            raise AssertionError(kind + ' rejected old owner changed lease facts')
        with database.cursor() as cursor:
            cursor.execute(f'UPDATE {table} SET lease_until=TIMESTAMPADD(SECOND,-5,CURRENT_TIMESTAMP(6)) WHERE id=%s', (attempt,))
        if probe('reject', 'lease-clock-first')['applied']:
            raise AssertionError(kind + ' expired current owner submitted a result')
        with database.cursor() as cursor:
            cursor.execute(f"UPDATE {table} SET status='WAITING',lease_owner=NULL,lease_until=NULL WHERE id=%s", (attempt,))
        retries = query_one(database, f'SELECT retry_count FROM {table} WHERE id=%s', (attempt,))[0]
        race = probe('race', 'lease-clock-race-')
        if race['claimWinners'] != 1 or race['independentConnections'] != 2 or not race['barrierBeforeClaim'] \
                or query_one(database, f'SELECT retry_count FROM {table} WHERE id=%s', (attempt,)) != (retries + 1,):
            raise AssertionError(kind + ' two real JDBC connections did not produce one claim winner')
        results[kind] = {'configuredSeconds': seconds[kind], 'claimedRemainingSeconds': first['remainingSeconds'],
                        'futureProtected': True, 'expiredRunnable': True, 'oldOwnerRejected': True,
                        'expiredOwnerRejected': True, 'crossSessionTimezoneVerified': True,
                        'twoConnectionsOneWinner': True, 'negativeResultGuardOnly': True}
    return results


def write_compose(ssh, directory, value):
    with ssh.open_sftp() as sftp:
        try:
            sftp.mkdir(directory, mode=0o700)
        except IOError:
            sftp.stat(directory)
        with sftp.open(directory + '/compose.yaml', 'w') as stream:
            stream.write(yaml.safe_dump(value, sort_keys=False))


def final_isolation(ssh, expected_image, untouched):
    states = snapshot(ssh)
    if len(states) != 23 or any(not value['running'] or value['health'] not in (None, 'healthy') for value in states.values()):
        raise AssertionError('Expected23 healthy components')
    finance = states['finance']
    if finance['imageId'] != expected_image or not finance['readOnlyRoot']:
        raise AssertionError('Current finance image/root isolation differs')
    published = [(name, port, binding['HostPort']) for name, value in states.items()
        for port, bindings in (value['ports'] or {}).items() for binding in bindings or []]
    if not published or any(value != ('gateway', '8080/tcp', '18080') for value in published):
        raise AssertionError('Only Gateway18080 may be published')
    ids = dict(line.split('|', 1) for line in capture(ssh,
        "docker ps -a --filter label=com.docker.compose.project=roamly-cloud --format '{{.Names}}|{{.ID}}'").splitlines())
    if any(ids.get(name) != identifier for name, identifier in untouched.items()):
        raise AssertionError('Unrelated component was recreated')
    logs = capture(ssh, 'docker logs --since 30m --tail 1800 ' + CONTAINER + ' 2>&1')
    if re.search(r'BEGIN PRIVATE KEY|(?i:PRIVATE_KEY\s*=|Authorization\s*[:=]\s*Bearer)|\bFATAL\b|NoSuchMethodError|\bOutOfMemoryError\b', logs):
        raise AssertionError('Finance bounded runtime/security log check failed')
    return {'healthyComponents': 23, 'brokerHealthy': states['rocketmq-broker']['health'] == 'healthy',
            'unrelatedContainerIdsUnchanged': True, 'publishedPorts': [18080], 'readOnlyRoot': True}


def main():
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    if sha != EXPECTED_SHA or subprocess.check_output(
            ['git', 'status', '--porcelain', '--', *SOURCE_PATHS], cwd=ROOT, text=True).strip():
        raise SystemExit('Deploy only committed finance sources')
    maven = shutil.which('mvn.cmd') or shutil.which('mvn')
    if not maven:
        raise SystemExit('Maven executable not found')
    subprocess.run([maven, '--no-transfer-progress', '-pl', 'roamly-finance', '-am', 'package', '-DskipTests'], cwd=ROOT, check=True)
    jar = ROOT / 'roamly-finance/target/roamly-finance-1.0.0-SNAPSHOT.jar'
    require_embedded_dependencies(jar, [ROOT / f'{name}/target/{name}-1.0.0-SNAPSHOT.jar'
        for name in ('roamly-api', 'roamly-clients', 'roamly-infrastructure')])
    classes, classpath = prepare_probe(jar, sha)
    runtime = ROOT / '.runtime'
    subprocess.run(['javac', '--release', '21', '-d', str(runtime), str(ROOT / 'deploy/Healthcheck.java')], check=True)
    suffix = secrets.token_hex(5)
    delivery = {'gitSha': sha, 'verifiedAt': datetime.now(timezone.utc).isoformat(),
                'allPassed': False, 'credentialsExposed': False, 'checks': []}
    fixtures, maintenance, migration_permitted, jobs = {}, False, False, ()
    routing_isolation_failed, cleanup_permitted = False, True
    with connect() as ssh:
        delivery['preflightDisk'] = disk_check(ssh)
        if snapshot(ssh)['rocketmq-broker']['health'] != 'healthy':
            raise RuntimeError('Broker must be healthy before finance maintenance')
        with ssh.open_sftp() as sftp:
            with sftp.open(REMOTE_ROOT + '/finance-verified.json') as stream:
                previous = json.loads(stream.read())
            with sftp.open(REMOTE_ROOT + '/gateway-verified.json') as stream:
                gateway = json.loads(stream.read())
            with sftp.open(previous['release'] + '/compose.yaml') as stream:
                original = yaml.safe_load(stream.read())
            # The mounted bootstrap role file is intentionally0444 inside a0700
            # directory. Read the existing0600 master instead; never weaken modes.
            path = REMOTE_ROOT + '/rocketmq-security/credentials.json'
            if sftp.stat(path).st_mode & 0o077:
                raise RuntimeError('Broker administrative credentials must be private')
            with sftp.open(path) as stream:
                master = json.loads(stream.read())
                mq_credential = {'username': 'roamly-mq-admin', 'password': master['admin']}
        if previous['gitSha'] != PREVIOUS_SHA or snapshot(ssh)['finance']['imageId'] != previous['imageId']:
            raise RuntimeError('Expected verified eb2c66e finance baseline')
        if original.get('name') != 'roamly-cloud' or 'finance' not in original.get('services', {}) \
                or original['services']['finance'].get('image') != previous['imageId']:
            raise RuntimeError('Verified finance Compose project/service/image baseline differs')
        old_api = document(ssh)
        current_env = effective_env(ssh, CONTAINER)
        seconds = {kind: max(5, min(300, int(current_env.get('RAY_' + kind.upper() + '_LEASE_SECONDS', '30')))) for kind in TABLES}
        untouched = dict(line.split('|', 1) for line in capture(ssh,
            "docker ps -a --filter label=com.docker.compose.project=roamly-cloud --format '{{.Names}}|{{.ID}}'").splitlines()
            if not line.startswith(CONTAINER + '|'))
        core = read_core(ssh)
        release = f'{REMOTE_ROOT}/releases/{sha}/finance-execution-lease-clock'
        with ssh.open_sftp() as sftp:
            for directory in (f'{REMOTE_ROOT}/releases/{sha}', release, release + '/finance'):
                try:
                    sftp.mkdir(directory, mode=0o700)
                except IOError:
                    sftp.stat(directory)
            for local, name in ((jar, 'application.jar'), (ROOT / 'deploy/Dockerfile.runtime', 'Dockerfile'),
                                (runtime / 'Healthcheck.class', 'Healthcheck.class')):
                sftp.put(str(local), release + '/finance/' + name)
        base = gateway['baseImage']
        if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base):
            raise RuntimeError('Invalid immutable Java base image')
        if execute(ssh, f'cd {release}/finance && docker build --build-arg JAVA_RUNTIME_IMAGE={base} '
                   f'--label org.opencontainers.image.revision={sha} -t roamly-finance:{sha} .'):
            raise RuntimeError('Current finance image build failed')
        image = capture(ssh, f"docker image inspect roamly-finance:{sha} --format '{{{{.Id}}}}'")
        if not re.fullmatch(r'sha256:[a-f0-9]{64}', image):
            raise RuntimeError('Current finance image ID is invalid')
        normal = copy.deepcopy(original)
        normal['services']['finance']['image'], normal['services']['finance']['pull_policy'] = image, 'never'
        current_quiet = release + '/current-maintenance'
        write_compose(ssh, release, normal)
        write_compose(ssh, current_quiet, quiesced_compose(original, image))
        delivery.update(release=release, financeImageId=image, previousImageId=previous['imageId'])
        with ExitStack() as stack:
            port = stack.enter_context(forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306))
            broker_ip = capture(ssh, "docker inspect roamly-cloud-rocketmq-broker-1 --format '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}'")
            broker_port = stack.enter_context(forward(ssh, broker_ip, 10911))
            finance = pymysql.connect(host='127.0.0.1', port=port, user='roamly_finance', password=core['FINANCE_DB_PASSWORD'], database='roamly_finance', autocommit=True)
            root = pymysql.connect(host='127.0.0.1', port=port, user='root', password=core['MYSQL_ROOT_PASSWORD'], autocommit=True, client_flag=CLIENT.FOUND_ROWS)
            try:
                delivery['preMigrationCounts'] = no_inflight(finance, root)
                if migrations(finance) != tuple((str(number), 1) for number in range(1, 9)):
                    raise AssertionError('Expected successful V8 only; never seed migration fixtures after V9 or failed history')
                delivery['preflightConsumerConnections'] = mq_connections(classpath, broker_port, mq_credential)
                delivery['checks'].append('disk/Broker/real PROCESSING/Seata undo-branch-lock-UNKNOWN gates passed and V9 predicates counted before maintenance')
                # A disposable empty schema validates the exact packaged migrations before production V9.
                delivery['emptyMigration'] = empty_migration(root, port, classpath, classes / 'db/migration', suffix)
                delivery['checks'].append('disposable isolated empty database migrated1..9 before production upgrade, same table set, exact database/account cleanup')
                jobs = pause_jobs(root)
                maintenance = True
                capture(ssh, 'docker stop ' + CONTAINER)
                if snapshot(ssh)['finance']['running']:
                    raise AssertionError('Legacy finance did not stop')
                delivery['routingWithdrawnBeforeMigration'] = assert_finance_withdrawn(ssh)
                deadline = time.monotonic() + 90
                while mq_connections(classpath, broker_port, mq_credential) != 0:
                    if time.monotonic() >= deadline:
                        raise AssertionError('Legacy finance refund consumer did not go offline')
                    time.sleep(2)
                delivery['legacyConsumerOfflineBeforeMigration'] = True
                no_inflight(finance, root)
                if query_one(root, "SELECT COUNT(*) FROM information_schema.processlist WHERE user='roamly_finance' AND id<>%s", (finance.thread_id(),)) != (0,):
                    raise AssertionError('Old finance database connections are still present')
                migration_permitted = True
                fixture_base = 9_100_000_000_000_000_000 + secrets.randbelow(1_000_000)
                seed(finance, fixture_base, 'lease-clock-' + suffix + '-', fixtures)
                before = attempt_snapshot(finance, fixtures)
                delivery['ownedMigrationCounts'] = migration_counts(finance)
                target_retry(ssh, current_quiet, 'finance')
                delivery['currentMaintenanceConditions'] = assert_quiesced(ssh)
                try:
                    delivery['routingWithdrawnDuringMaintenance'] = assert_finance_withdrawn(ssh)
                except BaseException as primary:
                    routing_isolation_failed = True
                    migration_permitted = False
                    cleanup_permitted = stop_after_routing_failure(ssh, primary, delivery)
                    raise
                if mq_connections(classpath, broker_port, mq_credential) != 0:
                    raise AssertionError('Maintenance current image started a refund consumer')
                if migrations(finance) != tuple((str(number), 1) for number in range(1, 10)):
                    raise AssertionError('Actual finance V8->V9 migration did not complete')
                delivery['migrationAssertions'] = migration_assertions(finance, fixtures, before)
                delivery['checks'].append('real Flyway V8->V9 with old application stopped and current jobs/consumer/producer/Nacos/Seata disabled; only owned lease metadata normalized')
                delivery['leases'] = verify_leases(finance, port, classpath, core['FINANCE_DB_PASSWORD'], fixtures, seconds)
                delivery['checks'].append('refund and settlement actual packaged Java repository/lease services on UTC SQL sessions protect SQL future and claim expired leases for configured seconds, not8h')
                delivery['checks'].append('old/expired owner negative result guards reject without financial mutations; alternate session timezone agrees; two real JDBC connections have one claim winner')
                refund_orders = tuple(pair[0] + 3 for pair in fixtures['refund'].values())
                aggregates = tuple(str(pair[0]) for values in fixtures.values() for pair in values.values())
                for table in ('payment_transaction', 'fund_ledger_entry'):
                    if query_one(finance, f'SELECT COUNT(*) FROM {table} WHERE order_id IN %s', (refund_orders,)) != (0,):
                        raise AssertionError('Negative result probes touched financial facts')
                if query_one(finance, 'SELECT COUNT(*) FROM event_outbox WHERE aggregate_id IN %s', (aggregates,)) != (0,):
                    raise AssertionError('Negative result probes emitted events')
                try:
                    query_one(finance, 'SELECT * FROM roamly_trade.voucher_order LIMIT 1')
                    raise AssertionError('Finance account can read trade database')
                except pymysql.MySQLError as error:
                    if error.args[0] != 1142:
                        raise AssertionError('Finance cross-database read must fail1142') from None
                cleanup(finance, fixtures)
                fixtures = {}
                delivery['fixturesRemaining'] = 0
                delivery['checks'].append('negative guards created no payment/ledger/outbox facts; finance cross-database read1142; exact fixture cleanup zero before normal workers')
                delivery['legacyCompatibility'] = offline_legacy_contract(ssh, previous['imageId'], release, suffix, old_api)
                current_api = document(ssh)
                if current_api['paths'] != old_api['paths'] or migrations(finance)[-1] != ('9', 1):
                    raise AssertionError('Current HTTP contract/V9 retention differs')
                delivery['checks'].append('legacy eb2c66e immutable artifact checked in never-started network-none container only; current actual OpenAPI/UI unchanged and V9 retained')
                target_retry(ssh, release, 'finance')
                wait_for_discovery(ssh, ('finance',))
                env = effective_env(ssh, CONTAINER)
                for key in ('XXL_JOB_ENABLED', 'RAY_ROCKETMQ_REFUND_CONSUMER_ENABLED', 'RAY_ROCKETMQ_FINANCE_PRODUCER_ENABLED', 'SEATA_ENABLED', 'SPRING_CLOUD_NACOS_DISCOVERY_ENABLED'):
                    if env.get(key) != current_env.get(key):
                        raise AssertionError('Current finance participation configuration was not restored: ' + key)
                if env.get('RAY_ROCKETMQ_REFUND_CONSUMER_ENABLED', '').lower() == 'true':
                    deadline = time.monotonic() + 60
                    while mq_connections(classpath, broker_port, mq_credential) == 0:
                        if time.monotonic() >= deadline:
                            raise AssertionError('Current refund consumer did not restore')
                        time.sleep(2)
                if env.get('XXL_JOB_ENABLED', '').lower() == 'true':
                    with forward(ssh, container_ip(ssh, CONTAINER), int(env.get('XXL_JOB_EXECUTOR_PORT', '9995'))) as job_port:
                        call = urllib.request.Request(f'http://127.0.0.1:{job_port}/beat', data=b'{}', method='POST', headers={'Content-Type':'application/json','XXL-JOB-ACCESS-TOKEN':env['XXL_JOB_ACCESS_TOKEN']})
                        with urllib.request.urlopen(call, timeout=20) as response:
                            if json.load(response).get('code') != 200:
                                raise AssertionError('Current XXL executor did not restore')
                restore_jobs(root, jobs)
                delivery['originalFinanceScheduleStatesRestored'] = True
                final_api = document(ssh)
                if final_api['paths'] != current_api['paths']:
                    raise AssertionError('Restored normal finance contract differs')
                delivery['isolation'] = final_isolation(ssh, image, untouched)
                delivery['postVerificationDisk'] = disk_check(ssh)
                delivery['checks'].append('current image restored original workers/consumer/XXL schedules only after zero fixtures;23 healthy, unrelated IDs unchanged, read-only root and onlyGateway18080')
                delivery['allPassed'] = True
                delivery['flywayHistory'] = migrations(finance)
            except BaseException as primary:
                secondary = []
                # Keep schedules paused while restoring the new image, never a legacy worker.
                if maintenance:
                    try:
                        pause_jobs(root)
                    except Exception as error:
                        secondary.append('pause-schedules:' + type(error).__name__)
                try:
                    cleanup_owned_if_safe(finance, fixtures, cleanup_permitted, delivery)
                except Exception as error:
                    secondary.append('owned-fixture-cleanup:' + type(error).__name__)
                if maintenance and migration_permitted:
                    try:
                        target_retry(ssh, current_quiet, 'finance')
                        assert_quiesced(ssh)
                        delivery['failureRecovery'] = 'current-image-workers-disabled'
                    except Exception as error:
                        secondary.append('current-image-recovery:' + type(error).__name__)
                        try:
                            capture(ssh, 'docker stop ' + CONTAINER)
                            delivery['failureRecovery'] = 'finance-stopped'
                        except Exception as stop_error:
                            secondary.append('finance-stop:' + type(stop_error).__name__)
                elif maintenance:
                    # Starting the new image would run V9 before the in-flight gates passed.
                    try:
                        capture(ssh, 'docker stop ' + CONTAINER)
                        delivery['failureRecovery'] = ('finance-stopped-after-routing-isolation-failure'
                            if routing_isolation_failed else 'finance-stopped-before-safe-migration')
                    except Exception as stop_error:
                        secondary.append('finance-stop:' + type(stop_error).__name__)
                delivery['firstError'] = {'type': type(primary).__name__, 'message': str(primary)[:800]}
                delivery['firstError']['notes'] = list(getattr(primary, '__notes__', ()))
                delivery['secondaryErrors'] = secondary
                delivery['verifiedAt'] = datetime.now(timezone.utc).isoformat()
                write_json(ROOT / f'docs/verification/finance-execution-lease-clock-attempt-{sha[:7]}-{suffix}.json', delivery)
                for message in secondary:
                    attach_note(primary, message)
                raise
            finally:
                finance.close()
                root.close()
        delivery.update(verifiedAt=datetime.now(timezone.utc).isoformat(), databaseMigration='V9',
            deployedOpenApiVerified=True, quiescedCompatibilityCheck=True, workerRollbackVerified=False,
            publishedPorts=[18080], notVerified=['old worker rollback after V9 (explicitly unsupported)',
                'real external payment/refund/settlement channel', 'process kill during external call',
                'power failure', 'multi-instance channel execution',
                'next_retry_at and other business timestamp timezone semantics', 'full stage21 parity', 'TLS'])
        current = {**previous, 'gitSha': sha, 'imageId': image, 'release': release,
            'verifiedAt': delivery['verifiedAt'], 'databaseMigration': 'V9',
            'flywayVersions': [str(number) for number in range(1, 10)],
            'latestVerificationEvidence': 'docs/verification/finance-execution-lease-clock.json',
            'executionLeaseDatabaseClockVerified': True, 'deployedOpenApiVerified': True,
            'quiescedCompatibilityCheck': True, 'workerRollbackVerified': False}
        current.pop('rollbackVerified', None)
        with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/finance-verified.json', 'w') as stream:
            stream.write(json.dumps(current, ensure_ascii=False, indent=2))
        write_json(ROOT / 'docs/verification/finance-execution-lease-clock.json', delivery)
        write_json(ROOT / 'docs/verification/finance-deployment.json', current)
        write_json(ROOT / 'docs/openapi/finance-deployed.json', final_api)
        print(json.dumps({'gitSha': sha, 'allPassed': True, 'checks': len(delivery['checks']),
                          'fixturesRemaining': 0, 'imageId': image}, indent=2))


if __name__ == '__main__':
    main()
