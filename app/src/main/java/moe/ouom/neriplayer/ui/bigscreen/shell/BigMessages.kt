package moe.ouom.neriplayer.ui.bigscreen.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.bigscreen.component.BigText
import moe.ouom.neriplayer.ui.feedback.AppFeedbackHostEffect

/** 操作结果的提示，停在屏幕下方 */
@Composable
internal fun BoxScope.BigMessages() {
    val host = remember { SnackbarHostState() }
    AppFeedbackHostEffect(host)
    SnackbarHost(host, Modifier.align(Alignment.BottomCenter).padding(bottom = 28.dp)) { data ->
        Box(
            Modifier
                .background(MaterialTheme.colorScheme.inverseSurface, CircleShape)
                .padding(horizontal = 24.dp, vertical = 12.dp)
        ) {
            Text(data.visuals.message, style = BigText.title, color = MaterialTheme.colorScheme.inverseOnSurface, maxLines = 2)
        }
    }
}
