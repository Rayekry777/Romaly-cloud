"""Deploy and verify the first content slice without exposing service or database ports."""
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import subprocess
import time
import urllib.error
import urllib.request

import yaml

from artifact_integrity import require_embedded_dependencies
from content_identity_env import ensure_content_identity_env
from content_post_media_env import ensure_content_post_media_env
from content_shop_env import ensure_content_shop_env
from remote import connect, execute, HOST, REMOTE_ROOT
from verify_content_sections import request, verify
from vm_tunnel import container_ip, forward


ROOT = Path(__file__).resolve().parents[1]
JAR = ROOT / 'roamly-content/target/roamly-content-1.0.0-SNAPSHOT.jar'
SOURCES = ['roamly-content', 'roamly-api', 'roamly-infrastructure', 'roamly-clients', 'pom.xml',
           'deploy/Dockerfile.runtime', 'deploy/Healthcheck.java', 'scripts/deploy_content_sections.py',
           'scripts/verify_content_sections.py', 'scripts/verify_content_follows.py', 'scripts/content_identity_env.py',
           'scripts/verify_content_likes.py',
           'scripts/verify_content_comments.py',
           'scripts/verify_content_post_delete.py',
           'scripts/verify_content_post_detail.py', 'scripts/content_post_media_env.py',
           'scripts/verify_content_post_update.py',
           'scripts/verify_content_post_create.py',
           'scripts/verify_content_section_posts.py',
           'scripts/verify_content_user_posts.py',
           'scripts/verify_content_shop_posts.py',
           'scripts/verify_content_feeds.py',
           'scripts/content_shop_env.py',
           'scripts/platform_consumer_identity_env.py', 'scripts/merchant_identity_env.py',
           'scripts/platform_service_env.py', 'scripts/internal_admin_env.py',
           'scripts/internal_service_env.py', 'scripts/service_identity_keys.py',
           'scripts/artifact_integrity.py', 'scripts/vm_tunnel.py', 'scripts/verify_nacos.py']


def read_output(ssh, command):
    _, out, err = ssh.exec_command(command, timeout=180)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status():
        raise RuntimeError(err.read().decode().strip()[-1200:] or 'Remote command failed')
    return value


def content_openapi(ssh):
    with forward(ssh, container_ip(ssh, 'roamly-cloud-content-1'), 8080) as port:
        with urllib.request.urlopen(f'http://127.0.0.1:{port}/v3/api-docs', timeout=20) as response:
            return json.loads(response.read())


def wait_status(path, expected, timeout=75):
    deadline = time.time() + timeout
    last = None
    while time.time() < deadline:
        try:
            response = urllib.request.urlopen(f'http://{HOST}:18080/api{path}', timeout=10)
        except urllib.error.HTTPError as error:
            response = error
        except urllib.error.URLError:
            response = None
        if response is not None:
            with response:
                response.read()
                last = response.status
            if last == expected:
                return
        time.sleep(2)
    raise AssertionError(f'{path}: expected {expected}, last status {last}')


def wait_container_healthy(ssh, name, timeout=90):
    deadline = time.time() + timeout
    last = None
    while time.time() < deadline:
        try:
            last = read_output(ssh, f"docker inspect {name} --format '{{{{.State.Health.Status}}}}'")
        except RuntimeError:
            last = 'missing'
        if last == 'healthy':
            return
        time.sleep(2)
    raise RuntimeError(f'{name} did not recover health; last state {last}')


sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
if subprocess.check_output(['git', 'status', '--porcelain', '--', *SOURCES], cwd=ROOT, text=True).strip():
    raise SystemExit('Commit content service and deployment sources before deployment')
if not JAR.is_file():
    raise SystemExit('Package roamly-content before deployment')
require_embedded_dependencies(JAR, [
    ROOT / 'roamly-api/target/roamly-api-1.0.0-SNAPSHOT.jar',
    ROOT / 'roamly-infrastructure/target/roamly-infrastructure-1.0.0-SNAPSHOT.jar',
    ROOT / 'roamly-clients/target/roamly-clients-1.0.0-SNAPSHOT.jar'])
subprocess.run(['javac', '--release', '21', '-d', str(ROOT / '.runtime'),
                str(ROOT / 'deploy/Healthcheck.java')], check=True)

