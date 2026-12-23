package moe.ouom.neriplayer.mod.authoring

import java.io.File
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.manifest.ModPermission
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantPromptTest {
    private val declarations = File(System.getProperty("neri.mod.docs"), "neri-mod.d.ts").readText()

    private fun prompt(chinese: Boolean) = ModAuthoring(
        { if (it == "neri-mod.d.ts") declarations else HostEngine.runtimeScript(it) }, { if (chinese) "zh" else "en" }
    ).prompt()

    @Test
    fun carriesEverythingAnAssistantNeeds() {
        val text = prompt(true).build(AssistantTask("在菜单里加一项"), example = "/** 示例 */")
        for (part in listOf("在菜单里加一项", "neri.http.fetch", "declare const neri: Neri.Api", "/** 示例 */", "完整的文件")) assertTrue(part, part in text)
        for (permission in ModPermission.entries) assertTrue(permission.id, "`${permission.id}`" in text)
        assertFalse("nothing to report yet", "日志" in text.substringAfter("## 可以参考"))
        println("prompt: ${text.length} characters")
    }

    /** 光有接口名字写不对，什么时候运行、有什么限制、怎样自查也要一起给 */
    @Test
    fun teachesHowToWriteBeforeListingTheApi() {
        for (chinese in listOf(true, false)) {
            val text = prompt(chinese).reference()
            val order = if (chinese) listOf("## 模组是怎样运行的", "## 步骤", "## 规则", "## 常见错误", "## 交之前自己查一遍", "## 权限", "## 接口的行为和限制", "## 接口\n")
            else listOf("## How a mod runs", "## Steps", "## Rules", "## Common mistakes", "## Check yourself", "## Permissions", "## Behaviour and limits", "## API\n")
            val positions = order.map(text::indexOf)
            assertEquals(order.zip(positions).toString(), positions.filter { it >= 0 }.sorted(), positions)
            for (tool in listOf("mod_api", "mod_check", "mod_run", "mod_preview", "mod_logs")) assertTrue(tool, "`$tool`" in text)
            assertTrue("limits of a hook", "`playback.resolve`" in text.substringAfter(order[6]).substringBefore(order[7]))
            println("reference: ${text.length} characters")
        }
        assertFalse("tools an ordinary chat does not have", "mod_run" in prompt(true).build(AssistantTask("x"), "/** */"))
    }

    @Test
    fun bringsTheExamplesThatFitTheTask() {
        val chinese = prompt(true).build(AssistantTask("在歌曲菜单里加一项，复制歌名和歌手"), "/** */")
        val related = chinese.substringAfter("## 可能用得上的接口").substringBefore("## 可以参考的写法")
        assertTrue(related, "neri.menu(" in related && "neri.ui.copy(" in related)
        val english = prompt(false).build(AssistantTask("Skip the lyrics lines with credits"), "/** */")
        assertTrue("lyrics.load" in english.substringAfter("## APIs you may need").substringBefore("## A working example"))
        assertFalse("nothing fits", "## APIs you may need" in prompt(false).build(AssistantTask("hm"), "/** */"))
    }

    @Test
    fun currentCodeReplacesTheExample() {
        val task = AssistantTask("", source = "/** mine */", problems = listOf("line 3: missing"), logs = listOf("E boom"))
        val text = prompt(false).build(task, example = "/** example */")
        assertTrue("/** mine */" in text && "- line 3: missing" in text && "E boom" in text)
        assertFalse("/** example */" in text)
        assertFalse("English prompts stay English", Regex("\\p{IsHan}").containsMatchIn(text.replace(declarations.trim(), "")))
    }

    @Test
    fun takesTheScriptOutOfAnAnswer() {
        val script = "/**\n * @neri 1\n */\nneri.menu({})"
        assertEquals("$script\n", extractScript("好的：\n```js\n$script\n```\n用法：\n```bash\nadb push\n```"))
        assertEquals("the longer of two", "$script\n", extractScript("```\n/** a */\n```\n```javascript\r\n$script\r\n```"))
        assertEquals("only code was copied", "$script\n", extractScript("\n$script\n"))
        assertNull(extractScript("我不确定你要什么"))
        assertNull(extractScript("```js\nconsole.log(1)\n```"))
    }

    @Test
    fun findsTheLineOfAFailure() {
        assertEquals(12, scriptLine("TypeError: x is not a function\n    at get (neri:neri.js:40)\n    at apply (mod.js:12:5)\n    at mod.js:90"))
        assertNull(scriptLine("out of memory"))
    }
}
