(async () => {
  const CPI="414308353";
  const lis=Array.from(document.querySelectorAll("ul.nav > li[data]"));
  const out=[];
  for(const li of lis){
    const opt=li.querySelector('div[role="option"]'); if(!opt) continue;
    const st=(opt.querySelector("span")||{innerText:""}).innerText.trim();
    const title=(opt.querySelector("p")||{innerText:""}).innerText.trim();
    if(!/第二次作业/.test(title)) continue;
    const q={}; const u=new URL(li.getAttribute("data"));
    const ks=Array.from(u.searchParams.keys());
    for(let i=0;i<ks.length;i++) q[ks[i]]=u.searchParams.get(ks[i]);
    const tw=location.origin+"/mooc-ans/work/phone/task-work?taskrefId="+q.taskrefId+
      "&courseId="+q.courseId+"&classId="+q.clazzId+"&userId="+q.userId+
      "&role=&source=0&enc_task="+q.enc_task+"&cpi="+CPI+"&vx=0&fromGroup=0";
    const h=await (await fetch(tw,{credentials:"include"})).text();
    out.push({
      标题:title, 状态:st,
      题型:(h.match(/共包含[^。]{0,80}。?/)||[""])[0].trim(),
      徽标:(h.match(/class="doneAgain"[^>]*>\s*<span>([^<]*)<\/span>/)||[])[1]||"",
      上次成绩:(h.match(/上次作业成绩\s*([\d.]+分)/)||[])[1]||"",
      打回理由:(h.match(/打回理由：<\/span>([^<]*)/)||[])[1]||"",
      redoTimes:(h.match(/redoTimes\s*=\s*parseInt\('(\d+)'\)\s*\+\s*parseInt\('(\d+)'\)\s*-\s*parseInt\('(\d+)'\)/)||[]).slice(1),
    });
  }
  return JSON.stringify(out,null,1);
})()