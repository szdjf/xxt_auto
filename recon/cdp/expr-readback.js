(async () => {
  // 直接用**当前页面**的 work 参数回读各题答案（不依赖列表页）
  const u = new URL(location.href);
  const g = (k) => u.searchParams.get(k) || "";
  const courseId = g("courseId"), classId = g("classId"), workId = g("workId");
  const waid = g("workAnswerId"), cpi = g("cpi");
  if (!courseId || !workId) return JSON.stringify({ err: "当前页不是答题页", url: location.href });

  const first = await (await fetch(location.href, { credentials: "include" })).text();
  const enc = (first.match(/id="enc"[^>]*value="([^"]*)"/) || [])[1] || "";

  const out = [];
  for (let i = 0; i < 12; i++) {
    const sp = new URLSearchParams();
    sp.set("courseId", courseId); sp.set("classId", classId); sp.set("workId", workId);
    sp.set("workAnswerId", waid); sp.set("knowledgeid", "0"); sp.set("enc", enc);
    sp.set("mooc", "1"); sp.set("source", "0"); sp.set("index", String(i));
    const hh = await (await fetch(location.origin + "/mooc-ans/work/phone/doHomeWork?" + sp.toString(), { credentials: "include" })).text();
    const doc = new DOMParser().parseFromString(hh, "text/html");
    const c = doc.querySelector("div.singleQuesId[data]");
    if (!c) break;
    const qid = c.getAttribute("data");
    const type = (doc.querySelector('input[name="type' + qid + '"]') || {}).value || "?";
    const blankNum = (doc.querySelector('input[name="blankNum' + qid + '"]') || {}).value;
    const vals = {};
    const inputs = doc.querySelectorAll("input");
    for (let j = 0; j < inputs.length; j++) {
      const el = inputs[j];
      const nm = el.getAttribute("name") || "";
      if (!nm.includes(qid)) continue;
      if (!nm.startsWith("answer")) continue;
      vals[nm] = el.value;
    }
    const visible = [];
    const all = doc.querySelectorAll("input:not([type=hidden])");
    for (let j = 0; j < all.length; j++) {
      const el = all[j];
      if (el.getAttribute("name") === "inputCode") continue;
      visible.push({ name: el.getAttribute("name") || "(无)", value: el.value });
    }
    out.push({ index: i, qid, type, blankNum, 答案字段: vals, 可见输入框: visible });
  }
  return JSON.stringify(out, null, 1);
})()