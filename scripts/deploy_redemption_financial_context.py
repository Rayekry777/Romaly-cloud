"""Deploy only finance read authority; trade business wiring is a later slice."""
from deploy_consumer_orders import deploy
from finance_redemption_read_identity import configure
from verify_redemption_financial_context import verify


if __name__=='__main__':
    deploy(verify,'redemption-financial-context',{'finance':'/internal/v1/redemptions/financial-contexts'},
        'redemption-financial-context','redemptionFinancialContextVerified',
        ('scripts/deploy_redemption_financial_context.py','scripts/finance_redemption_read_identity.py',
         'scripts/verify_redemption_financial_context.py'),services=('finance',),new_method='post',configure=configure)
