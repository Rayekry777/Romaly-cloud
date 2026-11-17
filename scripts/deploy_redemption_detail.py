"""Deploy the four trade redemption reads after finance authority is verified."""
from deploy_consumer_orders import deploy
from finance_redemption_read_identity import credentials, DIRECTORY
from verify_redemption_detail import verify


def configure(ssh, compose, previous):
    """Reuse the existing private read identity without rewriting any environment file."""
    if not previous['finance'].get('redemptionFinancialContextVerified'):
        raise RuntimeError('Finance redemption read authority must be verified first')
    credentials(ssh)
    service = compose['services']['trade']
    names = {'RAY_INTERNAL_FINANCE_REDEMPTION_READ_CALLER',
             'RAY_INTERNAL_FINANCE_REDEMPTION_READ_KEY_ID',
             'RAY_INTERNAL_FINANCE_REDEMPTION_READ_PRIVATE_KEY'}
    environment = service.get('environment', {})
    defined = set(environment) if isinstance(environment, dict) else {item.split('=', 1)[0] for item in environment}
    if names.intersection(defined):
        raise RuntimeError('Inline read credentials must not override the restricted identity file')
    files = service.get('env_file', [])
    files = [files] if isinstance(files, str) else list(files)
    paths = [item if isinstance(item, str) else item.get('path') for item in files]
    if DIRECTORY + '/trade.env' not in paths:
        files.append(DIRECTORY + '/trade.env')
    service['env_file'] = files


if __name__ == '__main__':
    deploy(verify, 'redemption-queries',
        {'trade': ('/v1/merchant/redemptions', '/v1/merchant/redemptions/{id}',
                   '/v1/admin/redemptions', '/v1/admin/redemptions/{id}')},
        'redemption-queries', 'redemptionQueryVerified',
        ('scripts/deploy_redemption_detail.py', 'scripts/verify_redemption_detail.py',
         'scripts/finance_redemption_read_identity.py', 'scripts/verify_merchant_orders.py'),
        services=('trade',), configure=configure)
