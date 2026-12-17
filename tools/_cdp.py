"""CDP 调试小程序：往手机 WebView 的当前页面里求值一段 JS。

用法: python _cdp.py "<js expression>" [--frame 关键字]
- 先看 /json 找页面 ws（默认 127.0.0.1:9333，adb forward 映射 webview_devtools_remote_<pid>）
- 统一用 Runtime.evaluate + awaitPromise, 返回 value 或 exceptionText
"""
import json
import sys
import urllib.request
import websocket

PORT = 9333


def pages():
    with urllib.request.urlopen(f"http://127.0.0.1:{PORT}/json", timeout=5) as r:
        return json.loads(r.read().decode("utf-8"))


def eval_in(ws_url: str, expr: str):
    ws = websocket.create_connection(ws_url, timeout=30)
    msg = {
        "id": 1,
        "method": "Runtime.evaluate",
        "params": {"expression": expr, "returnByValue": True, "awaitPromise": True},
    }
    ws.send(json.dumps(msg))
    while True:
        resp = json.loads(ws.recv())
        if resp.get("id") == 1:
            ws.close()
            return resp


if __name__ == "__main__":
    expr = sys.argv[1]
    ps = pages()
    if not ps:
        print("no page")
        sys.exit(1)
    p = ps[0]
    print("PAGE:", p.get("url", "")[:120], file=sys.stderr)
    res = eval_in(p["webSocketDebuggerUrl"], expr)
    r = res.get("result", {})
    if "exceptionDetails" in r:
        print("EXC:", json.dumps(r["exceptionDetails"], ensure_ascii=False)[:2000])
    else:
        v = r.get("result", {}).get("value")
        print(v if isinstance(v, str) else json.dumps(v, ensure_ascii=False)[:20000])