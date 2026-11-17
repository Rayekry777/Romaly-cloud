"""Provision separate immutable XXL-JOB admin and executor environment files."""
from pathlib import Path
import re
import secrets

from remote import REMOTE_ROOT


ROOT = Path(__file__).resolve().parents[1]
RUNTIME = ROOT / '.runtime/xxl-job.env'


def parse(content):
    return dict(line.split('=', 1) for line in content.splitlines() if line and not line.startswith('#'))


def ensure_file(sftp, path, content):
    try:
        with sftp.open(path) as stream:
            existing = stream.read().decode('ascii')
        if existing != content:
            raise RuntimeError('Existing XXL-JOB configuration differs; refusing overwrite')
    except FileNotFoundError:
        with sftp.open(path, 'wx') as stream:
            stream.write(content)
        sftp.chmod(path, 0o600)
    if sftp.stat(path).st_mode & 0o077:
        raise RuntimeError('XXL-JOB environment requires mode 600')


def ensure_xxl_job_env(ssh):
    directory = REMOTE_ROOT + '/xxl-job'
    with ssh.open_sftp() as sftp:
        try:
            sftp.mkdir(directory, mode=0o700)
        except IOError:
            sftp.stat(directory)
        try:
            with sftp.open(directory + '/secrets.env') as stream:
                secret_content = stream.read().decode('ascii')
            if sftp.stat(directory + '/secrets.env').st_mode & 0o077:
                raise RuntimeError('XXL-JOB secret source requires mode 600')
            if RUNTIME.exists() and RUNTIME.read_text(encoding='ascii') != secret_content:
                raise RuntimeError('Local and remote XXL-JOB secrets differ; refusing overwrite')
            if not RUNTIME.exists():
                RUNTIME.write_text(secret_content, encoding='ascii')
        except FileNotFoundError:
            secret_content = (
                'XXL_JOB_DB_PASSWORD=' + secrets.token_hex(24) + '\n'
                'XXL_JOB_ACCESS_TOKEN=' + secrets.token_hex(32) + '\n'
                'XXL_JOB_ADMIN_PASSWORD=' + secrets.token_hex(24) + '\n')
            RUNTIME.write_text(secret_content, encoding='ascii')
            ensure_file(sftp, directory + '/secrets.env', secret_content)
        values = parse(secret_content)
        if not re.fullmatch(r'[a-f0-9]{48}', values.get('XXL_JOB_DB_PASSWORD', '')):
            raise RuntimeError('Invalid XXL-JOB database credential')
        if not re.fullmatch(r'[a-f0-9]{64}', values.get('XXL_JOB_ACCESS_TOKEN', '')):
            raise RuntimeError('Invalid XXL-JOB access token')
        if not re.fullmatch(r'[a-f0-9]{48}', values.get('XXL_JOB_ADMIN_PASSWORD', '')):
            raise RuntimeError('Invalid XXL-JOB administrator credential')
        admin = directory + '/admin.env'
        executor = directory + '/executor.env'
        ensure_file(sftp, admin, (
            'SPRING_DATASOURCE_URL=jdbc:mysql://mysql:3306/roamly_xxl_job?useUnicode=true&characterEncoding=UTF-8&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai\n'
            'SPRING_DATASOURCE_USERNAME=roamly_xxl_job\n'
            'SPRING_DATASOURCE_PASSWORD=' + values['XXL_JOB_DB_PASSWORD'] + '\n'
            'XXL_JOB_ACCESSTOKEN=' + values['XXL_JOB_ACCESS_TOKEN'] + '\n'))
        ensure_file(sftp, executor, (
            'XXL_JOB_ENABLED=true\n'
            'XXL_JOB_ADMIN_ADDRESSES=http://xxl-job-admin:8080/xxl-job-admin\n'
            'XXL_JOB_ACCESS_TOKEN=' + values['XXL_JOB_ACCESS_TOKEN'] + '\n'
            'XXL_JOB_EXECUTOR_ADDRESS=http://platform:9999\n'
            'XXL_JOB_EXECUTOR_PORT=9999\n'))
        return admin, executor, values
