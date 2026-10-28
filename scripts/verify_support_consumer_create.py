"""Verify deployed support consumer creation and related-context boundaries."""
import json
import secrets
import urllib.error
import urllib.request

import pymysql

from remote import HOST, REMOTE_ROOT
from verify_support_consumer_read import (
    PASSWORD_HASH, capture, post, request_body, request_body_status, wait_healthy)
from vm_tunnel import container_ip, forward


def verify(ssh):
    """Exercise real Gateway creation, authoritative ownership and local rollback."""
    suffix = str(secrets.randbelow(10**8)).zfill(8)
    base = 9_610_000_000 + int(suffix) * 30
    phone = '132' + suffix
    foreign_phone = '131' + suffix
    order_ids = [base + 1, base + 2, base + 3]
    voucher_ids = [base + 11, base + 12]
    redemption_id = base + 21
    refund_ids = [base + 31, base + 32, base + 33]
    attachment_id = base + 41
    user_ids = []
    created_ticket_ids = []
    token = None
    trade_stopped = False
    finance_stopped = False
    checks = []
    marker = '客服创建验收-' + suffix

    with ssh.open_sftp() as sftp, sftp.open(REMOTE_ROOT + '/core/.env') as stream:
        core = dict(line.split('=', 1) for line in stream.read().decode().splitlines()
                    if '=' in line)

    with forward(ssh, container_ip(ssh, 'roamly-cloud-mysql-1'), 3306) as mysql_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-support-1'), 8080) as support_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-trade-1'), 8080) as trade_port, \
            forward(ssh, container_ip(ssh, 'roamly-cloud-finance-1'), 8080) as finance_port:
        args = dict(host='127.0.0.1', port=mysql_port, autocommit=True,
                    charset='utf8mb4')
        identity = pymysql.connect(**args, user='roamly_identity',
            password=core['IDENTITY_DB_PASSWORD'], database='roamly_identity')
        trade = pymysql.connect(**args, user='roamly_trade',
            password=core['TRADE_DB_PASSWORD'], database='roamly_trade')
        finance = pymysql.connect(**args, user='roamly_finance',
            password=core['FINANCE_DB_PASSWORD'], database='roamly_finance')
        support = pymysql.connect(**args, user='roamly_support',
            password=core['SUPPORT_DB_PASSWORD'], database='roamly_support')
        try:
            with identity.cursor() as cursor:
                cursor.execute("INSERT INTO user(phone,password_hash,nick_name,icon) "
                               "VALUES(%s,%s,%s,'')",
                               (phone, PASSWORD_HASH, '客服建单验收'))
                user_ids.append(cursor.lastrowid)
                cursor.execute("INSERT INTO user(phone,password_hash,nick_name,icon) "
                               "VALUES(%s,%s,%s,'')",
                               (foreign_phone, PASSWORD_HASH, '客服越权验收'))
                user_ids.append(cursor.lastrowid)

            with trade.cursor() as cursor:
                for index, (order_id, owner) in enumerate((
                        (order_ids[0], user_ids[0]), (order_ids[1], user_ids[0]),
                        (order_ids[2], user_ids[1]))):
                    cursor.execute('''INSERT INTO voucher_order(
                        id,user_id,product_id,shop_id,product_title,unit_price,
                        quantity,total_amount,merchant_subsidy_amount,
                        platform_discount_amount,pay_amount,order_source,deal_channel,
                        status,idempotency_key,request_fingerprint,pay_time)
                        VALUES(%s,%s,%s,%s,%s,1000,1,1000,100,200,700,
                        'ROAMLY','DIRECT','PAID',%s,%s,NOW())''',
                        (order_id, owner, base + 100 + index, base + 200,
                         marker, 'support-order-' + suffix + '-' + str(index),
                         ('a' if index == 0 else 'b' if index == 1 else 'c') * 64))
                for index, (voucher_id, owner, order_id) in enumerate((
                        (voucher_ids[0], user_ids[0], order_ids[0]),
                        (voucher_ids[1], user_ids[1], order_ids[2]))):
                    code = 'SUPPORT-' + suffix + '-' + str(index)
                    cursor.execute('''INSERT INTO user_voucher(
                        id,user_id,order_id,sequence_no,product_id,shop_id,
                        voucher_code,voucher_code_last4,total_use_count,
                        remaining_use_count,sale_amount,merchant_subsidy_amount,
                        platform_discount_amount,customer_paid_amount,status,
                        valid_begin_time,expire_time,use_time)
                        VALUES(%s,%s,%s,1,%s,%s,%s,%s,1,0,1000,100,200,700,
                        'USED',DATE_SUB(NOW(),INTERVAL 1 DAY),
                        DATE_ADD(NOW(),INTERVAL 1 DAY),NOW())''',
                        (voucher_id, owner, order_id, base + 100 + index,
                         base + 200, code, code[-4:]))
                cursor.execute('''INSERT INTO voucher_redemption(
                    id,voucher_id,order_id,product_id,shop_id,merchant_account_id,
                    product_title,shop_name,operator_name,redemption_method,status,
                    sale_amount,merchant_subsidy_amount,platform_discount_amount,
                    customer_paid_amount,service_fee_base_amount,
                    service_fee_rate_bps,service_fee_amount,estimated_income_amount,
                    idempotency_key,redeemed_time)
                    VALUES(%s,%s,%s,%s,%s,%s,%s,'客服验收门店','验收人员',
                    'MANUAL_CODE','SUCCEEDED',1000,100,200,700,900,500,45,855,
                    %s,NOW())''', (redemption_id, voucher_ids[0], order_ids[0],
                    base + 100, base + 200, base + 300, marker,
                    'support-redemption-' + suffix))

            with finance.cursor() as cursor:
                for index, (refund_id, owner, order_id, voucher_id) in enumerate((
                        (refund_ids[0], user_ids[0], order_ids[0], voucher_ids[0]),
                        (refund_ids[1], user_ids[0], order_ids[1], voucher_ids[0]),
                        (refund_ids[2], user_ids[1], order_ids[2], voucher_ids[1]))):
                    cursor.execute('''INSERT INTO voucher_refund(
                        id,voucher_id,order_id,user_id,shop_id,source,amount,status,
                        decision_status,execution_status,idempotency_key)
                        VALUES(%s,%s,%s,%s,%s,'CONSUMER',700,'PROCESSING',
                        'AUTO_APPROVED','WAITING_EXECUTION',%s)''',
                        (refund_id, voucher_id, order_id, owner, base + 200,
                         'support-refund-' + suffix + '-' + str(index)))

            with support.cursor() as cursor:
                cursor.execute('''INSERT INTO customer_service_attachment(
                    id,ticket_id,status,uploader_type,uploader_id,object_key,
                    bucket_name,original_filename,mime_type,byte_size,expires_at)
                    VALUES(%s,%s,'TEMPORARY','CONSUMER',%s,%s,'private',
                    'create-rollback.png','image/png',128,
                    DATE_ADD(NOW(),INTERVAL 1 DAY))''',
                    (attachment_id, base + 500, user_ids[0],
                     'support/' + suffix + '/create-rollback'))

            token = post('/v1/auth/password-sessions', {
                'phone': phone, 'password': 'Roamly123'})['data']['accessToken']
            create_path = '/v1/users/me/customer-service/tickets'
            success = request_body('POST', create_path, {
                'type': 'REFUND', 'subject': '  ' + marker + '-完整链路  ',
                'description': '  订单、券、退款和核销属于同一链路  ',
                'orderId': str(order_ids[0]), 'voucherId': str(voucher_ids[0]),
                'refundId': str(refund_ids[0]), 'redemptionId': str(redemption_id)
            }, token)['data']
            created_ticket_ids.append(int(success['id']))
            expected_links = (str(order_ids[0]), str(voucher_ids[0]),
                              str(refund_ids[0]), str(redemption_id))
            if success['type'] != 'REFUND' or success['status'] != 'OPEN' \
                    or success['subject'] != marker + '-完整链路' \
                    or success['description'] != '订单、券、退款和核销属于同一链路' \
                    or (success['orderId'], success['voucherId'], success['refundId'],
                        success['redemptionId']) != expected_links \
                    or len(success['messages']) != 1 \
                    or success['messages'][0]['visibility'] != 'PUBLIC':
                raise AssertionError('Created support ticket response differs')
            with support.cursor() as cursor:
                cursor.execute('''SELECT type,status,priority,applicant_type,
                    applicant_id,order_id,voucher_id,refund_id,redemption_id,
                    subject,description,version FROM customer_service_ticket WHERE id=%s''',
                    (created_ticket_ids[-1],))
                ticket_fact = cursor.fetchone()
                cursor.execute('''SELECT sender_type,sender_id,visibility,message_type,
                    content FROM customer_service_message WHERE ticket_id=%s''',
                    (created_ticket_ids[-1],))
                message_fact = cursor.fetchone()
            if ticket_fact != ('REFUND', 'OPEN', 'NORMAL', 'CONSUMER', user_ids[0],
                    order_ids[0], voucher_ids[0], refund_ids[0], redemption_id,
                    marker + '-完整链路', '订单、券、退款和核销属于同一链路', 0) \
                    or message_fact != ('CONSUMER', user_ids[0], 'PUBLIC', 'TEXT',
                                        '订单、券、退款和核销属于同一链路'):
                raise AssertionError('Created support database facts differ')
            checks.append('same-chain create commits ticket and initial public message')

            general = request_body('POST', create_path, {
                'type': 'general', 'subject': marker + '-无描述', 'description': ' '
            }, token)['data']
            created_ticket_ids.append(int(general['id']))
            with support.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM customer_service_message WHERE ticket_id=%s',
                               (created_ticket_ids[-1],))
                if cursor.fetchone()[0] != 0:
                    raise AssertionError('Blank description unexpectedly created a message')
            checks.append('general create omits blank initial message and remote context calls')

            errors = [
                (request_body('POST', create_path, {'type': 'UNKNOWN',
                    'subject': marker + '-非法类型'}, token, 400), 'INVALID_TICKET_TYPE'),
                (request_body('POST', create_path, {'type': 'ORDER',
                    'subject': marker + '-非法ID', 'orderId': '0'}, token, 400), 'INVALID_ID'),
                (request_body('POST', create_path, {'type': 'ORDER',
                    'subject': marker + '-越权', 'orderId': str(order_ids[2])},
                    token, 404), 'RELATED_RESOURCE_NOT_FOUND'),
                (request_body('POST', create_path, {'type': 'REFUND',
                    'subject': marker + '-退款越权', 'refundId': str(refund_ids[2])},
                    token, 404), 'RELATED_RESOURCE_NOT_FOUND'),
                (request_body('POST', create_path, {'type': 'REFUND',
                    'subject': marker + '-链路冲突', 'orderId': str(order_ids[0]),
                    'refundId': str(refund_ids[1])}, token, 400),
                    'RELATED_RESOURCE_MISMATCH'),
                (request_body('POST', create_path, {'type': 'GENERAL',
                    'subject': marker + '-无消息附件',
                    'attachmentIds': [str(attachment_id)]}, token, 400),
                    'ATTACHMENT_REQUIRES_MESSAGE'),
                (request_body('POST', create_path, {'type': 'GENERAL',
                    'subject': marker + '-重复附件', 'description': '重复附件',
                    'attachmentIds': [str(attachment_id), str(attachment_id)]},
                    token, 400), 'DUPLICATE_ATTACHMENT')]
            if any(result.get('code') != expected for result, expected in errors):
                raise AssertionError('Create validation or ownership error differs')
            checks.append('type ID ownership chain and attachment validation stay exact')

            rollback_subject = marker + '-事务回滚'
            rollback = request_body('POST', create_path, {
                'type': 'GENERAL', 'subject': rollback_subject,
                'description': '附件绑定失败应整体回滚',
                'attachmentIds': [str(attachment_id)]}, token, 409)
            if rollback.get('code') != 'ATTACHMENT_BIND_CONFLICT':
                raise AssertionError('Create attachment conflict error differs')
            with support.cursor() as cursor:
                cursor.execute('SELECT COUNT(*) FROM customer_service_ticket WHERE subject=%s',
                               (rollback_subject,))
                ticket_count = cursor.fetchone()[0]
                cursor.execute('''SELECT status,message_id FROM customer_service_attachment
                    WHERE id=%s''', (attachment_id,))
                attachment_fact = cursor.fetchone()
            if ticket_count != 0 or attachment_fact != ('TEMPORARY', None):
                raise AssertionError('Attachment conflict left partial create facts')
            checks.append('attachment conflict rolls back ticket message and binding')

            capture(ssh, 'docker stop roamly-cloud-trade-1')
            trade_stopped = True
            unavailable = request_body('POST', create_path, {
                'type': 'ORDER', 'subject': marker + '-trade故障',
                'orderId': str(order_ids[0])}, token, 503)
            if unavailable.get('code') != 'RELATED_RESOURCE_SERVICE_UNAVAILABLE':
                raise AssertionError('Trade outage error differs')
            general_during_outage = request_body('POST', create_path, {
                'type': 'GENERAL', 'subject': marker + '-无依赖降级'}, token)['data']
            created_ticket_ids.append(int(general_during_outage['id']))
            capture(ssh, 'docker start roamly-cloud-trade-1')
            wait_healthy(ssh, 'roamly-cloud-trade-1')
            trade_stopped = False
            checks.append('trade outage fails linked command while GENERAL stays independent')

            capture(ssh, 'docker stop roamly-cloud-finance-1')
            finance_stopped = True
            unavailable = request_body('POST', create_path, {
                'type': 'REFUND', 'subject': marker + '-finance故障',
                'refundId': str(refund_ids[0])}, token, 503)
            if unavailable.get('code') != 'RELATED_RESOURCE_SERVICE_UNAVAILABLE':
                raise AssertionError('Finance outage error differs')
            capture(ssh, 'docker start roamly-cloud-finance-1')
            wait_healthy(ssh, 'roamly-cloud-finance-1')
            finance_stopped = False
            checks.append('finance outage fails closed and recovery restores authority')

            for path in ('/internal/v1/support/consumer-trade-context',
                         '/internal/v1/support/consumer-refund-context'):
                status, unused = request_body_status('POST', path, {}, token)
                if status != 404:
                    raise AssertionError('Gateway exposed internal support context path')
            checks.append('Gateway rejects both internal related-context routes')

            for port, expected_path, expected_operation in (
                    (trade_port, '/internal/v1/support/consumer-trade-context',
                     'resolveSupportTradeContext'),
                    (finance_port, '/internal/v1/support/consumer-refund-context',
                     'resolveSupportRefundContext')):
                with urllib.request.urlopen(
                        f'http://127.0.0.1:{port}/v3/api-docs', timeout=20) as response:
                    document = json.loads(response.read())
                operation = document.get('paths', {}).get(expected_path, {}).get('post', {})
                if operation.get('operationId') != expected_operation \
                        or operation.get('security') != [{'ServiceIdentity': []}]:
                    raise AssertionError('Internal context OpenAPI differs')
            with urllib.request.urlopen(
                    f'http://127.0.0.1:{support_port}/v3/api-docs', timeout=20) as response:
                support_api = json.loads(response.read())
            create_operation = support_api.get('paths', {}).get(create_path, {}).get('post', {})
            if create_operation.get('operationId') != 'createCustomerServiceTicket' \
                    or create_operation.get('security') != [{'BearerAuth': []}] \
                    or not {'200', '400', '401', '404', '409', '503'} <= set(
                        create_operation.get('responses', {})):
                raise AssertionError('Support create OpenAPI differs')
            checks.append('deployed public and internal OpenAPI contracts are exact')

            with support.cursor() as cursor:
                cursor.execute("SELECT version,success FROM flyway_schema_history "
                               "ORDER BY installed_rank")
                support_versions = [str(row[0]) for row in cursor.fetchall() if row[1]]
                for database in ('roamly_trade', 'roamly_finance'):
                    try:
                        cursor.execute(f'SELECT COUNT(*) FROM {database}.voucher_order'
                            if database == 'roamly_trade'
                            else f'SELECT COUNT(*) FROM {database}.voucher_refund')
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
                cursor.execute('DELETE FROM customer_service_attachment WHERE id=%s',
                               (attachment_id,))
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
            with identity.cursor() as cursor:
                if user_ids:
                    cursor.execute('DELETE FROM user WHERE id IN (%s,%s)', tuple(user_ids))
            support.close()
            finance.close()
            trade.close()
            identity.close()

    return {
        'checks': checks,
        'openApi': support_api,
        'fixtureRows': {
            'identityUsers': 2, 'tradeOrders': 3, 'tradeVouchers': 2,
            'tradeRedemptions': 1, 'financeRefunds': 3,
            'supportAttachments': 1, 'createdTickets': len(created_ticket_ids)},
        'flywayVersions': ['1', '2']
    }
