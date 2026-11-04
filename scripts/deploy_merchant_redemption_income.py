"""Deploy redemption read authority before the trade income snapshot API."""
from deploy_consumer_orders import deploy
from verify_merchant_redemption_income import verify


if __name__ == '__main__':
    deploy(verify,'merchant-redemption-income',
        {'merchant':'/internal/v1/merchants/redemption-reader',
         'trade':'/v1/merchant/redemptions/{id}/income-breakdown'},
        'merchant-redemption-income','merchantRedemptionIncomeVerified',
        ('scripts/deploy_merchant_redemption_income.py','scripts/verify_merchant_redemption_income.py','scripts/verify_merchant_orders.py'),
        services=('merchant','trade'))
