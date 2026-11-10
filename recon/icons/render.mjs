const task = await taskSpace("xxt icon preview");
const page = task.page("p1");
const htmlPath = "E:/xxt_auto/recon/icons/preview.html";
const outPath = "E:/xxt_auto/recon/icons/preview.png";

await page.goto("file:///" + htmlPath, { waitUntil: "domcontentloaded", timeout: 30000 });
await page.waitForTimeout(800);

const info = await page.evaluate(() => ({ w: document.body.scrollWidth, h: document.body.scrollHeight }));
console.log("body " + JSON.stringify(info));

const path = await page.screenshot({ path: outPath });
console.log("saved " + path);