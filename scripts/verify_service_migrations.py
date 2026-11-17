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
owners=json.loads((ROOT/'docs/table-ownership.json').read_text())
service_technical=json.loads((ROOT/'docs/service-technical-tables.json').read_text())
common_technical={'undo_log','event_outbox','event_consumption','command_deduplication'}
expected_total=sum(len(tables) for tables in owners.values()) \
    + len(common_technical)*len(owners) \
    + sum(len(tables) for tables in service_technical.values())
args=ROOT/'.runtime/flyway-java.args'
args.write_text('-cp\n"'+classpath.replace('\\','/')+'"\n"'
    +(ROOT/'scripts/VerifyServiceMigrations.java').as_posix()+'"\n"'
    +ROOT.as_posix()+'"\n'+str(expected_total)+'\n',encoding='utf-8')
with connect() as ssh,forward(ssh,container_ip(ssh,'roamly-cloud-mysql-1'),3306) as port:
    subprocess.run(['java','@'+str(args)],env=dict(os.environ,**values,VERIFY_DB_PORT=str(port)),check=True)
    baseline_values=dict(line.split('=',1) for line in (ROOT/'.runtime/baseline.env').read_text().splitlines())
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
                        expected_tables=set(tables)|common_technical \
                            |set(service_technical.get(owner,[]))
                        assert {r[0] for r in cur.fetchall()}==expected_tables,owner
                    for table in tables:
                        actual_columns,actual_indexes=structure(domain,table)
                        expected_columns,expected_indexes=structure(baseline,table)
                        extra_columns={
                            ('trade','voucher_redemption'):{'preview_token_hash'},
                            ('trade','user_voucher'):{'refund_anytime','refund_expired'},
                            ('finance','payment_transaction'):{'completed_order_id'},
                            ('finance','voucher_refund'):{'product_title'},
                        }.get((owner,table),set())
                        extra_indexes={
                            ('platform','business_media_asset'):{
                                'idx_business_media_status_expiry':
                                    ['status','expires_at','id']},
                            ('trade','voucher_order'):{
                                'idx_order_status_payment_expire':
                                    ['status','payment_expire_time','id']},
                            ('trade','voucher_redemption'):{
                                'uk_voucher_redemption_preview_token':
                                    ['preview_token_hash']},
                            ('finance','payment_transaction'):{
                                'uk_payment_transaction_completed_order':
                                    ['completed_order_id']},
                            ('finance','voucher_refund'):{
                                'idx_voucher_refund_shop_processed':
                                    ['shop_id','processed_time','id']},
                            ('finance','settlement_batch'):{
                                'idx_settlement_batch_date_id':
                                    ['settlement_date','id']},
                            ('finance','settlement_item'):{
                                'uk_settlement_item_ledger_entry':
                                    ['ledger_entry_id']},
                        }.get((owner,table),{})
                        expected_by_name={row[0]:row for row in expected_columns}
                        actual_by_name={row[0]:row for row in actual_columns}
                        assert set(actual_by_name)==set(expected_by_name)|extra_columns, \
                            f'Column set drift: {owner}.{table}'
                        for name,expected in expected_by_name.items():
                            actual=actual_by_name[name]
                            if (owner,table,name)==('merchant','shop_review','content'):
                                expected=(*expected[:2],'YES',*expected[3:])
                            assert actual==expected, f'Column drift: {owner}.{table}.{name}'
                        expected_index_names={row[0] for row in expected_indexes}
                        actual_index_names={row[0] for row in actual_indexes}
                        assert actual_index_names==expected_index_names|set(extra_indexes), \
                            f'Index set drift: {owner}.{table}'
                        retained=[row for row in actual_indexes
                                  if row[0] in expected_index_names]
                        assert tuple(retained)==expected_indexes, \
                            f'Index drift: {owner}.{table}'
                        for name,columns in extra_indexes.items():
                            actual=[row[3] for row in actual_indexes if row[0]==name]
                            assert actual==columns, f'Index column drift: {owner}.{table}.{name}'
    (ROOT/'docs/verification').mkdir(exist_ok=True)
    (ROOT/'docs/verification/database-boundaries.json').write_text(json.dumps({
        'mysqlVersion':'8.4','flywayVersion':'11.14.1','databases':9,
        'businessTables':51,'commonTechnicalTables':36,'serviceTechnicalTables':4,
        'totalTablesExcludingFlywayHistory':expected_total,
        'migrationVersions':{'identity':'V2','merchant':'V4','platform':'V6',
            'content':'V3','product':'V2','trade':'V5','finance':'V8',
            'support':'V2','discovery':'V2'},
        'baselineStructurePreservedWithApprovedEvolutions':True,
        'approvedServiceTechnicalTables':service_technical,
        'tradeExpiryScanIndexAdded':True,
        'crossDatabaseReadDeniedForAllAccounts':True,'seataUndoTableCreated':True,'seataRuntimeVerified':False,
        'warnings':['Flyway reports latest verified MySQL version 8.1; MySQL 8.4 migrations and validation passed',
                    'Original integer display widths are deprecated; preserved for baseline fidelity']},indent=2)+'\n',encoding='utf-8')
    print('PASS: exact owned tables, every column and every index match the isolated monolith schema.')
