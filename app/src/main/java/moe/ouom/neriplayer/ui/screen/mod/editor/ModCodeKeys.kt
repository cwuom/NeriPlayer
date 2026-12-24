package moe.ouom.neriplayer.ui.screen.mod.editor

import android.view.KeyEvent
import moe.ouom.neriplayer.mod.authoring.script.ScriptEdits

/** 外接键盘的快捷键，和常见的代码编辑器一致。Mac 键盘上用 ⌘ 代替 Ctrl */
internal object ModCodeKeys {
    fun handle(event: KeyEvent, page: ModEditorPageState): Boolean {
        // 屏幕键盘也会发按键事件，它的回车就是换行
        val hardware = event.flags and KeyEvent.FLAG_SOFT_KEYBOARD == 0
        val combined = event.isCtrlPressed || event.isMetaPressed || event.isAltPressed
        // Shift+Tab 是减少缩进，不能拿去选补全
        if (hardware && !combined && !event.isShiftPressed && page.popup && inSuggestions(event.keyCode, page)) return true
        val action = betweenFiles(event, page) ?: when {
            event.isCtrlPressed || event.isMetaPressed -> withControl(event, page)
            event.isAltPressed -> withAlt(event.keyCode, page)
            else -> plain(event, page)
        }
        action?.invoke()
        return action != null
    }

    private fun inSuggestions(keyCode: Int, page: ModEditorPageState): Boolean {
        val suggestions = page.viewModel.code.suggestions
        if (suggestions.isEmpty()) return false
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_DOWN -> page.chosen = (page.chosen + 1) % suggestions.size
            KeyEvent.KEYCODE_DPAD_UP -> page.chosen = (page.chosen + suggestions.size - 1) % suggestions.size
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_TAB -> page.accept(suggestions[page.chosen.coerceIn(suggestions.indices)])
            KeyEvent.KEYCODE_ESCAPE -> page.viewModel.code.dismissSuggestions()
            else -> return false
        }
        return true
    }

    /** 单个脚本时没有别的文件可去，按键留给编辑框自己 */
    private fun betweenFiles(event: KeyEvent, page: ModEditorPageState): (() -> Unit)? {
        if (!page.viewModel.files.isPackage) return null
        val control = event.isCtrlPressed || event.isMetaPressed
        return when (event.keyCode) {
            KeyEvent.KEYCODE_F12 -> page::followTarget
            KeyEvent.KEYCODE_B -> if (control) page::followTarget else null
            KeyEvent.KEYCODE_P -> if (control) page.files::show else null
            KeyEvent.KEYCODE_DPAD_LEFT -> if (event.isAltPressed) page::goBack else null
            else -> null
        }
    }

    private fun withControl(event: KeyEvent, page: ModEditorPageState): (() -> Unit)? = when (event.keyCode) {
        KeyEvent.KEYCODE_S, KeyEvent.KEYCODE_ENTER -> page::save
        KeyEvent.KEYCODE_F -> ({ page.find.show(replacing = false) })
        KeyEvent.KEYCODE_H -> ({ page.find.show(replacing = true) })
        KeyEvent.KEYCODE_G -> ({ page.find.show(replacing = false, query = ":") })
        KeyEvent.KEYCODE_SPACE -> page::suggest
        KeyEvent.KEYCODE_SLASH -> page::toggleComment
        KeyEvent.KEYCODE_D -> page::duplicateLines
        KeyEvent.KEYCODE_Y -> ({ page.view?.redo() })
        KeyEvent.KEYCODE_K -> if (event.isShiftPressed) ({ page.edit(ScriptEdits::deleteLines) }) else null
        KeyEvent.KEYCODE_EQUALS -> ({ page.resizeText(1f) })
        KeyEvent.KEYCODE_MINUS -> ({ page.resizeText(-1f) })
        else -> null
    }

    private fun withAlt(keyCode: Int, page: ModEditorPageState): (() -> Unit)? = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_UP -> ({ page.moveLines(up = true) })
        KeyEvent.KEYCODE_DPAD_DOWN -> ({ page.moveLines(up = false) })
        else -> null
    }

    private fun plain(event: KeyEvent, page: ModEditorPageState): (() -> Unit)? = when (event.keyCode) {
        KeyEvent.KEYCODE_TAB -> ({ page.edit(if (event.isShiftPressed) ScriptEdits::outdent else ScriptEdits::tab) })
        KeyEvent.KEYCODE_ESCAPE -> if (page.find.open) page::closeFind else null
        else -> null
    }
}
