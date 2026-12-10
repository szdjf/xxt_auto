// 测提交接口的各种返回（含验证码分支）。
// 用法： node submit-probe.mjs <wsUrl>
// ⚠️ 默认只做**暂存**（tempSave=true）；传 --real 才用 tempSave=false。
const [wsUrl, ...flags] = process.argv.slice(2);
const REAL = flags.includes("--real");

const expr = `
(async () => {
  const dec = (s) => String(s).replace(/&amp;/g, "&").replace(/\\\\u002F/g, "/").replace(/\\\\\\//g, "/");
  const CP = "/mooc-ans";
  const REAL = ${REAL};
  const out = { real: REAL, steps: [] };

  // 定位作业
  const li = [...document.querySelectorAll("ul.nav > li[data]")].find((x) => {
    const p = x.querySelector('div[role="option"] p');
    return p && p.innerText.trim() === "作业20261022";
  });
  let enc="", waid="", cw="", cl="", wk="";
  if (li) {
    const q={}; new URL(li.getAttribute("data")).searchParams.forEach((v,k)=>{q[k]=v;});
    const twUrl = location.origin+CP+"/work/phone/task-work?taskrefId="+q.taskrefId+
      "&courseId="+q.courseId+"&classId="+q.clazzId+"&userId="+q.userId+
      "&role=&source=0&enc_task="+q.enc_task+"&cpi=414308353&vx=0&fromGroup=0";
    const twHtml = await (await fetch(twUrl,{credentials:"include"})).text();
    const j = dec((twHtml.match(/\\/work\\/phone\\/doHomeWork\\?[^'"\\\\]+/)||[""])[0]);
    if (!j) return JSON.stringify({err:"详情页没有跳转"});
    const first = await (await fetch(location.origin+j,{credentials:"include"})).text();
    enc=(first.match(/id="enc"[^>]*value="([^"]*)"/)||[])[1]||"";
    waid=(first.match(/id="workRelationAnswerId"[^>]*value="([^"]*)"/)||[])[1]||"";
    cw=j.match(/courseId=(\\d+)/)?.[1]||""; cl=j.match(/classId=(\\d+)/)?.[1]||"";
    wk=j.match(/workId=(\\d+)/)?.[1]||"";
  } else {
    const u=new URL(location.href);
    enc=u.searchParams.get("enc")||""; waid=u.searchParams.get("workAnswerId")||"";
    cw=u.searchParams.get("courseId")||""; cl=u.searchParams.get("classId")||"";
    wk=u.searchParams.get("workId")||"";
  }
  if (!enc||!wk) return JSON.stringify({err:"缺参数"});

  const mk=(i)=>{const p=new URLSearchParams();
    p.set("courseId",cw); p.set("classId",cl); p.set("workId",wk);
    p.set("workAnswerId",waid); p.set("knowledgeid","0"); p.set("enc",enc);
    p.set("mooc","1"); p.set("source","0"); p.set("index",String(i));
    return location.origin+CP+"/work/phone/doHomeWork?"+p.toString();};

  // 第 1 题的字段
  const h0=await (await fetch(mk(0),{credentials:"include"})).text();
  const doc0=new DOMParser().parseFromString(h0,"text/html");
  const c0=doc0.querySelector("div.singleQuesId[data]");
  if(!c0) return JSON.stringify({err:"取不到第1题"});
  const qid=c0.getAttribute("data");
  const answerField = doc0.querySelector('input[name="answers'+qid+'"]') ? "answers"+qid : "answer"+qid;

  const body=new URLSearchParams();
  doc0.querySelectorAll("input[name], input[id]").forEach((el)=>{
    const k=el.getAttribute("name")||el.getAttribute("id");
    if(!k||k===answerField||k==="type"+qid) return;
    body.set(k, el.value??"");
  });
  body.set(answerField,"A");
  body.set("type"+qid,"0");
  body.set("tempSave", REAL?"false":"true");

  const res=await fetch(location.origin+CP+"/work/phone/doNormalHomeWorkSubmit?tempSave="+(REAL?"false":"true"),{
    method:"POST", credentials:"include",
    headers:{"Content-Type":"application/x-www-form-urlencoded; charset=UTF-8"},
    body: body.toString(),
  });
  const txt=await res.text();
  out.http状态=res.status;
  out.响应=txt.slice(0,600);
  try{ const j=JSON.parse(txt); out.解析=j; out.需要验证码 = (j.status!==true) && /验证码|verify|code/i.test(j.msg||""); }catch{}
  return JSON.stringify(out,null,1);
})()
`;

const ws = new globalThis.WebSocket(wsUrl);
await new Promise((r, j) => {
  ws.onopen = r;
  ws.onerror = j;
});
let id = 0;
const pending = new Map();
ws.onmessage = (ev) => {
  const msg = JSON.parse(ev.data);
  if (msg.id && pending.has(msg.id)) {
    pending.get(msg.id)(msg);
    pending.delete(msg.id);
  }
};
function send(method, params) {
  const myId = ++id;
  return new Promise((r) => {
    pending.set(myId, r);
    ws.send(JSON.stringify({ id: myId, method, params }));
  });
}
const r = await send("Runtime.evaluate", { expression: expr, awaitPromise: true, returnByValue: true });
console.log(r.result?.result?.value ?? JSON.stringify(r.result));
ws.close();
process.exit(0);