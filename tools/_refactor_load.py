import re

p = r"E:\xxt_auto\android\app\src\main\java\top\xxtauto\app\MainActivity.kt"
s = open(p, encoding="utf-8").read()

start_marker = "                    onShuakeLoadCourses = {"
end_marker = "                        }, 25_000L)\n                    },\n                    onShuakeSelectCourse"
a = s.index(start_marker)
b = s.index(end_marker, a) + len("                        }, 25_000L)\n                    },\n")
body = s[a:b]

new_call = "                    onShuakeLoadCourses = { loadShuakeCourses() },\n"
s = s[:a] + new_call + s[b:]

# 把原 lambda 体改写成私有方法（去掉 lambda 外壳，缩进减 8）
inner = body[len(start_marker):]  # 从 " {" 之后开始
inner = inner.rstrip()
assert inner.endswith("},"), inner[-20:]
inner = inner[:-2]  # 去掉 "},"
inner = inner.lstrip()
inner = inner.split("\n", 1)[1]  # 去掉第一行残注释 "{ /**"
inner = inner.replace("\n                        }, 25_000L)", "\n        }, 25_000L)")
# 去缩进：行首 24 空格 -> 8 空格
lines = []
for ln in inner.split("\n"):
    if ln.startswith(" " * 24):
        ln = ln[16:]
    lines.append(ln)
inner = "\n".join(lines)

method = (
    "\n    /**\n"
    "     * **拉课程（刷课页「拉取我的课程」/「刷新课程」/ 换号后自动重拉 共用）**。\n"
    "     *\n"
    "     * 2026-12-16 从 AppRoot 的 onShuakeLoadCourses lambda 里抽出来，\n"
    "     * 换号登录后 onAutoSession 也要调它，lambda 外部拿不到。\n"
    "     */\n"
    "    private fun loadShuakeCourses() {\n"
    + inner
    + "\n    }\n"
)

anchor = "\n    /** 自动刷课开/关时同步前台保活服务与后台驱动。 */"
assert anchor in s
s = s.replace(anchor, method + anchor, 1)

open(p, "w", encoding="utf-8").write(s)
print("ok")
