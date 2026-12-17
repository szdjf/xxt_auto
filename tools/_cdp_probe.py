"""轮询手机 WebView 里的视频/任务点状态，打印一行一次。用法: python _cdp_probe.py <次数> <间隔秒>"""
import json
import sys
import time

sys.path.insert(0, r"E:\xxt_auto\tools")
import _cdp

N = int(sys.argv[1]) if len(sys.argv) > 1 else 10
GAP = float(sys.argv[2]) if len(sys.argv) > 2 else 2

EXPR = r"""
(()=>{
  const f=[...document.querySelectorAll('iframe')].find(x=>x.src.includes('modules/video'));
  const v=f&&f.contentDocument&&f.contentDocument.querySelector('video');
  const icons=[...document.querySelectorAll('.ans-job-icon')].map(e=>e.getAttribute('aria-label'));
  const fin=[...document.querySelectorAll('.ans-job-finished')].length;
  const docIf=[
    ...[...document.querySelectorAll('iframe')].filter(x=>/modules\/(pdf|doc|ppt)/.test(x.src)).map(x=>x.getAttribute('data')||'')
  ].map(s=>s.slice(0,90));
  return JSON.stringify({
    t: v?Math.round(v.currentTime*10)/10:null,
    dur: v&&isFinite(v.duration)?Math.round(v.duration*10)/10:null,
    paused: v?v.paused:null, ended: v?v.ended:null, rs: v?v.readyState:null,
    rate: v?v.playbackRate:null,
    fin, icons, docIf
  });
})()
"""

p = _cdp.pages()[0]
for i in range(N):
    res = _cdp.eval_in(p["webSocketDebuggerUrl"], EXPR)
    r = res.get("result", {}).get("result", {}).get("value")
    print(time.strftime("%H:%M:%S"), r, flush=True)
    if i < N - 1:
        time.sleep(GAP)