import { defineConfig } from "vite";
import monkey from "vite-plugin-monkey";

/**
 * 构建配置：产出一个 Tampermonkey 可用的 .user.js。
 *
 * 边界说明（对应《开发文档》§12）：
 * - 这里只声明读取页面、读写本地设置所需的最小权限；
 * - 不存在任何与"提交作业"相关的路径或权限。
 */
export default defineConfig({
  plugins: [
    monkey({
      entry: "src/main.ts",
      userscript: {
        name: "xxt_auto",
        namespace: "https://github.com/local/xxt-auto",
        /** 必须与 src/main.ts 的 VERSION 和 App 的 versionName 保持一致（4.3.0）。 */
        version: "4.3.0",
        description: "学习通作业辅助：列出未交作业、填入答案草稿；含本地内嵌签到模块（零服务器依赖）",
        author: "local",
        license: "MIT",
        match: [
          "https://*.chaoxing.com/*",
          "https://i.mooc.chaoxing.com/*",
        ],
        // GM_xmlhttpRequest：签到接口在 mobilelearn.chaoxing.com，跨子域时用它绕开 CORS。
        grant: ["GM_setValue", "GM_getValue", "GM_deleteValue", "GM_xmlhttpRequest"],
        connect: ["*.chaoxing.com"],
        "run-at": "document-end",
      },
    }),
  ],
  build: {
    // 注入脚本对体积敏感（NFR-08：gzip 后 <300KB）
    //
    // ⚠️ **不能用默认的 oxc 压缩器**（2026-11-04 实测踩坑）：
    //    Vite 8 / rolldown 的 `target: "es2020"` 虽然生效，但 **oxc 压缩阶段会重新生成
    //    ES2021 的逻辑赋值运算符**（`s ||= x`）—— 那是 Chromium 83 不认识的语法，
    //    结果注入脚本在测试机上**直接抛 SyntaxError、整个脚本不执行**，
    //    表现为 App 一直停在「正在检查登录状态」。
    //    降级 target 管得住"降级"，管不住"压缩器自己造新语法"。
    //
    //    所以这里用 esbuild 压缩（它会正确地把 `||=` 降级成 `s = s || x`）。
    //    若 esbuild 未安装，就退回不压缩（体积仍远小于限制）。
    minify: "esbuild",
    sourcemap: true,
    // 【实测约束】测试机小米 8 的 WebView 是 Chromium 83.0.4103.101（Android 10）。
    // 目标机小米 14 Pro 会是 Chromium 12x+。为兼容最老的一端，编译目标钉在 es2020：
    // ES2021 的 replaceAll / Promise.any / 逻辑赋值（??=）在 Chromium 83 上不存在。
    target: "es2020",
  },
});
