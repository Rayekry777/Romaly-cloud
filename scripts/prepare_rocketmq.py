"""Fetch the official fixed release and verify the published SHA512 before extraction."""
import hashlib
from pathlib import Path
import urllib.request
import zipfile

ROOT = Path(__file__).resolve().parents[1]
VERSION = '5.3.1'
URL = f'https://archive.apache.org/dist/rocketmq/{VERSION}/rocketmq-all-{VERSION}-bin-release.zip'
SHA512 = ('f918887e395eb5a4b7b6036cf0e549530e0d92febfc71125b25f2a003d0ef4acd2ef36fd122a3a0f'
          '48731b17587653fe20822f40805b985e4c2449072fde854a')
BUILD = ROOT / '.runtime/rocketmq'


def prepare():
    BUILD.mkdir(exist_ok=True)
    archive = BUILD / 'rocketmq.zip'
    if not archive.exists() or hashlib.sha512(archive.read_bytes()).hexdigest() != SHA512:
        with urllib.request.urlopen(URL, timeout=60) as response, archive.open('wb') as stream:
            while chunk := response.read(1024 * 1024):
                stream.write(chunk)
    if hashlib.sha512(archive.read_bytes()).hexdigest() != SHA512:
        raise RuntimeError('Official RocketMQ release checksum mismatch')
    output = BUILD / 'distribution'
    with zipfile.ZipFile(archive) as package:
        roots = {n.split('/')[0] for n in package.namelist() if '/' in n}
        if len(roots) != 1:
            raise RuntimeError('Unexpected release layout')
        for entry in package.infolist():
            if entry.is_dir() or '/' not in entry.filename:
                continue
            relative = entry.filename.split('/', 1)[1]
            target = (output / relative).resolve()
            if not target.is_relative_to(output.resolve()):
                raise RuntimeError('Unsafe release path')
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(package.read(entry))
    print('PASS: official RocketMQ 5.3.1 release SHA512 matches; extracted under .runtime.')


if __name__ == '__main__':
    prepare()
