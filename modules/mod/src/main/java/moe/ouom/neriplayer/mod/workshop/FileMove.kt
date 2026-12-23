package moe.ouom.neriplayer.mod.workshop

import moe.ouom.neriplayer.mod.authoring.project.ScriptImport
import moe.ouom.neriplayer.mod.authoring.project.ScriptLinks
import moe.ouom.neriplayer.mod.authoring.ScriptScanner
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.mod.pack.PackPaths

/** 给包里的一个文件改名或者换个文件夹，指向它的路径一起改，它自己引用别人的也还对得上 */
object FileMove {
    /** [from] 要在包里，[to] 要还没有人用。新路径写得不对时抛出 `ManifestException` */
    fun apply(code: ModPackage, from: String, to: String): ModPackage {
        val moved = code.without(from).with(to, checkNotNull(code.read(from)))
        return code.sizes.keys.filter(PackPaths::isScript).fold(moved) { result, path ->
            val here = if (path == from) to else path
            val text = result.text(here).orEmpty()
            val changed = relinked(text, path, here, from, to)
            if (changed == text) result else result.with(here, changed)
        }
    }

    /** 原来在 [old]、现在在 [here] 的脚本里，每一处引用现在该怎么写 */
    private fun relinked(text: String, old: String, here: String, from: String, to: String): String {
        val imports = ScriptLinks.of(text, ScriptScanner(text).scan()).imports.sortedByDescending(ScriptImport::offset)
        val linked = imports.fold(text) { changed, link ->
            val target = PackPaths.resolve(old, link.path)
            if (target == null || (target != from && old == here)) changed
            else changed.replaceRange(link.offset, link.offset + link.path.length, written(link.path, here, if (target == from) to else target))
        }
        // 图片和数据在代码里写的是从根目录算起的完整路径
        return if (PackPaths.isScript(from)) linked else linked.replace("'$from'", "'$to'").replace("\"$from\"", "\"$to\"")
    }

    /** 从根目录写起的还从根目录写起 */
    private fun written(before: String, here: String, target: String): String =
        if (before.startsWith("/")) "/$target" else PackPaths.relative(here, target)
}
