"""Capture real monolith responses using fresh, isolated VM dependencies; never rebuild a database."""
import contextlib
import hashlib
import json
import os
from pathlib import Path
import re
import socket
import subprocess
import time
import urllib.request
import urllib.error
import xml.etree.ElementTree as ET
import pymysql
from remote import connect
from vm_tunnel import forward, container_ip

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT.parent / 'Roamly'
BASELINE = ROOT / 'docs/baseline'
STATE = ROOT / '.runtime'


def capture(security_only=False, profile_only=False, admin_security_only=False, admin_query_only=False,
            audit_only=False, admin_audit_only=False, merchant_auth_only=False, merchant_account_only=False,
            merchant_location_only=False, business_media_only=False, merchant_application_only=False,
            merchant_application_admin_query_only=False, merchant_application_review_only=False,
            merchant_avatar_only=False, merchant_staff_only=False,
            merchant_shop_governance_only=False, merchant_review_only=False):
    sha = subprocess.check_output(['git', '-C', str(SOURCE), 'rev-parse', 'HEAD'], text=True).strip()
    assert sha.startswith('61530c8'), 'Baseline source changed'
    assert not subprocess.check_output(['git','-C',str(SOURCE),'status','--porcelain'],text=True).strip()
    secrets = dict(line.split('=', 1) for line in (STATE/'baseline.env').read_text().splitlines() if '=' in line)
    with connect() as ssh, contextlib.ExitStack() as stack:
        dbport = stack.enter_context(forward(ssh, container_ip(ssh, 'roamly-baseline-mysql-1'), 3306))
        redisport = stack.enter_context(forward(ssh, container_ip(ssh, 'roamly-baseline-redis-1'), 6379))
        db = stack.enter_context(pymysql.connect(host='127.0.0.1', port=dbport, user='root',
            password=secrets['MYSQL_ROOT_PASSWORD'], database='roamly_baseline', charset='utf8mb4',
            client_flag=pymysql.constants.CLIENT.MULTI_STATEMENTS, autocommit=True))
        with db.cursor() as cur:
            cur.execute('SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()')
            count = cur.fetchone()[0]
            if count == 0:
                schema = (SOURCE/'ray-server/src/main/resources/schema-init.sql').read_text(encoding='utf-8-sig')
                creates = re.findall(r'CREATE TABLE\s+`[^`]+`\s*\(.*?\)\s*ENGINE\s*=.*?;',schema,re.S)
                assert len(creates) == 51
                for sql in creates: cur.execute(sql)
                seed = (SOURCE/'ray-server/src/main/resources/seed-dev.sql').read_text(encoding='utf-8-sig')
                assert not re.search(r'(?im)^\s*(?:DELETE|TRUNCATE|DROP TABLE|USE)\b',seed)
                cur.execute(seed)
                while cur.nextset(): pass
                (STATE/'baseline-initialized.json').write_text(json.dumps({'sourceCommit':sha,'tables':51}))
            elif count != 51 or not (STATE/'baseline-initialized.json').exists():
                raise RuntimeError('Nonempty unknown baseline database; refusing initialization or reset')

        report = SOURCE/'ray-server/target/surefire-reports/TEST-com.ray.shared.contract.ControllerMappingContractTest.xml'
        props = {p.attrib['name']:p.attrib['value'] for p in ET.parse(report).findall('./properties/property')}
        with socket.socket() as sock:
            sock.bind(('127.0.0.1',0)); port = sock.getsockname()[1]
        args = STATE/'baseline-java.args'
        args.write_text('-cp\n"'+props['java.class.path'].replace('\\','/')+'"\n"'+
            (ROOT/'scripts/BaselineApplication.java').as_posix()+'"\n', encoding='utf-8')
        env = dict(os.environ, SPRING_PROFILES_ACTIVE='test', SPRING_CONFIG_IMPORT='',
            DB_HOST='127.0.0.1', DB_PORT=str(dbport), DB_NAME='roamly_baseline', DB_USERNAME='root',
            DB_PASSWORD=secrets['MYSQL_ROOT_PASSWORD'], DB_ALLOW_PUBLIC_KEY_RETRIEVAL='true',
            REDIS_HOST='127.0.0.1',REDIS_PORT=str(redisport),REDIS_PASSWORD='',TEST_REDIS_DATABASE='15',
            SERVER_PORT=str(port),SERVER_ADDRESS='127.0.0.1',SPRING_SQL_INIT_MODE='never',
            TEST_OBJECT_STORAGE_ROOT=str(STATE/'baseline-objects'),MEDIA_STORAGE_ROOT=str(STATE/'baseline-media'))
        if merchant_application_admin_query_only or merchant_application_review_only:
            seed_object = STATE/'baseline-objects/seed/onboarding/license/application-3-license.png'
            seed_object.parent.mkdir(parents=True, exist_ok=True)
            seed_object.write_bytes(b'\x89PNG\r\n\x1a\n' + bytes(535))
        log = stack.enter_context((STATE/'baseline-runtime.log').open('w',encoding='utf-8'))
        app = subprocess.Popen(['java','@'+str(args)],cwd=ROOT,env=env,stdout=log,stderr=subprocess.STDOUT)
        stack.callback(lambda: app.wait(timeout=30))
        stack.callback(app.terminate)
        base = f'http://127.0.0.1:{port}'
        def request(method,path,body=None,token=None,expected=200,headers=None):
            h = {'Content-Type':'application/json', **(headers or {})}
            if token: h['Authorization']='Bearer '+token
            req = urllib.request.Request(base+path,data=None if body is None else json.dumps(body).encode(),headers=h,method=method)
            try: response = urllib.request.urlopen(req,timeout=30)
            except urllib.error.HTTPError as error: response = error
            raw = response.read().decode()
            value = json.loads(raw) if raw else None
            if expected is None: return response.status, value
            if response.status != expected: raise AssertionError(f'{method} {path}: expected {expected}, got {response.status}; code={value.get("code") if isinstance(value,dict) else None}')
            return value
        def request_content(method,path,token=None,expected=200):
            headers = {'Authorization':'Bearer '+token} if token else {}
            req = urllib.request.Request(base+path,headers=headers,method=method)
            try: response = urllib.request.urlopen(req,timeout=30)
            except urllib.error.HTTPError as error: response = error
            with response:
                raw=response.read(); status=response.status
                response_headers={key.lower():value for key,value in response.headers.items()}
            if status != expected: raise AssertionError(f'{method} {path}: expected {expected}, got {status}')
            value=json.loads(raw) if response_headers.get('content-type','').startswith('application/json') else raw
            return value,response_headers
        for _ in range(90):
            if app.poll() is not None: raise RuntimeError('Baseline startup failed; inspect ignored runtime log')
            try:
                api=request('GET','/v3/api-docs'); break
            except (OSError,AssertionError): time.sleep(1)
        else: raise RuntimeError('Baseline startup timed out')
        assert len([m for p in api['paths'].values() for m in p if m in {'get','post','put','patch','delete'}]) == 214
        if (security_only or profile_only or admin_security_only or admin_query_only or audit_only
                or admin_audit_only or merchant_auth_only or merchant_account_only or merchant_location_only
                or business_media_only or merchant_application_only or merchant_application_admin_query_only
                or merchant_application_review_only or merchant_avatar_only or merchant_staff_only
                or merchant_shop_governance_only or merchant_review_only):
            if merchant_review_only:
                from merchant_review_scenarios import exercise
                evidence_name = 'merchant-review-samples.json'
            elif merchant_shop_governance_only:
                from merchant_shop_governance_scenarios import exercise
                evidence_name = 'merchant-shop-governance-samples.json'
            elif merchant_staff_only:
                from merchant_staff_scenarios import exercise
                evidence_name = 'merchant-staff-samples.json'
            elif merchant_avatar_only:
                from merchant_avatar_scenarios import exercise
                evidence_name = 'merchant-avatar-samples.json'
            elif merchant_application_review_only:
                from merchant_application_review_scenarios import exercise
                evidence_name = 'merchant-application-review-samples.json'
            elif merchant_application_admin_query_only:
                from merchant_application_admin_query_scenarios import exercise
                evidence_name = 'merchant-application-admin-query-samples.json'
            elif merchant_application_only:
                from merchant_application_scenarios import exercise
                evidence_name = 'merchant-application-samples.json'
            elif business_media_only:
                from business_media_scenarios import exercise
                evidence_name = 'business-media-samples.json'
            elif merchant_location_only:
                from merchant_location_scenarios import exercise
                evidence_name = 'merchant-location-samples.json'
            elif merchant_account_only:
                from merchant_account_scenarios import exercise
                evidence_name = 'merchant-account-samples.json'
            elif merchant_auth_only:
                from merchant_auth_scenarios import exercise
                evidence_name = 'merchant-auth-samples.json'
            elif admin_audit_only:
                from identity_admin_audit_scenarios import exercise
                evidence_name = 'identity-admin-audit-samples.json'
            elif audit_only:
                from platform_audit_scenarios import exercise
                evidence_name = 'platform-audit-samples.json'
            elif admin_query_only:
                from identity_admin_query_scenarios import exercise
                evidence_name = 'identity-admin-query-samples.json'
            elif admin_security_only:
                from identity_admin_security_scenarios import exercise
                evidence_name = 'identity-admin-security-samples.json'
            elif profile_only:
                from identity_profile_scenarios import exercise
                evidence_name = 'identity-profile-samples.json'
            else:
                from identity_security_scenarios import exercise
                evidence_name = 'identity-security-samples.json'
            if business_media_only or merchant_application_only or merchant_avatar_only:
                cases = exercise(base)
            else:
                cases = exercise(request, db, request_content=request_content) if merchant_application_admin_query_only else (
                    exercise(request, db) if (admin_security_only or admin_query_only or audit_only
                    or admin_audit_only or merchant_application_review_only or merchant_staff_only
                    or merchant_shop_governance_only or merchant_review_only) else exercise(request))
            result = {'sourceCommit':sha,'kind':'REAL_MONOLITH_ISOLATED_MYSQL_REDIS',
                      'scheduledJobsEnabled':False,'cases':cases}
            (BASELINE/evidence_name).write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
            print(f'PASS: {len(cases)} real monolith cases in {evidence_name}; no tokens or phones retained.')
            return
        (BASELINE/'openapi-runtime.json').write_text(json.dumps(api,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
        cases=[]
        def record(name,method,path,**kwargs):
            value=request(method,path,**kwargs)
            cases.append({'name':name,'method':method,'path':path,'status':kwargs.get('expected',200),'response':value})
            return value
        record('public-cities','GET','/v1/cities')
        record('public-shop-types','GET','/v1/shop-types')
        record('consumer-unauthenticated','GET','/v1/users/me',expected=401)
        record('invalid-sms-request','POST','/v1/auth/sms-codes',body={'phone':'invalid','scene':'LOGIN'},expected=400)
        request('POST','/v1/auth/sms-codes',{'phone':'13686869696','scene':'LOGIN'},expected=204)
        consumer=request('POST','/v1/auth/sessions',{'phone':'13686869696','code':'123456'})['data']['accessToken']
        request('POST','/v1/merchant/auth/sms-codes',{'phone':'13900000001','scene':'LOGIN'},expected=204)
        merchant=request('POST','/v1/merchant/auth/login',{'phone':'13900000001','code':'123456'})['data']['accessToken']
        admin=request('POST','/v1/admin/auth/login',{'username':'admin','password':'Roamly123'})['data']['token']
        record('consumer-self','GET','/v1/users/me',token=consumer)
        record('merchant-token-in-consumer-domain','GET','/v1/users/me',token=merchant,expected=401)
        record('consumer-token-in-admin-domain','GET','/v1/admin/users',token=consumer,expected=401)
        record('consumer-token-in-merchant-domain','GET','/v1/merchant/auth/me',token=consumer,expected=401)
        record('public-product','GET','/v1/voucher-products/3001')
        record('seed-user-purchase-limit','POST','/v1/voucher-products/3001/order-confirmations',body={'quantity':1},token=consumer,expected=409)
        record('admin-finance-summary','GET','/v1/admin/finance/summary',token=admin)
        phone='137'+str(time.time_ns())[-8:]
        request('POST','/v1/auth/sms-codes',{'phone':phone,'scene':'REGISTRATION'},expected=204)
        buyer=request('POST','/v1/auth/registrations',{'phone':phone,'code':'123456',
            'password':'Baseline123','confirmPassword':'Baseline123'})['data']['accessToken']
        record('order-confirmation','POST','/v1/voucher-products/3002/order-confirmations',body={'quantity':1},token=buyer)
        order=record('create-order','POST','/v1/voucher-products/3002/orders',body={'quantity':1},token=buyer,
            expected=201,headers={'Idempotency-Key':'baseline-order-001'})
        order_id=order['data']['id']
        assert isinstance(order_id,str)
        duplicate=record('repeat-order','POST','/v1/voucher-products/3002/orders',body={'quantity':1},token=buyer,
            expected=201,headers={'Idempotency-Key':'baseline-order-001'})
        assert duplicate['data']['id']==order_id
        record('idempotency-fingerprint-conflict','POST','/v1/voucher-products/3002/orders',body={'quantity':2},token=buyer,
            expected=409,headers={'Idempotency-Key':'baseline-order-001'})
        payment_path=f'/v1/users/me/orders/{order_id}/payments'
        paid=record('pay-order','POST',payment_path,body={'scenario':'MOCK_SUCCESS'},token=buyer,
            headers={'Idempotency-Key':'baseline-payment-001'})
        assert paid['data']['status']=='SUCCEEDED'
        again=record('repeat-payment','POST',payment_path,body={'scenario':'MOCK_SUCCESS'},token=buyer,
            headers={'Idempotency-Key':'baseline-payment-001'})
        assert paid==again
        record('order-ownership-hidden','GET',f'/v1/users/me/orders/{order_id}',token=consumer,expected=404)
        record('issued-vouchers','GET','/v1/users/me/vouchers',token=buyer)
        with db.cursor() as cur:
            cur.execute('SELECT COUNT(*) FROM user_voucher WHERE order_id=%s',(order_id,)); assert cur.fetchone()[0]==1
            cur.execute("SELECT COUNT(*),SUM(amount) FROM fund_ledger_entry WHERE order_id=%s AND entry_type='PAYMENT_FROZEN'",(order_id,))
            rows,amount=cur.fetchone(); assert rows==1 and int(amount)==paid['data']['amount']
        # Never persist live sessions, passwords or identifiable phones in checked-in evidence.
        def redact(value,key=''):
            if any(word in key.lower() for word in ('token','password','phone')): return '<redacted>'
            if isinstance(value,dict): return {k:redact(v,k) for k,v in value.items()}
            if isinstance(value,list): return [redact(v) for v in value]
            return value
        result={'sourceCommit':sha,'kind':'REAL_MONOLITH_ISOLATED_MYSQL_REDIS','scheduledJobsEnabled':False,
                'fullBusinessParityVerified':False,'cases':redact(cases)}
        (BASELINE/'runtime-samples.json').write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
        print(f'Captured real OpenAPI 214 operations and {len(cases)} business/auth responses; sessions not persisted.')


if __name__ == '__main__':
    import argparse
    parser = argparse.ArgumentParser()
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument('--security-only',action='store_true')
    mode.add_argument('--profile-only',action='store_true')
    mode.add_argument('--admin-security-only',action='store_true')
    mode.add_argument('--admin-query-only',action='store_true')
    mode.add_argument('--audit-only',action='store_true')
    mode.add_argument('--admin-audit-only',action='store_true')
    mode.add_argument('--merchant-auth-only',action='store_true')
    mode.add_argument('--merchant-account-only',action='store_true')
    mode.add_argument('--merchant-location-only',action='store_true')
    mode.add_argument('--business-media-only',action='store_true')
    mode.add_argument('--merchant-application-only',action='store_true')
    mode.add_argument('--merchant-application-admin-query-only',action='store_true')
    mode.add_argument('--merchant-application-review-only',action='store_true')
    mode.add_argument('--merchant-avatar-only',action='store_true')
    mode.add_argument('--merchant-staff-only',action='store_true')
    mode.add_argument('--merchant-shop-governance-only',action='store_true')
    mode.add_argument('--merchant-review-only',action='store_true')
    args = parser.parse_args()
    capture(args.security_only, args.profile_only, args.admin_security_only, args.admin_query_only,
            args.audit_only, args.admin_audit_only, args.merchant_auth_only, args.merchant_account_only,
            args.merchant_location_only, args.business_media_only, args.merchant_application_only,
            args.merchant_application_admin_query_only, args.merchant_application_review_only,
            args.merchant_avatar_only, args.merchant_staff_only, args.merchant_shop_governance_only,
            args.merchant_review_only)
