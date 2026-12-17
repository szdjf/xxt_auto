"""把 Network.getAllCookies 格式的备份回灌到手机 WebView（CDP Network.setCookie）。

用法: python _cookies_restore.py <backup.json> [--clear-first]
先 adb forward tcp:9333 localabstract:webview_devtools_remote_<pid>
"""
import json
import sys

sys.path.insert(0, r"E:\xxt_auto\tools")
import _cdp  # noqa: E402
import websocket  # noqa: E402


def call(ws, i, method, params):
    ws.send(json.dumps({"id": i, "method": method, "params": params}))
    while True:
        r = json.loads(ws.recv())
        if r.get("id") == i:
            return r


def main():
    path = sys.argv[1]
    clear = "--clear-first" in sys.argv
    ck = json.load(open(path, encoding="utf-8"))
    if isinstance(ck, dict):
        ck = ck.get("cookies", [])
    p = _cdp.pages()[0]
    ws = websocket.create_connection(p["webSocketDebuggerUrl"], timeout=30)
    i = 100
    if clear:
        cur = call(ws, i, "Network.getAllCookies", {}).get("result", {}).get("cookies", [])
        i += 1
        n = 0
        for c in cur:
            if "chaoxing.com" in c.get("domain", ""):
                call(ws, i, "Network.deleteCookies", {"name": c["name"], "domain": c["domain"], "path": c.get("path", "/")})
                i += 1
                n += 1
        print("deleted", n)
    ok = 0
    for c in ck:
        params = {
            "name": c["name"],
            "value": c.get("value", ""),
            "domain": c.get("domain", ""),
            "path": c.get("path", "/"),
            "secure": bool(c.get("secure")),
            "httpOnly": bool(c.get("httpOnly")),
        }
        if c.get("expires", -1) and c.get("expires", -1) > 0:
            params["expires"] = c["expires"]
        r = call(ws, i, "Network.setCookie", params)
        i += 1
        if r.get("result", {}).get("success"):
            ok += 1
        elif r.get("error"):
            print("ERR", c["name"], r["error"].get("message"))
    ws.close()
    print("set", ok, "/", len(ck))


if __name__ == "__main__":
    main()
