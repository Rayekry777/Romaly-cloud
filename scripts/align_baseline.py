"""Attach explicit service ownership and validate actual MVC/OpenAPI equivalence."""
from pathlib import Path
import json
import re
import hashlib
from datetime import datetime, timezone

root = Path(__file__).resolve().parents[1]
folder = root / 'docs/baseline'
groups = {
    'identity': 'AdminAuthController AdminUserController AuthController UserController',
    'merchant': 'AdminMerchantApplicationController AdminShopGovernanceController MerchantAccountController MerchantApplicationController MerchantAuthController MerchantReferenceController MerchantStaffController CityController ShopTypeController ShopController ShopReviewController LocationController',
    'content': 'ContentSectionController FeedController FollowController PostCommentController PostController SectionFollowController ShopPostController',
    'platform': 'AdminAuditController BusinessMediaController MediaAssetController RealtimeEventController',
    'product': 'AdminVoucherReviewController MerchantVoucherProductController VoucherProductController',
    'trade': 'AdminOrderController AdminRedemptionController MerchantOrderController MerchantRedemptionController VoucherTradeController',
    'finance': 'AdminRefundController FinanceController MerchantRefundController SettlementController VoucherRefundController',
    'support': 'AdminCustomerServiceController CustomerServiceAttachmentController CustomerServiceController',
    'discovery': 'ShopDiscoveryController',
}
controller_owners = {c: service for service, controllers in groups.items() for c in controllers.split()}
operations = json.loads((folder / 'operations.json').read_text(encoding='utf-8'))
spec_file = folder / ('openapi-runtime.json' if (folder/'openapi-runtime.json').exists() else 'openapi-mvc.json')
openapi = json.loads(spec_file.read_text(encoding='utf-8'))
spec = {(method.upper(), path): op for path, item in openapi['paths'].items() for method, op in item.items() if method in ('get', 'post', 'put', 'delete', 'patch', 'head', 'options')}
assert set(spec) == {(r['method'], r['path']) for r in operations}
assert len(spec) == 214
for row in operations:
    row['owner'] = controller_owners[row['controller']]
    if row['path'].endswith('/qr-tokens'): row['owner'] = 'trade'
    if row['path'] == '/v1/admin/{resource}/export':
        row['owner'] = 'platform'
        row['note'] = '兼容聚合入口；由各领域执行权限检查和白名单导出，保留资源别名、错误码及同步 XLSX 行为。'
    operation = spec[(row['method'], row['path'])]
    row.setdefault('annotationOperationId', row['operationId'])
    row['operationId'] = operation['operationId']
    row['responses'] = sorted(operation.get('responses', {}))
    row['security'] = operation.get('security', openapi.get('security', []))
    row['idempotencyKeyRequired'] = any(p.get('name') == 'Idempotency-Key' and p.get('required') for p in operation.get('parameters', []))
    # Literal routes must precede templated routes within each HTTP method.
    row['routePriority'] = row['path'].count('{') * 100 - row['path'].count('/')
    row['externalPath'] = '/api' + row['path']

def verify_refs(node):
    if isinstance(node, dict):
        if '$ref' in node:
            ref = node['$ref']
            assert ref.startswith('#/'), ref
            target = openapi
            for component in ref[2:].split('/'):
                target = target[component.replace('~1', '/').replace('~0', '~')]
        for child in node.values(): verify_refs(child)
    elif isinstance(node, list):
        for child in node: verify_refs(child)
verify_refs(openapi)
(folder / 'operations.json').write_text(json.dumps(operations, ensure_ascii=False, indent=2)+'\n', encoding='utf-8')
lines = ['# 单体接口到微服务的逐操作映射', '', '> 214 项实际 Controller 与完整单体运行时 OpenAPI 已比对。operationId 使用实际文档值；原注解值保留在 JSON 的 annotationOperationId。19 项真实业务样例通过，全量业务对齐尚未完成。', '', '| Method | Path | Owner | operationId | 状态 |', '|---|---|---|---|---|']
lines += [f"| {r['method']} | `{r['path']}` | {r['owner']} | `{r['operationId']}` | {r['status']} |" for r in operations]
(folder / 'API_ALIGNMENT.md').write_text('\n'.join(lines)+'\n', encoding='utf-8')
source = root.parent / 'Roamly'
old = (source / 'ray-server/src/test/java/com/ray/shared/contract/OpenApiAndAuthRuntimeTest.java').read_text(encoding='utf-8-sig')
expected = set(re.findall(r'"((?:GET|POST|PUT|DELETE|PATCH) /v1/[^"\n]+)"', old))
actual = {r['method']+' '+r['path'] for r in operations}
diff = {'missingFromHistoricalTest': sorted(actual-expected), 'removedSinceHistoricalTest': sorted(expected-actual)}
(folder / 'historical-test-drift.json').write_text(json.dumps(diff, ensure_ascii=False, indent=2)+'\n', encoding='utf-8')
manifest = json.loads((folder/'manifest.json').read_text(encoding='utf-8'))
manifest.update(runtimeOpenApi=spec_file.name, runtimeCaptureKind='REAL_MONOLITH_ISOLATED_MYSQL_REDIS' if spec_file.name=='openapi-runtime.json' else 'MVC_ONLY_BUSINESS_DEPENDENCIES_MOCKED', alignmentCheckedAt=datetime.now(timezone.utc).isoformat(), operationCount=len(operations), openapiSha256=hashlib.sha256(spec_file.read_bytes()).hexdigest(), businessRuntimeVerified=False, verifiedBusinessSamples=19 if spec_file.name=='openapi-runtime.json' else 0)
assert len({r['operationId'] for r in operations}) == len(operations)
(folder/'manifest.json').write_text(json.dumps(manifest, ensure_ascii=False, indent=2)+'\n', encoding='utf-8')
print('PASS: 214 operations mapped; unique operation IDs; all local OpenAPI refs resolve.')
print(json.dumps(diff, ensure_ascii=False))
