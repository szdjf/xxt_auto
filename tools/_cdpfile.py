"""从文件读 JS 并用 CDP 求值：python _cdpfile.py some.js"""
import sys

sys.path.insert(0, r"E:\xxt_auto\tools")
import _cdp

if __name__ == "__main__":
    expr = open(sys.argv[1], "r", encoding="utf-8").read()
    p = _cdp.pages()[0]
    res = _cdp.eval_in(p["webSocketDebuggerUrl"], expr)
    r = res.get("result", {})
    if "exceptionDetails" in r:
        print("EXC:", r["exceptionDetails"].get("exception", {}).get("description", "")[:1500])
    else:
        v = r.get("result", {}).get("value")
        print(v if isinstance(v, str) else __import__("json").dumps(v, ensure_ascii=False)[:60000])