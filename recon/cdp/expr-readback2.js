(async () => {
  const u = new URL(location.href);
  const g = (k) => u.searchParams.get(k) || "";
  const courseId = g("courseId"), classId = g("classId"), workId = g("workId");
  const waid = g("workAnswerId");
  const first = await (await fetch(location.href, { credentials: "include" })).text();
  const enc = (first.match(/id="enc"[^>]*value="([^"]*)"/) || [])[1] || "";

  const out = [];
  for (let i = 0; i < 11; i++) {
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

    // ★ textarea（填空题答案在这里）
    const tas = [];
    const taList = doc.querySelectorAll("textarea[name]");
    for (let j = 0; j < taList.length; j++) {
      const nm = taList[j].getAttribute("name");
      if (nm && nm.includes(qid)) tas.push({ name: nm, value: taList[j].value });
    }
    // ★ 显示层（.jdt 富文本）—— 用户实际看到的
    const shown = [];
    const jdt = c.querySelectorAll(".jdt, [id^='ananas-editor-answer'], .Briefanswer");
    for (let j = 0; j < jdt.length; j++) {
      const el = jdt[j];
      const txt = (el.innerText || el.textContent || "").replace(/\s+/g, " ").trim();
      const aria = el.getAttribute("aria-label");
      if (txt || aria) shown.push({ id: el.id || el.className, text: txt.slice(0, 40), aria: aria || "" });
    }
    // input 里的答案（选择/判断）
    const inputs = {};
    const inp = doc.querySelectorAll("input[name]");
    for (let j = 0; j < inp.length; j++) {
      const nm = inp[j].getAttribute("name");
      if (nm && nm.includes(qid) && nm.startsWith("answer")) inputs[nm] = inp[j].value;
    }
    out.push({ index: i, qid, type, blankNum, textarea: tas, input答案: inputs, 显示层: shown });
  }
  return JSON.stringify(out, null, 1);
})()