"""在手机 WebView 的顶层页 + 同源 iframe 里挂钩 XHR/fetch/sendBeacon，把请求 URL 记到 __reqs。

用法: python _cdp_hook.py        # 装钩子
      python _cdp_hook.py dump   # 打印记录的请求
"""
import sys

sys.path.insert(0, r"E:\xxt_auto\tools")
import _cdp

INSTALL = r"""
(()=>{
  function hookWindow(w, tag) {
    if (!w || w.__xxtHooked) return;
    w.__xxtHooked = true;
    w.__reqs = [];
    try {
      const open = w.XMLHttpRequest.prototype.open;
      w.XMLHttpRequest.prototype.open = function (m, u) {
        try { w.__reqs.push(tag + ' XHR ' + m + ' ' + String(u).slice(0, 200)); } catch (e) {}
        return open.apply(this, arguments);
      };
    } catch (e) {}
    try {
      const of = w.fetch;
      w.fetch = function (u) {
        try { w.__reqs.push(tag + ' FETCH ' + String(u && u.url || u).slice(0, 200)); } catch (e) {}
        return of.apply(this, arguments);
      };
    } catch (e) {}
    try {
      const ob = w.navigator.sendBeacon;
      w.navigator.sendBeacon = function (u) {
        try { w.__reqs.push(tag + ' BEACON ' + String(u).slice(0, 200)); } catch (e) {}
        return ob.apply(this, arguments);
      };
    } catch (e) {}
  }
  hookWindow(window, 'top');
  for (const f of document.querySelectorAll('iframe')) {
    try { hookWindow(f.contentWindow, f.src.slice(0, 60)); } catch (e) {}
  }
  return 'hooked ' + document.querySelectorAll('iframe').length + ' iframes';
})()
"""

DUMP = r"""
(()=>{
  const out = { top: (window.__reqs || []).slice(-40) };
  for (const f of document.querySelectorAll('iframe')) {
    try { out[f.src.slice(0, 60)] = ((f.contentWindow.__reqs || []).slice(-40)); } catch (e) {}
  }
  return JSON.stringify(out);
})()
"""

if __name__ == "__main__":
    p = _cdp.pages()[0]
    expr = DUMP if len(sys.argv) > 1 and sys.argv[1] == "dump" else INSTALL
    res = _cdp.eval_in(p["webSocketDebuggerUrl"], expr)
    r = res.get("result", {})
    if "exceptionDetails" in r:
        print("EXC", r["exceptionDetails"].get("exception", {}).get("description", "")[:800])
    else:
        print(r.get("result", {}).get("value"))