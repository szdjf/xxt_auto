"""限速静态文件服务器：给更新下载做真机测试用。

用法: python _throttle_server.py <文件路径> [端口] [每秒字节数]
支持 Range 请求（DownloadManager 续传要用），单线程顺序服务。
"""
import http.server
import os
import re
import socketserver
import sys
import time

PATH = os.path.abspath(sys.argv[1])
PORT = int(sys.argv[2]) if len(sys.argv) > 2 else 8899
RATE = int(sys.argv[3]) if len(sys.argv) > 3 else 500 * 1024
SIZE = os.path.getsize(PATH)


class H(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *a):
        sys.stderr.write("%s %s\n" % (self.address_string(), fmt % a))

    def do_GET(self):
        rng = self.headers.get("Range")
        start, end = 0, SIZE - 1
        m = re.match(r"bytes=(\d+)-(\d*)", rng or "")
        if m:
            start = int(m.group(1))
            end = int(m.group(2)) if m.group(2) else SIZE - 1
        end = min(end, SIZE - 1)
        length = end - start + 1
        self.send_response(206 if m else 200)
        self.send_header("Content-Type", "application/vnd.android.package-archive")
        self.send_header("Content-Length", str(length))
        self.send_header("Accept-Ranges", "bytes")
        if m:
            self.send_header("Content-Range", f"bytes {start}-{end}/{SIZE}")
        self.end_headers()
        chunk = 16 * 1024
        sent = 0
        t0 = time.time()
        with open(PATH, "rb") as f:
            f.seek(start)
            while sent < length:
                n = min(chunk, length - sent)
                b = f.read(n)
                if not b:
                    break
                try:
                    self.wfile.write(b)
                except Exception:
                    return
                sent += len(b)
                # 限速
                delay = sent / RATE - (time.time() - t0)
                if delay > 0:
                    time.sleep(delay)

    def do_HEAD(self):
        self.send_response(200)
        self.send_header("Content-Type", "application/vnd.android.package-archive")
        self.send_header("Content-Length", str(SIZE))
        self.send_header("Accept-Ranges", "bytes")
        self.end_headers()


class S(socketserver.ThreadingTCPServer):
    allow_reuse_address = True
    daemon_threads = True


if __name__ == "__main__":
    print(f"serving {PATH} ({SIZE} bytes) on :{PORT} at {RATE}B/s", flush=True)
    S(("127.0.0.1", PORT), H).serve_forever()
