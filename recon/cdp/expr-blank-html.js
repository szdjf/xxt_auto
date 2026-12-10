(async () => {
  const u = new URL(location.href);
  const g = (k) => u.searchParams.get(k) || "";
  const courseId = g("courseId"), classId = g("classId"), workId = g("workId");
  const waid = g("workAnswerId"), cpi = g("cpi");
  const first = await (await fetch(location.href, { credentials: "include" })).text();
  const enc = (first.match(/id="enc"[^>]*value="([^"]*)"/) || [])[1] || "";

  const sp = new URLSearchParams();
  sp.set("courseId", courseId); sp.set("classId", classId); sp.set("workId", workId);
  sp.set("workAnswerId", waid); sp.set("knowledgeid", "0"); sp.set("enc", enc);
  sp.set("mooc", "1"); sp.set("source", "0"); sp.set("index", "0");
  const hh = await (await fetch(location.origin + "/mooc-ans/work/phone/doHomeWork?" + sp.toString(), { credentials: "include" })).text();

  // 取出填空题那部分的原始 HTML
  const i = hh.indexOf("singleQuesId");
  const seg = hh.slice(Math.max(0, i - 300), i + 3200).replace(/\s+/g, " ");
  return JSON.stringify({ seg }, null, 1);
})()