package moe.ouom.neriplayer.ui.viewmodel.recognition

import android.app.Application
import android.content.Intent
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.recognition.RecognitionNotifications
import moe.ouom.neriplayer.core.recognition.SystemAudio
import moe.ouom.neriplayer.core.recognition.microphoneAudio
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.platform.recognition.session.RecognitionProblem
import moe.ouom.neriplayer.platform.recognition.session.SongRecognitionSession
import moe.ouom.neriplayer.platform.recognition.session.SongRecognitionState
import moe.ouom.neriplayer.platform.recognition.session.Soundprint

/** 流程都在 [SongRecognitionSession] 里，这里接上设备。它跟着窗口走，页面来去时由页面告诉它 */
internal class SongRecognitionViewModel(
    application: Application,
    private val saved: SavedStateHandle
) : AndroidViewModel(application) {
    private val session = SongRecognitionSession(viewModelScope, AppSongRecognitionPorts(application))
    private var visible = true

    val state: StateFlow<SongRecognitionState> get() = session.state
    val soundprint: StateFlow<Soundprint> get() = session.soundprint

    /** 在系统的授权页和选文件的页面里停留时，应用可能被系统回收，回来还得记得要听的是哪一种 */
    val input: StateFlow<RecognitionInput> = saved.getStateFlow(INPUT, RecognitionInput.MICROPHONE)

    init {
        viewModelScope.launch {
            var running = false
            state.collect { now ->
                if (running && !now.running && !visible) announce(now)
                running = now.running
            }
        }
    }

    fun choose(choice: RecognitionInput) {
        if (state.value.running || input.value == choice) return
        saved[INPUT] = choice
        session.clear()
    }

    fun listenToMicrophone() = session.listenToMicrophone(microphoneAudio())

    @RequiresApi(Build.VERSION_CODES.Q)
    fun listenToSystem(consent: Intent) = session.listenToSystem(SystemAudio(getApplication(), consent))

    fun readFile(uri: String) = session.readFile(uri)

    fun report(problem: RecognitionProblem) = session.report(problem)

    fun stop() = session.stop()

    fun onShown() {
        visible = true
        RecognitionNotifications.clearResult(getApplication())
    }

    /**
     * 切到别的应用后系统不再给麦克风声音；识别系统声音时用户正是要切出去放歌，继续听。
     * 还在本应用里、只是去了别的页面（[appVisible]），就是不听了。
     */
    fun onHidden(appVisible: Boolean) {
        visible = false
        if (appVisible || input.value == RecognitionInput.MICROPHONE) session.stopHearing()
        // 没听出来的提示看过就行，下次打开不用再看到；去系统设置里开权限的，回来还要照着做
        if (appVisible && state.value.problem != null) session.clear()
    }

    private fun announce(result: SongRecognitionState) {
        val context = getApplication<Application>()
        val song = result.songs.firstOrNull()?.song
        if (song != null) {
            RecognitionNotifications.showResult(context, song.displayName(), song.displayArtist())
        } else {
            result.message(context.resources)?.let { RecognitionNotifications.showResult(context, it, text = null) }
        }
    }

    override fun onCleared() {
        session.stop()
    }

    private companion object {
        /** 窗口的保存状态是大家共用的，名字要认得出是谁的 */
        const val INPUT = "song_recognition_input"
    }
}
