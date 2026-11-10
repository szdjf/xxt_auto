package top.xxtauto.app.login

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 登录页 hidden input 解析回归测试。
 *
 * 背景（2026-11-04 实测）：学习通把 `value` 放在 `id` 前面，
 * 旧正则 `id="uuid"[^>]*value="..."` 永远匹配不到 → 自绘登录静默失败。
 * 这里固定住真实页面片段，防止以后再改回去。
 */
class LoginPageParseTest {

    /** 2026-11-04 从 passport2.chaoxing.com/login 抓到的真实片段。 */
    private val realPage = """
        <input type="hidden" id="pcxxtpage" name="pcxxtpage" value="0"/>
        <input type="hidden" id="needVcode" name="needVcode" value=""/>
        <input type="hidden" value="08cc82eac40a4777a6ddfbef881c90bc" id="uuid"/>
        <input type="hidden" value="effd7eb0a1de063ee36c02c8289e2b89" id="enc"/>
        <input type="hidden" value="" id="QRCodeTip"/>
    """.trimIndent()

    private val parser = LoginClient()

    @Test
    fun `真实页面能取到 uuid（value 在 id 前）`() {
        assertEquals("08cc82eac40a4777a6ddfbef881c90bc", parser.hiddenValue(realPage, "uuid"))
    }

    @Test
    fun `真实页面能取到 enc（value 在 id 前）`() {
        assertEquals("effd7eb0a1de063ee36c02c8289e2b89", parser.hiddenValue(realPage, "enc"))
    }

    @Test
    fun `旧写法 id 在前也要兼容`() {
        assertEquals("abc123", parser.hiddenValue("""<input id="uuid" value="abc123"/>""", "uuid"))
    }

    @Test
    fun `带其它属性干扰不影响`() {
        assertEquals(
            "v1",
            parser.hiddenValue("""<input type="hidden" name="x" value="v1" class="c" id="enc"/>""", "enc"),
        )
    }

    @Test
    fun `不存在的 id 返回 null`() {
        assertNull(parser.hiddenValue(realPage, "not-exist"))
    }

    @Test
    fun `id 是另一个 id 的子串时不误匹配`() {
        assertNull(parser.hiddenValue("""<input value="wrong" id="uuid2"/>""", "uuid"))
    }

    @Test
    fun `记录坑 旧正则确实取不到`() {
        val old = Regex("""id="uuid"[^>]*value="([^"]*)"""")
        assertNull(old.find(realPage)?.groupValues?.getOrNull(1))
    }
}