with connect() as ssh:
    identity_receiver, content_caller, _ = ensure_content_identity_env(ssh)
    _, content_post_media_caller, _ = ensure_content_post_media_env(ssh)
    _, content_shop_caller, _, _ = ensure_content_shop_env(ssh)
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/gateway-verified.json') as stream:
            gateway = json.loads(stream.read())
        with sftp.open(REMOTE_ROOT + '/identity-verified.json') as stream:
            identity = json.loads(stream.read())
        with sftp.open(REMOTE_ROOT + '/platform-verified.json') as stream:
            platform = json.loads(stream.read())
        with sftp.open(REMOTE_ROOT + '/merchant-verified.json') as stream:
            merchant = json.loads(stream.read())
        if not platform.get('postMediaSummaryImplemented') \
                or not merchant.get('shopContentSummaryImplemented'):
            raise RuntimeError('Post-detail prerequisite summaries are not verified')
        original_identity_release = identity['release']
        with sftp.open(original_identity_release + '/compose.yaml') as stream:
            compose = yaml.safe_load(stream.read())
        try:
            with sftp.open(REMOTE_ROOT + '/content-verified.json') as stream:
                previous = json.loads(stream.read())
        except FileNotFoundError:
            previous = None
        release = f'{REMOTE_ROOT}/releases/{sha}/content'
        for directory in (f'{REMOTE_ROOT}/releases/{sha}', release):
            try:
                sftp.mkdir(directory, mode=0o700)
            except IOError:
                sftp.stat(directory)
        sftp.put(str(JAR), release + '/application.jar')
        sftp.put(str(ROOT / 'deploy/Dockerfile.runtime'), release + '/Dockerfile')
        sftp.put(str(ROOT / '.runtime/Healthcheck.class'), release + '/Healthcheck.class')
    base = gateway['baseImage']
    if not re.fullmatch(r'[a-z0-9./:_-]+@sha256:[a-f0-9]{64}', base):
        raise RuntimeError('Invalid immutable Java runtime image')
    build = (f'cd {release} && docker build --build-arg JAVA_RUNTIME_IMAGE={base} '
             f'--label org.opencontainers.image.revision={sha} -t roamly-content:{sha} .')
    if execute(ssh, build):
        raise RuntimeError('Content image build failed')
    image_id = read_output(ssh, f"docker image inspect roamly-content:{sha} --format '{{{{.Id}}}}'")
    if not re.fullmatch(r'sha256:[a-f0-9]{64}', image_id):
        raise RuntimeError('Invalid content image ID')

    identity_files = list(compose['services']['identity']['env_file'])
    if identity_receiver not in identity_files:
        identity_files.append(identity_receiver)
    compose['services']['identity']['env_file'] = identity_files
    compose['services']['content'] = {
        'image': image_id,
        'pull_policy': 'never',
        'env_file': [REMOTE_ROOT + '/nacos/client.env', content_caller,
                     content_post_media_caller, content_shop_caller],
        'mem_limit': '384m',
        'read_only': True,
        'tmpfs': ['/tmp:rw,noexec,nosuid,size=64m'],
        'cap_drop': ['ALL'],
        'security_opt': ['no-new-privileges:true'],
        'restart': 'unless-stopped',
        'environment': {
            'JAVA_TOOL_OPTIONS': ('-XX:MaxRAMPercentage=65 -XX:+ExitOnOutOfMemoryError '
                                  '-Duser.home=/tmp -Duser.timezone=Asia/Shanghai -Dfile.encoding=UTF-8'),
            'SPRING_PROFILES_ACTIVE': 'dev,discovery',
            'DB_HOST': 'mysql',
            'CONTENT_DB_PASSWORD': '${CONTENT_DB_PASSWORD:?}',
            'OTEL_SERVICE_NAME': 'roamly-content',
            'OTEL_RESOURCE_ATTRIBUTES': 'deployment.environment=test',
            'MANAGEMENT_OPENTELEMETRY_TRACING_EXPORT_OTLP_ENDPOINT': 'http://alloy:4318/v1/traces',
            'MANAGEMENT_TRACING_EXPORT_ENABLED': 'true',
            'MANAGEMENT_TRACING_EXPORT_OTLP_ENABLED': 'true',
            'MANAGEMENT_TRACING_SAMPLING_PROBABILITY': '1.0',
            'MANAGEMENT_TRACING_PROPAGATION_TYPE': 'W3C'
        },
        'healthcheck': {
            'test': ['CMD', 'java', '-Xmx32m', '-cp', '/app', 'Healthcheck'],
            'interval': '5s', 'timeout': '3s', 'retries': 30, 'start_period': '20s'
        }
    }
    with ssh.open_sftp() as sftp, sftp.open(release + '/compose.yaml', 'w') as stream:
        stream.write(yaml.safe_dump(compose, sort_keys=False))
    command = f'cd {release} && docker compose --env-file {REMOTE_ROOT}/core/.env'
    identity_restore = (f'cd {original_identity_release} && docker compose '
                        f'--env-file {REMOTE_ROOT}/core/.env up -d --no-deps --wait --wait-timeout 180 identity')
    try:
        if execute(ssh, command + ' config --quiet && ' + command
                   + ' up -d --no-deps --wait --wait-timeout 180 identity content'):
            raise RuntimeError('Content or identity failed readiness')
        result = verify(ssh)

        # Anonymous reads remain available while identity is unavailable; authenticated reads fail closed.
        execute(ssh, 'docker pause roamly-cloud-identity-1')
        try:
            request('GET', '/v1/sections')
            unavailable = request('GET', '/v1/sections', token='Bearer unavailable-session', expected=503)
            if unavailable['code'] != 'CONSUMER_AUTH_SERVICE_UNAVAILABLE':
                raise AssertionError('Identity outage error differs')
            follow_unavailable = request(
                'GET', '/v1/users/me/following/1', token='Bearer unavailable-session', expected=503)
            if follow_unavailable['code'] != 'CONSUMER_AUTH_SERVICE_UNAVAILABLE':
                raise AssertionError('Consumer follow identity outage error differs')
        finally:
            execute(ssh, 'docker unpause roamly-cloud-identity-1')
        wait_container_healthy(ssh, 'roamly-cloud-identity-1')
        request('GET', '/v1/sections')

        # Reuse an earlier verified image when available; the first release falls back to a stop/start drill.
        if previous:
            rollback_release = previous['release']
            if not re.fullmatch(REMOTE_ROOT + r'/releases/[a-f0-9]{40}/content', rollback_release):
                raise RuntimeError('Invalid content rollback release')
            rollback_command = (f'cd {rollback_release} && docker compose '
                                f'--env-file {REMOTE_ROOT}/core/.env')
            if execute(ssh, rollback_command + ' up -d --no-deps --wait --wait-timeout 180 content'):
                raise RuntimeError('Previous content release rollback failed')
            wait_status('/v1/sections', 200)
            rolled_back_image = read_output(
                ssh, "docker inspect roamly-cloud-content-1 --format '{{.Image}}'")
            if rolled_back_image != previous['imageId']:
                raise RuntimeError('Previous release rollback did not restore the prior content image')
            previous_paths = content_openapi(ssh)['paths']
            if '/v1/feeds/recommended' in previous_paths or '/v1/feeds/following' in previous_paths:
                raise RuntimeError('Previous content release unexpectedly exposes feed routes')
        else:
            if execute(ssh, command + ' stop content'):
                raise RuntimeError('Content rollback stop failed')
            wait_status('/v1/sections', 503)
        if execute(ssh, command + ' up -d --no-deps --wait --wait-timeout 180 content'):
            raise RuntimeError('Content restore failed')
        wait_status('/v1/sections', 200)
        restored = request('PUT', '/v1/posts/999999',
                           {'content': 'restore-marker', 'mediaIds': [], 'shopVisit': False},
                           expected=401)
        if restored['code'] != 'UNAUTHORIZED':
            raise RuntimeError('Current post-update route was not restored after rollback')
        restored_schema = content_openapi(ssh)['components']['schemas']['PostUpdateDTO']
        if restored_schema['properties']['content'].get('minLength') != 1:
            raise RuntimeError('Current post-update OpenAPI was not restored after rollback')
        if content_openapi(ssh)['paths'].get('/v1/posts', {}).get('post', {}).get('operationId') != 'createPost':
            raise RuntimeError('Current post-publishing OpenAPI was not restored after rollback')
        restored_paths = content_openapi(ssh)['paths']
        if '/v1/shops/{shopId}/posts' not in restored_paths:
            raise RuntimeError('Current shop-post OpenAPI was not restored after rollback')
        if '/v1/feeds/recommended' not in restored_paths or '/v1/feeds/following' not in restored_paths:
            raise RuntimeError('Current feed OpenAPI was not restored after rollback')
        restored_image = read_output(
            ssh, "docker inspect roamly-cloud-content-1 --format '{{.Image}}'")
        if restored_image != image_id:
            raise RuntimeError('Current content image was not restored after rollback')

        host = json.loads(read_output(ssh, "docker inspect roamly-cloud-content-1 --format '{{json .HostConfig}}'"))
        if not host['ReadonlyRootfs'] or host['PortBindings']:
            raise RuntimeError('Content container isolation differs')
        logs = read_output(ssh, 'docker logs --since 15m --tail 500 roamly-cloud-content-1 2>&1')
        if re.search(r'\bERROR\b|\bFATAL\b|(?i:authorization\s*[:=]\s*bearer|BEGIN PRIVATE KEY|PRIVATE_KEY=)', logs):
            raise RuntimeError('Content bounded runtime log check failed')
        published = [line for line in read_output(ssh, "docker ps --format '{{.Names}}|{{.Ports}}'").splitlines()
                     if '0.0.0.0:' in line or '[::]:' in line]
        if len(published) != 1 or not published[0].startswith('roamly-cloud-gateway-1|') or '18080' not in published[0]:
            raise RuntimeError('Published port isolation changed')
    except Exception:
        execute(ssh, 'docker unpause roamly-cloud-identity-1 >/dev/null 2>&1 || true')
        execute(ssh, identity_restore)
        if previous:
            rollback = previous['release']
            if not re.fullmatch(REMOTE_ROOT + r'/releases/[a-f0-9]{40}/content', rollback):
                raise RuntimeError('Invalid content rollback release')
            execute(ssh, f'cd {rollback} && docker compose --env-file {REMOTE_ROOT}/core/.env '
                    'up -d --no-deps --wait --wait-timeout 180 content')
        else:
            execute(ssh, command + ' stop content')
        raise

    evidence = {
        'gitSha': sha, 'imageId': image_id, 'release': release,
        'verifiedAt': datetime.now(timezone.utc).isoformat(),
        'externalUrl': f'http://{HOST}:18080/api/v1/sections',
        'checks': result['checks'] + ['identity outage fail-closed',
                                      'previous release rollback and restore' if previous else 'first-release rollback and restore',
                                      'read-only root filesystem', 'only Gateway port published'],
        'allPassed': True, 'databaseMigration': 'V3',
        'flywayVersions': result['flywayVersions'], 'deployedOpenApiVerified': True,
        'nacosDiscoveryVerifiedThroughGateway': True, 'readOnlyRootFilesystem': True,
        'publishedPorts': [18080], 'temporaryCredentialsStored': False,
        'contentSectionCatalogImplemented': True, 'contentSectionFollowImplemented': True,
        'contentConsumerFollowImplemented': True,
        'contentPostLikesImplemented': True,
        'contentCommentLikesImplemented': True,
        'contentCommentCoreImplemented': True,
        'contentPostDeleteImplemented': True,
        'contentPostDetailImplemented': True,
        'contentPostUpdateImplemented': True,
        'contentPostPublishingImplemented': True,
        'contentSectionPostsImplemented': True,
        'contentUserPostsImplemented': True,
        'contentShopPostsImplemented': True,
        'contentRecommendedFeedImplemented': True,
        'contentFollowingFeedImplemented': True,
        'contentPostMediaBindingRecoveryImplemented': True,
        'contentTracingConfigured': True, 'contentTracingVerified': False,
        'fullContentDomainImplemented': True,
        'notImplemented': []
    }
    identity.update({'contentTrustConfigGitSha': sha,
                     'contentConsumerIdentityTrusted': True,
                     'consumerContentProfileImplemented': True,
                     'consumerContentProfileVerified': True})
    merchant.update({'contentTrustConfigGitSha': sha,
                     'postPlacementImplemented': True,
                     'postPlacementVerified': True})
    platform.update({'contentTrustConfigGitSha': sha,
                     'postMediaBindingRecoveryImplemented': True,
                     'postMediaBindingRecoveryVerified': True})
    with ssh.open_sftp() as sftp:
        with sftp.open(REMOTE_ROOT + '/content-verified.json', 'w') as stream:
            stream.write(json.dumps(evidence, ensure_ascii=False, indent=2))
        with sftp.open(REMOTE_ROOT + '/identity-verified.json', 'w') as stream:
            stream.write(json.dumps(identity, ensure_ascii=False, indent=2))
        with sftp.open(REMOTE_ROOT + '/merchant-verified.json', 'w') as stream:
            stream.write(json.dumps(merchant, ensure_ascii=False, indent=2))
        with sftp.open(REMOTE_ROOT + '/platform-verified.json', 'w') as stream:
            stream.write(json.dumps(platform, ensure_ascii=False, indent=2))
    (ROOT / 'docs/verification/content-sections.json').write_text(
        json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    (ROOT / 'docs/verification/identity-deployment.json').write_text(
        json.dumps(identity, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    (ROOT / 'docs/verification/merchant-reference.json').write_text(
        json.dumps(merchant, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    (ROOT / 'docs/verification/platform-deployment.json').write_text(
        json.dumps(platform, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    (ROOT / 'docs/openapi/content-deployed.json').write_text(
        json.dumps(result['openApi'], ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    post_update_evidence = {
        'gitSha': sha, 'imageId': image_id, 'verifiedAt': evidence['verifiedAt'],
        'transport': 'VM_GATEWAY_NACOS_FEIGN_MYSQL_S3',
        'checks': result['postUpdateChecks'], 'allPassed': True,
        'completeReplacement': True, 'commitWindowRecovery': True,
        'temporaryCredentialsStored': False,
    }
    (ROOT / 'docs/verification/content-post-update.json').write_text(
        json.dumps(post_update_evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    post_create_evidence = {
        'gitSha': sha, 'imageId': image_id, 'verifiedAt': evidence['verifiedAt'],
        'transport': 'VM_GATEWAY_NACOS_FEIGN_MYSQL_S3',
        'checks': result['postCreateChecks'], 'allPassed': True,
        'globalLongId': True, 'localTransactionOutbox': True,
        'platformMediaCommit': True, 'temporaryCredentialsStored': False,
    }
    (ROOT / 'docs/verification/content-post-create.json').write_text(
        json.dumps(post_create_evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    section_post_evidence = {
        'gitSha': sha, 'imageId': image_id, 'verifiedAt': evidence['verifiedAt'],
        'transport': 'VM_GATEWAY_NACOS_FEIGN_MYSQL',
        'checks': result['sectionPostChecks'], 'allPassed': True,
        'latestAndHotCursor': True, 'optionalAuthentication': True,
        'temporaryCredentialsStored': False,
    }
    (ROOT / 'docs/verification/content-section-posts.json').write_text(
        json.dumps(section_post_evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    user_post_evidence = {
        'gitSha': sha, 'imageId': image_id, 'verifiedAt': evidence['verifiedAt'],
        'transport': 'VM_GATEWAY_NACOS_FEIGN_MYSQL',
        'checks': result['userPostChecks'], 'allPassed': True,
        'publicAndCurrentUserPages': True, 'temporaryCredentialsStored': False,
    }
    (ROOT / 'docs/verification/content-user-posts.json').write_text(
        json.dumps(user_post_evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    shop_post_evidence = {
        'gitSha': sha, 'imageId': image_id, 'verifiedAt': evidence['verifiedAt'],
        'transport': 'VM_GATEWAY_NACOS_FEIGN_MYSQL',
        'checks': result['shopPostChecks'], 'allPassed': True,
        'activeShopAuthority': True, 'optionalAuthentication': True,
        'temporaryCredentialsStored': False,
    }
    (ROOT / 'docs/verification/content-shop-posts.json').write_text(
        json.dumps(shop_post_evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    feed_evidence = {
        'gitSha': sha, 'imageId': image_id, 'verifiedAt': evidence['verifiedAt'],
        'transport': 'VM_GATEWAY_NACOS_FEIGN_MYSQL',
        'checks': result['feedChecks'], 'allPassed': True,
        'recommendedCityAndDistrictRanking': True,
        'followingAuthoritativeRelation': True,
        'temporaryCredentialsStored': False,
    }
    (ROOT / 'docs/verification/content-feeds.json').write_text(
        json.dumps(feed_evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print('PASS: content interactions and post detail verified through Gateway and owned databases.')
