"""Deploy consumer order detail using the shared two-service release and rollback gates."""
from deploy_consumer_orders import deploy
from verify_consumer_order_detail import verify


if __name__ == '__main__':
    deploy(verify, 'consumer-order-detail', {'trade': '/v1/users/me/orders/{orderId}'},
        'consumer-order-detail', 'consumerOrderDetailVerified',
        ('scripts/deploy_consumer_order_detail.py', 'scripts/verify_consumer_order_detail.py'))
