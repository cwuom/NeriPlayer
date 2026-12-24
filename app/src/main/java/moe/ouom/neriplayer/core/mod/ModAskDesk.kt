package moe.ouom.neriplayer.core.mod

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import moe.ouom.neriplayer.mod.consent.ModConsent
import moe.ouom.neriplayer.mod.consent.ModConsentAnswer

/**
 * 要用户回答的内容排在这里，同一时间只有一个，后来的等着
 *
 * 只有一种例外：带内容块的弹窗里有按钮，点了以后还可能要问，等它关掉就等不到了，
 * 所以它自己的模组再问的事叠在它上面，也是一次一个
 */
internal class ModAskDesk {
    private val turn = Mutex()
    private val inside = Mutex()
    private val shown = MutableStateFlow<ModAsk?>(null)
    private val over = MutableStateFlow<ModAsk?>(null)
    private val deciding = MutableStateFlow<ModConsentAsk?>(null)
    val ask: StateFlow<ModAsk?> = shown.asStateFlow()

    /** 叠在 [ask] 上面的 */
    val above: StateFlow<ModAsk?> = over.asStateFlow()

    /** 权限和选项的询问，总在最上面 */
    val consent: StateFlow<ModConsentAsk?> = deciding.asStateFlow()

    suspend fun ask(request: ModAsk): JsonElement? =
        if (holdsBlocks { it.modName == request.modName }) inside.withLock { ask(request, over) } else turn.withLock { ask(request, shown) }

    private suspend fun ask(request: ModAsk, seat: MutableStateFlow<ModAsk?>): JsonElement? {
        seat.value = request
        try {
            return request.await()
        } finally {
            // 模组中途被停用时，还没回答的弹窗也一起收走
            seat.value = null
            withContext(NonCancellable + Dispatchers.Main.immediate) { request.leave() }
        }
    }

    /** 等太久说明人已经走开，算没有同意，不让弹窗一直挡着 */
    suspend fun consent(question: ModConsent): ModConsentAnswer =
        (if (holdsBlocks { it.dialog.owner?.id == question.mod.id }) inside else turn).withLock {
            val request = ModConsentAsk(question)
            deciding.value = request
            try {
                withTimeoutOrNull(CONSENT_WAIT_MILLIS) { request.await() } ?: ModConsentAnswer.Deny
            } finally {
                deciding.value = null
            }
        }

    /** 权限询问开着时别的内容都先等一等 */
    suspend fun awaitDecided() {
        deciding.first { it == null }
    }

    private inline fun holdsBlocks(isMine: (ModAsk) -> Boolean): Boolean = shown.value?.let { it.dialog.page != null && isMine(it) } == true

    private companion object {
        const val CONSENT_WAIT_MILLIS = 60_000L
    }
}
