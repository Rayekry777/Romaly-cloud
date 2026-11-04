"""Deploy voucher list/detail through verified trade-only rollback and recovery gates."""
from deploy_consumer_orders import deploy
from verify_consumer_vouchers import verify


if __name__ == '__main__':
    deploy(verify, 'consumer-vouchers', {'trade': ('/v1/users/me/vouchers', '/v1/users/me/vouchers/{userVoucherId}')},
        'consumer-vouchers', 'consumerVouchersVerified',
        ('scripts/deploy_consumer_vouchers.py', 'scripts/verify_consumer_vouchers.py'), services=('trade',))
