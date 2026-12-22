package moe.ouom.neriplayer.ui.component.overlay

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** 弹窗里的说明文字，矮窗口或大字号下放不下时可以滚动看完 */
@Composable
internal fun DialogMessage(text: String) {
    Text(text, Modifier.verticalScroll(rememberScrollState()))
}
