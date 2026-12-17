import socket, threading, select, sys

LISTEN = ('127.0.0.1', 7890)

def pipe(a, b):
    try:
        while True:
            r, _, _ = select.select([a, b], [], [], 60)
            if not r:
                break
            for s in r:
                data = s.recv(65536)
                if not data:
                    return
                (b if s is a else a).sendall(data)
    except Exception:
        pass
    finally:
        try: a.close()
        except Exception: pass
        try: b.close()
        except Exception: pass

def handle(c):
    try:
        data = b''
        while b'\r\n\r\n' not in data and len(data) < 65536:
            chunk = c.recv(4096)
            if not chunk:
                c.close(); return
            data += chunk
        head, rest = data.split(b'\r\n\r\n', 1)
        line = head.split(b'\r\n')[0].decode('latin1')
        method, target, _ = line.split(' ', 2)
        if method.upper() == 'CONNECT':
            host, port = target.rsplit(':', 1)
            up = socket.create_connection((host, int(port)), 15)
            c.sendall(b'HTTP/1.1 200 Connection Established\r\n\r\n')
            if rest:
                up.sendall(rest)
            threading.Thread(target=pipe, args=(c, up), daemon=True).start()
        else:
            # plain http proxy
            from urllib.parse import urlparse
            u = urlparse(target)
            host, port = u.hostname, u.port or 80
            path = u.path or '/'
            if u.query: path += '?' + u.query
            up = socket.create_connection((host, port), 15)
            lines = head.split(b'\r\n')[1:]
            req = f'{method} {path} HTTP/1.1\r\n'.encode() + b'\r\n'.join(lines) + b'\r\n\r\n' + rest
            up.sendall(req)
            threading.Thread(target=pipe, args=(c, up), daemon=True).start()
    except Exception as e:
        try: c.close()
        except Exception: pass

def main():
    s = socket.socket()
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    s.bind(LISTEN)
    s.listen(50)
    print('proxy listening on', LISTEN, flush=True)
    while True:
        c, _ = s.accept()
        threading.Thread(target=handle, args=(c,), daemon=True).start()

if __name__ == '__main__':
    main()