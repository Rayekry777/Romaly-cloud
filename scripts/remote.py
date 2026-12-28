"""Key-only transport for the explicitly authorized test VM; never stores passwords."""
import argparse
import sys
import time
from pathlib import Path

HOST = '192.168.126.129'
USER = 'ub001'
REMOTE_ROOT = '/home/ub001/roamly-cloud'

def connect():
    import paramiko
    client = paramiko.SSHClient()
    client.load_host_keys(str(Path.home() / '.ssh/known_hosts'))
    client.connect(HOST, username=USER, key_filename=str(Path.home() / '.ssh/roamly_cloud_ed25519'),
                   look_for_keys=False, allow_agent=False, timeout=10)
    return client

def execute(client, command):
    _, out, err = client.exec_command(command)
    channel = out.channel
    while True:
        while channel.recv_ready():
            print(channel.recv(32768).decode('utf-8', errors='replace'), end='', flush=True)
        while channel.recv_stderr_ready():
            print(channel.recv_stderr(32768).decode('utf-8', errors='replace'),
                  file=sys.stderr, end='', flush=True)
        if channel.exit_status_ready() and not channel.recv_ready() and not channel.recv_stderr_ready():
            return channel.recv_exit_status()
        time.sleep(0.05)

if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('command')
    args = parser.parse_args()
    with connect() as client:
        sys.exit(execute(client, args.command))
