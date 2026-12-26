package moe.ouom.neriplayer.data.model.playback.effects

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/** 参数按下标平铺成一个数组交给音效引擎，两边差一位就会把一个滑块的值用到另一个效果上 */
class NeriDspParamsTest {
    @Test
    fun `every parameter has the index of the shared engine`() {
        val names = NeriDspParams::class.java.fields.filter { it.type == Int::class.javaPrimitiveType }
        val actual = names.associate { (if (it.name == "COUNT") "PARAM_COUNT" else it.name) to it.getInt(null) }

        assertEquals(sharedLayout().toSortedMap(), actual.toSortedMap())
    }

    /** 头文件里只有加法、乘法和前面出现过的名字；枚举没写值时比上一项大一 */
    private fun sharedLayout(): Map<String, Int> {
        val header = File(System.getProperty("neri.core.dsp"), "neri_dsp_params.h").readText()
        val values = LinkedHashMap<String, Int>()
        fun evaluate(expression: String) = expression.split('+').sumOf { term ->
            term.split('*').map(String::trim).fold(1) { product, factor -> product * (factor.toIntOrNull() ?: values.getValue(factor)) }
        }
        var previous = -1
        for (match in Regex("""(?m)^(?:constexpr int |    )(k[A-Z]\w*)(?: = ([^,;]+))?[,;]?$""").findAll(header)) {
            val (name, expression) = match.destructured
            previous = if (expression.isEmpty()) previous + 1 else evaluate(expression)
            values[name] = previous
        }
        return (values - "kParamLayoutVersion").mapKeys { (name, _) ->
            name.removePrefix("k").replace(Regex("(?<=[a-z])(?=[A-Z0-9])"), "_").uppercase()
        }
    }
}
