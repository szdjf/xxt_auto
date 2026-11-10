package top.xxtauto.app.login

/**
 * 日志脱敏（铁律 4 的落地件）。
 *
 * 任何与登录相关的文本进入日志**之前**必须过这里。
 * AppState.addLog() 会把日志镜像到 logcat，所以一旦漏一次，密码或令牌就会留在系统日志里。
 */
object Redact {

    /** 形如 password=xxx / uname=xxx 的表单项 */
    private val formField = Regex("(?i)\\b(password|uname|pwd|passwd)=([^&\\s]*)")

    /** 手机号（学习通账号就是手机号，属于个人信息） */
    private val phoneLike = Regex("1[3-9]\\d{9}")

    /** 长随机串（cookie 值、enc、uuid 等） */
    private val longToken = Regex("[A-Za-z0-9_+/=.-]{24,}")

    fun of(text: String): String {
        var out = text.replace(formField) { m -> m.groupValues[1] + "=<hidden>" }
        out = out.replace(phoneLike, "1**********")
        out = out.replace(longToken, "<token>")
        return out
    }

    /** 只报数量，不报内容——用于 cookie 这类"知道有多少就够"的场合。 */
    fun countOnly(label: String, n: Int): String = "$label=<${n} 项，值已隐藏>"
}
