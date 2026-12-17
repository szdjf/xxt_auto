"""导出手机 WebView 全部 cookie：python _cookies_dump.py  → tools/_cookies.json"""
import json
import sys
import urllib.request
import websocket

sys.path.insert(0, r"E:\xxt_auto\tools")
import _cdp

if __name__ == "__main__":
    p = _cdp.pages()[0]
    ws = websocket.create_connection(p["webSocketDebuggerUrl"], timeout=30)
    ws.send(json.dumps({"id": 1, "method": "Network.getAllCookies"}))
    while True:
        resp = json.loads(ws.recv())
        if resp.get("id") == 1:
            ws.close()
            break
    cookies = resp["result"]["cookies"]
    json.dump(cookies, open(r"E:\xxt_auto\tools\_cookies.json", "w", encoding="utf-8"), ensure_ascii=False, indent=0)
    print("cookies:", len(cookies))
    for c in cookies:
        if "chaoxing" in c["domain"]:
            print(c["domain"], c["name"], str(c["value"])[:24], "httpOnly=", c.get("httpOnly"))