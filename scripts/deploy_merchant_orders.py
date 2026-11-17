"""Deploy merchant order authority before trade, then verify rollback and full restoration."""
from deploy_consumer_orders import deploy
from verify_merchant_orders import verify


if __name__ == '__main__':
    deploy(verify, 'merchant-orders', {'merchant': '/internal/v1/merchants/order-reader', 'trade': '/v1/merchant/orders'},
        'merchant-orders', 'merchantOrdersVerified',
        ('scripts/deploy_merchant_orders.py', 'scripts/verify_merchant_orders.py'), services=('merchant','trade'))
