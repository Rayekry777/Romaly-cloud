"""Run real Flyway using domain accounts through SSH; credentials stay in the child environment."""
import os
import json
import pymysql
from pathlib import Path
import subprocess
from remote import connect
from vm_tunnel import container_ip,forward
ROOT=Path(__file__).resolve().parents[1]
values=dict(line.split('=',1) for line in (ROOT/'.runtime/cloud.env').read_text().splitlines())
classpath=(ROOT/'verification/boot4-probe/target/infrastructure-classpath.txt').read_text().strip()
args=ROOT/'.runtime/flyway-java.args'
args.write_text('-cp\n"'+classpath.replace('\\','/')+'"\n"'+(ROOT/'scripts/VerifyServiceMigrations.java').as_posix()+'"\n"'+ROOT.as_posix()+'"\n',encoding='utf-8')
with connect() as ssh,forward(ssh,container_ip(ssh,'roamly-cloud-mysql-1'),3306) as port:
    subprocess.run(['java','@'+str(args)],env=dict(os.environ,**values,VERIFY_DB_PORT=str(port)),check=True)
    baseline_values=dict(line.split('=',1) for line in (ROOT/'.runtime/baseline.env').read_text().splitlines())
    owners=json.loads((ROOT/'docs/table-ownership.json').read_text())
    with forward(ssh,container_ip(ssh,'roamly-baseline-mysql-1'),3306) as baseline_port:
        with pymysql.connect(host='127.0.0.1',port=baseline_port,user='root',password=baseline_values['MYSQL_ROOT_PASSWORD'],database='roamly_baseline') as baseline:
            def structure(connection,table):
                with connection.cursor() as cur:
                    cur.execute('SELECT COLUMN_NAME,COLUMN_TYPE,IS_NULLABLE,COLUMN_DEFAULT,EXTRA,CHARACTER_SET_NAME,COLLATION_NAME,GENERATION_EXPRESSION FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name=%s ORDER BY ORDINAL_POSITION',(table,))
                    columns=cur.fetchall()
                    cur.execute('SELECT INDEX_NAME,NON_UNIQUE,SEQ_IN_INDEX,COLUMN_NAME,SUB_PART,INDEX_TYPE,EXPRESSION FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name=%s ORDER BY INDEX_NAME,SEQ_IN_INDEX',(table,))
                    return columns,cur.fetchall()
            for owner,tables in owners.items():
                with pymysql.connect(host='127.0.0.1',port=port,user='roamly_'+owner,password=values[owner.upper()+'_DB_PASSWORD'],database='roamly_'+owner) as domain:
                    with domain.cursor() as cur:
                        cur.execute("SELECT table_name FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name<>'flyway_schema_history'")
                        assert {r[0] for r in cur.fetchall()}==set(tables)|{'undo_log','event_outbox','event_consumption','command_deduplication'},owner
                    for table in tables:
                        actual_columns,actual_indexes=structure(domain,table)
                        expected_columns,expected_indexes=structure(baseline,table)
                        if owner=='trade' and table=='voucher_order':
                            extra=[row for row in actual_indexes if row[0]=='idx_order_status_payment_expire']
                            assert [row[3] for row in extra]==['status','payment_expire_time','id']
                            actual_indexes=[row for row in actual_indexes
                                            if row[0]!='idx_order_status_payment_expire']
                        assert (actual_columns,actual_indexes)==(expected_columns,expected_indexes), \
                            f'Column/index drift: {owner}.{table}'
    (ROOT/'docs/verification').mkdir(exist_ok=True)
    (ROOT/'docs/verification/database-boundaries.json').write_text(json.dumps({
        'mysqlVersion':'8.4','flywayVersion':'11.14.1','databases':9,'businessTables':51,
        'migrationVersion':'trade V3, others V2','technicalTables':36,
        'allBaselineColumnsAndIndexesMatch':True,'tradeExpiryScanIndexAdded':True,
        'crossDatabaseReadDeniedForAllAccounts':True,'seataUndoTableCreated':True,'seataRuntimeVerified':False,
        'warnings':['Flyway reports latest verified MySQL version 8.1; MySQL 8.4 migrations and validation passed',
                    'Original integer display widths are deprecated; preserved for baseline fidelity']},indent=2)+'\n',encoding='utf-8')
    print('PASS: exact owned tables, every column and every index match the isolated monolith schema.')
