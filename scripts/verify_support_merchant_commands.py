"""Verify merchant support create, message cursor and reply parity on the VM."""
import json
import secrets
import urllib.request

import pymysql

from remote import REMOTE_ROOT
from verify_support_consumer_read import (
    PASSWORD_HASH, capture, post, request, request_body,
    request_body_status, verify_refs, wait_healthy)
from vm_tunnel import container_ip, forward


def verify(ssh):
    """Exercise shop-owned context, account isolation and local atomic writes."""
    suffix = str(secrets.randbelow(10**8)).zfill(8)
    base = 9_720_000_000 + int(suffix) * 50
    shop_ids = [base + 1, base + 2]
    account_ids = [base + 11, base + 12]
    phones = ['130' + suffix, '131' + suffix]
    order_ids = [base + 101, base + 102, base + 103]
    voucher_ids = [base + 111, base + 112]
    redemption_id = base + 121
    refund_ids = [base + 131, base + 132, base + 133]
    attachment_ids = [base + 201, base + 202, base + 203]
    marker = '商户客服命令验收-' + suffix
    tokens = []
    created_ticket_ids = []
    checks = []
    trade_stopped = False
    finance_stopped = False
    support_api = None

    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        core = dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                    if '=' in line)

    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-support-1'), 8080) as support_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-trade-1'), 8080) as trade_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-finance-1'), 8080) as finance_port:
        args = dict(host='127.0.0.1', port=mysql_port, autocommit=True,
                    charset='utf8mb4')
        merchant = pymysql.connect(**args, user='roamly_merchant',
            password=core['MERCHANT_DB_PASSWORD'], database='roamly_merchant')
        trade = pymysql.connect(**args, user='roamly_trade',
            password=core['TRADE_DB_PASSWORD'], database='roamly_trade')
        finance = pymysql.connect(**args, user='roamly_finance',
            password=core['FINANCE_DB_PASSWORD'], database='roamly_finance')
        support = pymysql.connect(**args, user='roamly_support',
            password=core['SUPPORT_DB_PASSWORD'], database='roamly_support')
        try:
            with merchant.cursor() as cursor:
                for index, shop_id in enumerate(shop_ids):
                    cursor.execute('''INSERT INTO shop(
                        id,name,type_id,address,x,y,sold,comments,score,status,
                        source_application_id,business_hours_json,activated_at,version)
                        VALUES(%s,%s,1,'客服命令验收路1号',120.1,30.2,0,0,50,
                        'ACTIVE',%s,'{}',NOW(),0)''',
                        (shop_id, marker + '-门店' + str(index), shop_id))
                cursor.executemany('''INSERT INTO merchant_account(
                    id,phone,password_hash,nickname,role,status,shop_id,version)
                    VALUES(%s,%s,%s,%s,%s,'ACTIVE',%s,0)''', [
                        (account_ids[0], phones[0], PASSWORD_HASH, marker + '-主账号',
                         'TENANT', shop_ids[0]),
                        (account_ids[1], phones[1], PASSWORD_HASH, marker + '-同店账号',
                         'MANAGER', shop_ids[0])])
            for phone in phones:
                tokens.append(post('/v1/merchant/auth/password-sessions', {
                    'phone': phone, 'password': 'Roamly123'})['data']['accessToken'])

            with trade.cursor() as cursor:
                order_facts = [
                    (order_ids[0], shop_ids[0], marker + '-主链路'),
                    (order_ids[1], shop_ids[1], marker + '-外店链路'),
                    (order_ids[2], shop_ids[0], marker + '-同店异链路')]
                for index, (order_id, shop_id, title) in enumerate(order_facts):
                    cursor.execute('''INSERT INTO voucher_order(
                        id,user_id,product_id,shop_id,product_title,unit_price,
                        quantity,total_amount,merchant_subsidy_amount,
                        platform_discount_amount,pay_amount,order_source,deal_channel,
                        status,idempotency_key,request_fingerprint,pay_time)
                        VALUES(%s,%s,%s,%s,%s,1000,1,1000,100,200,700,
                        'ROAMLY','DIRECT','PAID',%s,%s,NOW())''',
                        (order_id, base + 501 + index, base + 601 + index, shop_id,
                         title, 'merchant-support-order-' + suffix + '-' + str(index),
                         ('a' if index == 0 else 'b' if index == 1 else 'c') * 64))
                for index, (voucher_id, order_id, shop_id) in enumerate((
                        (voucher_ids[0], order_ids[0], shop_ids[0]),
                        (voucher_ids[1], order_ids[1], shop_ids[1]))):
                    code = 'MSUPPORT-' + suffix + '-' + str(index)
                    cursor.execute('''INSERT INTO user_voucher(
                        id,user_id,order_id,sequence_no,product_id,shop_id,
                        voucher_code,voucher_code_last4,total_use_count,
                        remaining_use_count,sale_amount,merchant_subsidy_amount,
                        platform_discount_amount,customer_paid_amount,status,
                        valid_begin_time,expire_time,use_time)
                        VALUES(%s,%s,%s,1,%s,%s,%s,%s,1,0,1000,100,200,700,
                        'USED',DATE_SUB(NOW(),INTERVAL 1 DAY),
                        DATE_ADD(NOW(),INTERVAL 1 DAY),NOW())''',
                        (voucher_id, base + 501 + index, order_id, base + 601 + index,
                         shop_id, code, code[-4:]))
                cursor.execute('''INSERT INTO voucher_redemption(
                    id,voucher_id,order_id,product_id,shop_id,merchant_account_id,
                    product_title,shop_name,operator_name,redemption_method,status,
                    sale_amount,merchant_subsidy_amount,platform_discount_amount,
                    customer_paid_amount,service_fee_base_amount,
                    service_fee_rate_bps,service_fee_amount,estimated_income_amount,
                    idempotency_key,redeemed_time)
                    VALUES(%s,%s,%s,%s,%s,%s,%s,%s,'验收人员','MANUAL_CODE',
                    'SUCCEEDED',1000,100,200,700,900,500,45,855,%s,NOW())''',
                    (redemption_id, voucher_ids[0], order_ids[0], base + 601,
                     shop_ids[0], account_ids[0], marker, marker + '-门店0',
                     'merchant-support-redemption-' + suffix))

            with finance.cursor() as cursor:
                refund_facts = [
                    (refund_ids[0], order_ids[0], shop_ids[0], voucher_ids[0]),
                    (refund_ids[1], order_ids[2], shop_ids[0], voucher_ids[0]),
                    (refund_ids[2], order_ids[1], shop_ids[1], voucher_ids[1])]
                for index, (refund_id, order_id, shop_id, voucher_id) in enumerate(refund_facts):
                    cursor.execute('''INSERT INTO voucher_refund(
                        id,voucher_id,order_id,user_id,shop_id,source,amount,status,
                        decision_status,execution_status,idempotency_key)
                        VALUES(%s,%s,%s,%s,%s,'CONSUMER',700,'PROCESSING',
                        'AUTO_APPROVED','WAITING_EXECUTION',%s)''',
                        (refund_id, voucher_id, order_id, base + 501 + index,
                         shop_id, 'merchant-support-refund-' + suffix + '-' + str(index)))

            create_path = '/v1/merchant/customer-service/tickets'
            created = request_body('POST', create_path, {
                'type': 'REFUND', 'subject': '  ' + marker + '-完整链路  ',
                'description': '  门店订单、券、退款和核销属于同一链路  ',
                'orderId': str(order_ids[0]), 'voucherId': str(voucher_ids[0]),
                'refundId': str(refund_ids[0]), 'redemptionId': str(redemption_id)
            }, tokens[0])['data']
            ticket_id = int(created['id'])
            created_ticket_ids.append(ticket_id)
            if created['applicantType'] != 'MERCHANT' \
                    or created['applicantId'] != str(account_ids[0]) \
                    or created['relatedShopId'] != str(shop_ids[0]) \
                    or created['status'] != 'OPEN' \
                    or len(created['messages']) != 1:
                raise AssertionError('Merchant create response differs')
            with support.cursor() as cursor:
                cursor.execute('''SELECT applicant_type,applicant_id,related_shop_id,
                    shop_id,order_id,voucher_id,refund_id,redemption_id,subject,
                    description,version FROM customer_service_ticket WHERE id=%s''',
                    (ticket_id,))
                fact = cursor.fetchone()
                cursor.execute('''SELECT sender_type,sender_id,visibility,message_type,
                    content FROM customer_service_message WHERE ticket_id=%s''',
                    (ticket_id,))
                message = cursor.fetchone()
            if fact != ('MERCHANT', account_ids[0], shop_ids[0], shop_ids[0],
                    order_ids[0], voucher_ids[0], refund_ids[0], redemption_id,
                    marker + '-完整链路', '门店订单、券、退款和核销属于同一链路', 0) \
                    or message != ('MERCHANT', account_ids[0], 'PUBLIC', 'TEXT',
                                   '门店订单、券、退款和核销属于同一链路'):
                raise AssertionError('Merchant create database facts differ')
            checks.append('shop-owned create commits ticket and initial public message')

            errors = [
                (request_body('POST', create_path, {'type': 'ORDER',
                    'subject': marker + '-外店订单', 'orderId': str(order_ids[1])},
                    tokens[0], 404), 'RELATED_RESOURCE_NOT_FOUND'),
                (request_body('POST', create_path, {'type': 'REFUND',
                    'subject': marker + '-外店退款', 'refundId': str(refund_ids[2])},
                    tokens[0], 404), 'RELATED_RESOURCE_NOT_FOUND'),
                (request_body('POST', create_path, {'type': 'REFUND',
                    'subject': marker + '-链路冲突', 'orderId': str(order_ids[0]),
                    'refundId': str(refund_ids[1])}, tokens[0], 400),
                    'RELATED_RESOURCE_MISMATCH')]
            if any(result.get('code') != expected for result, expected in errors):
                raise AssertionError('Merchant related-resource gate differs')
            checks.append('foreign-shop resources hide and same-shop chain mismatch rejects')

            with support.cursor() as cursor:
                cursor.execute('SELECT id FROM customer_service_message WHERE ticket_id=%s',
                               (ticket_id,))
                initial_message = cursor.fetchone()[0]
                cursor.executemany('''INSERT INTO customer_service_message(
                    id,ticket_id,sender_type,sender_id,visibility,message_type,
                    content) VALUES(%s,%s,'ADMIN',%s,%s,'TEXT',%s)''', [
                        (initial_message + 1, ticket_id, base + 900, 'PUBLIC', '公开答复'),
                        (initial_message + 2, ticket_id, base + 900, 'INTERNAL', '内部备注')])
            message_path = f'/v1/merchant/customer-service/tickets/{ticket_id}/messages'
            page = request('GET', message_path, tokens[0])['data']
            if [item['content'] for item in page['items']] != [
                    '门店订单、券、退款和核销属于同一链路', '公开答复']:
                raise AssertionError('Merchant public message visibility differs')
            with support.cursor() as cursor:
                cursor.execute('''SELECT reader_type,reader_id,last_read_message_id
                    FROM customer_service_read_cursor WHERE ticket_id=%s''', (ticket_id,))
                cursor_fact = cursor.fetchone()
            if cursor_fact != ('MERCHANT', account_ids[0], initial_message + 1):
                raise AssertionError('Merchant read cursor differs')
            conflict = request('GET', message_path + '?before_message_id=1&after_message_id=2',
                               tokens[0], 400)
            if conflict.get('code') != 'MESSAGE_CURSOR_CONFLICT':
                raise AssertionError('Merchant cursor conflict error differs')
            if request('GET', message_path, tokens[1], 404).get('code') != 'TICKET_NOT_FOUND':
                raise AssertionError('Same-shop account read was not hidden')
            checks.append('public cursor hides internal notes and advances per account')

            with support.cursor() as cursor:
                cursor.execute('''UPDATE customer_service_ticket SET status='WAITING_MERCHANT',
                    assignee_admin_id=%s,waiting_merchant_since=NOW(),version=1
                    WHERE id=%s''', (base + 900, ticket_id))
                cursor.execute('''INSERT INTO customer_service_attachment(
                    id,ticket_id,status,uploader_type,uploader_id,object_key,
                    bucket_name,original_filename,mime_type,byte_size,expires_at)
                    VALUES(%s,%s,'TEMPORARY','MERCHANT',%s,%s,'private',
                    'merchant-proof.png','image/png',128,DATE_ADD(NOW(),INTERVAL 1 DAY))''',
                    (attachment_ids[0], ticket_id, account_ids[0],
                     'support/' + suffix + '/merchant-proof'))
            reply = request_body('POST', message_path, {
                'content': '  已补充商户凭证  ',
                'attachmentIds': [str(attachment_ids[0])]
            }, tokens[0])['data']
            if reply['status'] != 'CLAIMED' or reply['unreadCount'] != 0:
                raise AssertionError('Merchant reply state wake-up differs')
            with support.cursor() as cursor:
                cursor.execute('''SELECT status,version,waiting_merchant_since
                    FROM customer_service_ticket WHERE id=%s''', (ticket_id,))
                ticket_fact = cursor.fetchone()
                cursor.execute('''SELECT sender_type,sender_id,visibility,content
                    FROM customer_service_message WHERE ticket_id=%s
                    AND sender_type='MERCHANT' ORDER BY id DESC LIMIT 1''', (ticket_id,))
                reply_fact = cursor.fetchone()
                cursor.execute('SELECT status,message_id FROM customer_service_attachment WHERE id=%s',
                               (attachment_ids[0],))
                attachment_fact = cursor.fetchone()
            if ticket_fact != ('CLAIMED', 2, None) \
                    or reply_fact != ('MERCHANT', account_ids[0], 'PUBLIC', '已补充商户凭证') \
                    or attachment_fact[0] != 'BOUND' or attachment_fact[1] is None:
                raise AssertionError('Merchant reply transaction facts differ')
            if request_body('POST', message_path, {'content': '越权回复'},
                            tokens[1], 404).get('code') != 'TICKET_NOT_FOUND':
                raise AssertionError('Same-shop account reply was not hidden')
            checks.append('waiting merchant reply wakes claimed ticket and binds attachment')

            with support.cursor() as cursor:
                cursor.executemany('''INSERT INTO customer_service_attachment(
                    id,ticket_id,status,uploader_type,uploader_id,object_key,
                    bucket_name,original_filename,mime_type,byte_size,expires_at)
                    VALUES(%s,%s,'TEMPORARY','MERCHANT',%s,%s,'private',
                    'rollback.png','image/png',128,DATE_ADD(NOW(),INTERVAL 1 DAY))''', [
                        (attachment_ids[1], ticket_id, account_ids[0],
                         'support/' + suffix + '/rollback-a'),
                        (attachment_ids[2], ticket_id, account_ids[1],
                         'support/' + suffix + '/rollback-b')])
                cursor.execute('SELECT version FROM customer_service_ticket WHERE id=%s',
                               (ticket_id,))
                version_before = cursor.fetchone()[0]
                cursor.execute('SELECT COUNT(*) FROM customer_service_message WHERE ticket_id=%s',
                               (ticket_id,))
                message_count_before = cursor.fetchone()[0]
            rollback = request_body('POST', message_path, {
                'content': '附件绑定失败应整体回滚',
                'attachmentIds': [str(attachment_ids[1]), str(attachment_ids[2])]
            }, tokens[0], 409)
            if rollback.get('code') != 'ATTACHMENT_BIND_CONFLICT':
                raise AssertionError('Merchant attachment conflict error differs')
            with support.cursor() as cursor:
                cursor.execute('SELECT version FROM customer_service_ticket WHERE id=%s',
                               (ticket_id,))
                version_after = cursor.fetchone()[0]
                cursor.execute('SELECT COUNT(*) FROM customer_service_message WHERE ticket_id=%s',
                               (ticket_id,))
                message_count_after = cursor.fetchone()[0]
                cursor.execute('SELECT status,message_id FROM customer_service_attachment '
                               'WHERE id IN (%s,%s) ORDER BY id',
                               (attachment_ids[1], attachment_ids[2]))
                rollback_attachments = cursor.fetchall()
            if version_after != version_before or message_count_after != message_count_before \
                    or rollback_attachments != (('TEMPORARY', None), ('TEMPORARY', None)):
                raise AssertionError('Merchant attachment conflict left partial facts')
            checks.append('reply attachment conflict rolls back message bindings and version')

            capture(ssh, 'docker stop roamly-cloud-trade-1')
            trade_stopped = True
            unavailable = request_body('POST', create_path, {
                'type': 'ORDER', 'subject': marker + '-trade故障',
                'orderId': str(order_ids[0])}, tokens[0], 503)
            if unavailable.get('code') != 'RELATED_RESOURCE_SERVICE_UNAVAILABLE':
                raise AssertionError('Trade outage error differs')
            general = request_body('POST', create_path, {
                'type': 'GENERAL', 'subject': marker + '-无依赖'}, tokens[0])['data']
            created_ticket_ids.append(int(general['id']))
            capture(ssh, 'docker start roamly-cloud-trade-1')
            wait_healthy(ssh, 'roamly-cloud-trade-1')
            trade_stopped = False
            checks.append('trade outage fails linked create while GENERAL stays independent')

            capture(ssh, 'docker stop roamly-cloud-finance-1')
            finance_stopped = True
            unavailable = request_body('POST', create_path, {
                'type': 'REFUND', 'subject': marker + '-finance故障',
                'refundId': str(refund_ids[0])}, tokens[0], 503)
            if unavailable.get('code') != 'RELATED_RESOURCE_SERVICE_UNAVAILABLE':
                raise AssertionError('Finance outage error differs')
            capture(ssh, 'docker start roamly-cloud-finance-1')
            wait_healthy(ssh, 'roamly-cloud-finance-1')
            finance_stopped = False
            checks.append('finance outage fails closed and recovery restores authority')

            for path in ('/internal/v1/support/merchant-trade-context',
                         '/internal/v1/support/merchant-refund-context'):
                status, unused = request_body_status('POST', path, {}, tokens[0])
                if status != 404:
                    raise AssertionError('Gateway exposed merchant support context path')
            checks.append('Gateway rejects merchant internal context routes')

            for port, expected_path, expected_operation in (
                    (trade_port, '/internal/v1/support/merchant-trade-context',
                     'resolveMerchantSupportTradeContext'),
                    (finance_port, '/internal/v1/support/merchant-refund-context',
                     'resolveMerchantSupportRefundContext')):
                with urllib.request.urlopen(
                        f'http://127.0.0.1:{port}/v3/api-docs', timeout=20) as response:
                    document = json.loads(response.read())
                operation = document.get('paths', {}).get(expected_path, {}).get('post', {})
                if operation.get('operationId') != expected_operation \
                        or operation.get('security') != [{'ServiceIdentity': []}]:
                    raise AssertionError('Merchant context OpenAPI differs')
            with urllib.request.urlopen(
                    f'http://127.0.0.1:{support_port}/v3/api-docs', timeout=20) as response:
                support_api = json.loads(response.read())
            verify_refs(support_api)
            support_paths = support_api.get('paths', {})
            expected = {
                create_path: ('post', 'createMerchantCustomerServiceTicket'),
                '/v1/merchant/customer-service/tickets/{id}/messages':
                    ('get', 'listMerchantCustomerServiceMessages')}
            for path, (method, operation_id) in expected.items():
                operation = support_paths.get(path, {}).get(method, {})
                if operation.get('operationId') != operation_id \
                        or operation.get('security') != [{'BearerAuth': []}]:
                    raise AssertionError('Merchant support public OpenAPI differs')
            reply_operation = support_paths.get(
                '/v1/merchant/customer-service/tickets/{id}/messages', {}).get('post', {})
            if reply_operation.get('operationId') != 'replyMerchantCustomerServiceTicket':
                raise AssertionError('Merchant reply OpenAPI differs')
            checks.append('deployed public and internal OpenAPI contracts are exact')

            with support.cursor() as cursor:
                cursor.execute("SELECT version,success FROM flyway_schema_history ORDER BY installed_rank")
                support_versions = [str(row[0]) for row in cursor.fetchall() if row[1]]
                for database, table in (('roamly_trade', 'voucher_order'),
                                        ('roamly_finance', 'voucher_refund')):
                    try:
                        cursor.execute(f'SELECT COUNT(*) FROM {database}.{table}')
                    except pymysql.MySQLError as error:
                        if error.args[0] != 1142:
                            raise
                    else:
                        raise AssertionError('Support account crossed database boundary')
            if support_versions != ['1', '2']:
                raise AssertionError('Support Flyway history changed unexpectedly')
            checks.append('support remains V2 and cannot read trade or finance databases')
        finally:
            if trade_stopped:
                capture(ssh, 'docker start roamly-cloud-trade-1')
                wait_healthy(ssh, 'roamly-cloud-trade-1')
            if finance_stopped:
                capture(ssh, 'docker start roamly-cloud-finance-1')
                wait_healthy(ssh, 'roamly-cloud-finance-1')
            with support.cursor() as cursor:
                cursor.execute('DELETE FROM customer_service_read_cursor WHERE ticket_id IN '
                               '(SELECT id FROM customer_service_ticket WHERE subject LIKE %s)',
                               (marker + '%',))
                cursor.execute('DELETE FROM customer_service_attachment WHERE ticket_id IN '
                               '(SELECT id FROM customer_service_ticket WHERE subject LIKE %s)',
                               (marker + '%',))
                cursor.execute('DELETE FROM customer_service_message WHERE ticket_id IN '
                               '(SELECT id FROM customer_service_ticket WHERE subject LIKE %s)',
                               (marker + '%',))
                cursor.execute('DELETE FROM customer_service_ticket WHERE subject LIKE %s',
                               (marker + '%',))
            with finance.cursor() as cursor:
                cursor.execute('DELETE FROM voucher_refund WHERE id IN (%s,%s,%s)',
                               tuple(refund_ids))
            with trade.cursor() as cursor:
                cursor.execute('DELETE FROM voucher_redemption WHERE id=%s', (redemption_id,))
                cursor.execute('DELETE FROM user_voucher WHERE id IN (%s,%s)',
                               tuple(voucher_ids))
                cursor.execute('DELETE FROM voucher_order WHERE id IN (%s,%s,%s)',
                               tuple(order_ids))
            with merchant.cursor() as cursor:
                cursor.execute('DELETE FROM merchant_account WHERE id IN (%s,%s)',
                               tuple(account_ids))
                cursor.execute('DELETE FROM shop WHERE id IN (%s,%s)', tuple(shop_ids))
            support.close()
            finance.close()
            trade.close()
            merchant.close()

    return {
        'checks': checks,
        'openApi': support_api,
        'fixtureRows': {
            'merchantShops': 2, 'merchantAccounts': 2,
            'tradeOrders': 3, 'tradeVouchers': 2, 'tradeRedemptions': 1,
            'financeRefunds': 3, 'supportAttachments': 3,
            'createdTickets': len(created_ticket_ids)},
        'flywayVersions': ['1', '2']
    }
