(() => {
  const h = document.documentElement.outerHTML;
  const dec = (s) => s.replace(/&quot;/g, '"').replace(/\s+/g, ' ');
  const out = [];
  const re = /"isPassed"\s*:\s*(true|false)/g;
  let m;
  while ((m = re.exec(h))) {
    out.push(m[1] + ' :: ' + dec(h.slice(Math.max(0, m.index - 320), m.index + 60)).slice(-300));
  }
  const icons = [...document.querySelectorAll('.ans-job-icon')].map(
    (e) => e.getAttribute('aria-label') + ' | cls=' + (e.closest('.ans-attach-ct')?.className || '')
  );
  return 'isPassed hits ' + out.length + '\n' + out.join('\n') + '\n\nICONS:\n' + icons.join('\n');
})()