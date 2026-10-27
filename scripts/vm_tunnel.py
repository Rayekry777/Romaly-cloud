"""Loopback-only SSH forwarding into an isolated Compose network."""
import contextlib
import select
import socketserver
import threading


@contextlib.contextmanager
def forward(client, remote_host, remote_port):
    class Handler(socketserver.BaseRequestHandler):
        def handle(self):
            channel = client.get_transport().open_channel(
                'direct-tcpip', (remote_host, remote_port), self.request.getpeername())
            try:
                while True:
                    readable, _, _ = select.select([self.request, channel], [], [], 1)
                    if self.request in readable:
                        data = self.request.recv(32768)
                        if not data: break
                        channel.sendall(data)
                    if channel in readable:
                        data = channel.recv(32768)
                        if not data: break
                        self.request.sendall(data)
            except (ConnectionResetError, BrokenPipeError):
                # A terminated test JVM closes pooled sockets without an orderly shutdown.
                pass
            finally:
                channel.close()

    class Server(socketserver.ThreadingTCPServer):
        daemon_threads = True

    with Server(('127.0.0.1', 0), Handler) as server:
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try: yield server.server_address[1]
        finally:
            server.shutdown()
            thread.join()


def container_ip(client, name):
    if name not in {'roamly-baseline-mysql-1', 'roamly-baseline-redis-1',
                    'roamly-cloud-mysql-1', 'roamly-cloud-redis-1', 'roamly-cloud-nacos-1',
                    'roamly-cloud-identity-1', 'roamly-cloud-platform-1',
                    'roamly-cloud-merchant-1', 'roamly-cloud-trade-1',
                    'roamly-cloud-content-1', 'roamly-cloud-product-1',
                    'roamly-cloud-finance-1', 'roamly-cloud-support-1'}:
        raise ValueError('Not an authorized test container')
    _, out, err = client.exec_command(
        'docker inspect -f \'{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}\' '+name)
    value = out.read().decode().strip()
    if out.channel.recv_exit_status() != 0:
        raise RuntimeError(err.read().decode())
    import ipaddress
    ipaddress.ip_address(value)
    return value
