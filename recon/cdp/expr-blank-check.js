(async () => {
  const CPI = "414308353";
  const lis = Array.from(document.querySelectorAll("ul.nav > li[data]"));
  const li = lis.find((x) => {
    const p = x.querySelector('div[role="option"] p');
    return p && p.innerText.trim() === "第二次作业";
  });
  if (!li) return JSON.stringify({ err: "没找到第二次作业" });
  const q = {};
  const u = new URL(li.getAttribute("data"));
  const ks = Array.from(u.searchParams.keys());
  for (let i = 0; i < ks.length; i++) q[ks[i]] = u.searchParams.get(ks[i]);

  const tw =
    location.origin + "/mooc-ans/work/phone/task-work?taskrefId=" + q.taskrefId +
    "&courseId=" + q.courseId + "&classId=" + q.clazzId + "&userId=" + q.userId +
    "&role=&source=0&enc_task=" + q.enc_task + "&cpi=" + CPI + "&vx=0&fromGroup=0";
  const h = await (await fetch(tw, { credentials: "include" })).text();
  const jump = (h.match(/\/work\/phone\/doHomeWork\?[^'"\\]+/) || [""])[0].replace(/&amp;/g, "&");
  const first = await (await fetch(location.origin + jump, { credentials: "include" })).text();
  const enc = (first.match(/id="enc"[^>]*value="([^"]*)"/) || [])[1] || "";
  const waid = (first.match(/id="workRelationAnswerId"[^>]*value="([^"]*)"/) || [])[1] || "";

  const out = [];
  for (let i = 0; i < 11; i++) {
    const sp = new URLSearchParams();
    sp.set("courseId", q.courseId); sp.set("classId", q.clazzId); sp.set("workId", q.taskrefId);
    sp.set("workAnswerId", waid); sp.set("knowledgeid", "0"); sp.set("enc", enc);
    sp.set("mooc", "1"); sp.set("source", "0"); sp.set("index", String(i));
    const hh = await (await fetch(location.origin + "/mooc-ans/work/phone/doHomeWork?" + sp.toString(), { credentials: "include" })).text();
    const doc = new DOMParser().parseFromString(hh, "text/html");
    const c = doc.querySelector("div.singleQuesId[data]");
    if (!c) break;
    const qid = c.getAttribute("data");
    const type = (doc.querySelector('input[name="type' + qid + '"]') || {}).value || "?";
    const blankNum = (doc.querySelector('input[name="blankNum' + qid + '"]') || {}).value;

    // 所有可能的答案字段
    const fields = {};
    const inputs = doc.querySelectorAll("input");
    for (let j = 0; j < inputs.length; j++) {
      const el = inputs[j];
      const nm = el.getAttribute("name") || el.getAttribute("id");
      if (!nm) continue;
      if (nm.includes(qid) && (nm.startsWith("answer") || nm.startsWith("type") || nm.startsWith("score") || nm.startsWith("blank"))) {
        fields[nm] = el.value;
      }
    }
    // 页面里可见的输入框（填空题的真实输入框）
    const visInputs = [];
    const all = doc.querySelectorAll("input[type=text], textarea, input:not([type])");
    for (let j = 0; j < all.length; j++) {
      const el = all[j];
      if (el.getAttribute("type") === "hidden") continue;
      visInputs.push({
        name: el.getAttribute("name") || el.getAttribute("id") || "(无name)",
        cls: el.className,
        value: el.value,
      });
    }
    // 答案卡片上的已选项（span 里带 selected / checked）
    const marked = [];
    const spans = c.querySelectorAll("span");
    for (let j = 0; j < spans.length; j++) {
      const el = spans[j];
      const cls = el.className || "";
      if (/selected|checked|on|active/i.test(cls)) {
        marked.push({ cls, text: (el.innerText || "").trim().slice(0, 30), orig: el.getAttribute("orichoice") });
      }
    }
    const stem = c.querySelector(".mark_subject");
    out.push({
      index: i, qid, type, blankNum,
      题干: stem ? stem.innerText.replace(/\s+/g, " ").trim().slice(0, 40) : "",
      答案字段: fields,
      可见输入框: visInputs,
      已选标记: marked,
    });
  }
  return JSON.stringify(out, null, 1);
})()