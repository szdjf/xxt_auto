(async () => {
  const cur = location.href;
  const other = cur.replace(/knowledgeid=\d+/i, 'knowledgeid=1234806036');
  const r = await fetch(other, { credentials: 'include' });
  const t = await r.text();
  const m = /"isPassed"\s*:\s*(true|false)/.exec(t);
  return 'cur=' + cur.slice(0, 160) + '\nother200=' + r.status + ' len=' + t.length + ' isPassed=' + (m ? m[1] : 'NONE') + '\nhasJob=' + t.includes('task-progress') + ' 已完成=' + t.includes('已完成');
})()