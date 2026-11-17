"""Deploy only trade for consumer cancellation using the shared release and rollback gates."""
from deploy_consumer_orders import deploy
from verify_consumer_order_cancel import verify


if __name__ == '__main__':
    deploy(verify, 'consumer-order-cancel', {'trade': '/v1/users/me/orders/{orderId}'},
        'consumer-order-cancel', 'consumerOrderCancelVerified',
        ('scripts/deploy_consumer_order_cancel.py', 'scripts/verify_consumer_order_cancel.py'),
        services=('trade',), new_method='delete')
