package moe.ouom.neriplayer.core.player.service.presentation

import moe.ouom.neriplayer.common.appicon.AppIconStore
import moe.ouom.neriplayer.core.player.service.AudioPlayerService
import moe.ouom.neriplayer.core.player.service.PlaybackMediaButtonReceiver
import moe.ouom.neriplayer.core.player.service.notification.FLYME_TICKER_ICON_KEY
import moe.ouom.neriplayer.core.player.service.notification.FLYME_TICKER_ICON_SWITCH_KEY
import moe.ouom.neriplayer.core.player.service.notification.FlymeStatusBarLyricSupport
import moe.ouom.neriplayer.core.player.service.notification.ServiceWidgetLabels
import moe.ouom.neriplayer.core.player.service.notification.StatusBarLyricNotificationState
import moe.ouom.neriplayer.core.player.service.notification.resolveFlymeStatusBarLyricTicker
import moe.ouom.neriplayer.core.player.service.notification.favoriteActionIcon
import moe.ouom.neriplayer.core.player.service.notification.favoriteActionTitle
import moe.ouom.neriplayer.core.player.service.notification.floatingLyricsActionIcon
import moe.ouom.neriplayer.core.player.service.notification.floatingLyricsActionTitle
import moe.ouom.neriplayer.core.player.service.notification.playbackControlActionChoice
import moe.ouom.neriplayer.core.player.service.notification.serviceNotificationTitle
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.MediaMetadata
import android.net.Uri
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.view.KeyEvent
import androidx.annotation.DrawableRes
import androidx.annotation.VisibleForTesting
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.PendingIntentCompat
import androidx.core.content.IntentCompat
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.feature.player.R as PlaybackR
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.util.media.IsLandHelp
import moe.ouom.neriplayer.util.media.isShareablePublicHttpUrl
import moe.ouom.neriplayer.core.player.service.car.CompatMediaSessionCallback
import moe.ouom.neriplayer.core.player.service.car.artwork.CarArtworkProvider
import moe.ouom.neriplayer.core.player.service.car.sessionRepeatMode
import moe.ouom.neriplayer.core.player.service.car.sessionShuffleMode
import moe.ouom.neriplayer.core.player.service.car.carMediaSessionQueue
import moe.ouom.neriplayer.core.player.presentation.widget.PlaybackWidgetState
import java.util.UUID

private const val MEDIA_NOTIFICATION_PUBLICATION_TOKEN = "moe.ouom.neriplayer.media.publication"

/** 后台受限时系统会不报错地忽略 startForeground，超过这个时间改回 notify，要早于最后一次补发（3 秒） */
private const val FOREGROUND_QUEUE_LIMIT_MS = 2_000L

private data class QueuedForegroundNotification(val token: String, val deadlineMs: Long)

internal data class PlaybackServiceNotificationRenderInputs(
    val song: SongItem?,
    val text: String,
    val audioRouteMuted: Boolean,
    val playbackControlPlaying: Boolean,
    val favorite: Boolean,
    val interactiveFavorite: Boolean,
    val floatingLyricsEnabled: Boolean,
    val lyricState: StatusBarLyricNotificationState,
    val artwork: Bitmap?,
    val shareUrl: String?,
    val title: String = serviceNotificationTitle(song),
)

internal fun resolveXiaomiIslandShare(song: SongItem?, shareUrl: String?): Pair<SongItem, String>? {
    val currentSong = song ?: return null
    val publicUrl = shareUrl?.takeIf(::isShareablePublicHttpUrl) ?: return null
    return currentSong to publicUrl
}

internal fun mediaButtonKeyEvent(intent: Intent?): KeyEvent? {
    val mediaButtonIntent = intent ?: return null
    if (mediaButtonIntent.action != Intent.ACTION_MEDIA_BUTTON) return null
    return IntentCompat.getParcelableExtra(
        mediaButtonIntent,
        Intent.EXTRA_KEY_EVENT,
        KeyEvent::class.java,
    )
}

/**
 * 会话创建时先发布可用操作：系统默认按键处理在 PlaybackState 为空时把所有动作视为不可用，
 * 冷启动初始化期间的切歌、播放键会被直接丢弃。
 */
internal fun initialMediaSessionPlaybackState(): PlaybackState = PlaybackState.Builder()
    .setActions(mediaSessionPlaybackActions())
    .setState(PlaybackState.STATE_NONE, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 0f)
    .build()

/**
 * 登记媒体按键接收器：会话释放或进程被回收后，系统把耳机按键转发到这里重新拉起播放服务。
 */
private fun MediaSession.registerMediaButtonReceiver(context: Context) {
    val receiver = ComponentName(context, PlaybackMediaButtonReceiver::class.java)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        setMediaButtonBroadcastReceiver(receiver)
        return
    }
    @Suppress("DEPRECATION") // API 31 起由 setMediaButtonBroadcastReceiver 取代，低版本只有这个入口
    setMediaButtonReceiver(mediaButtonReceiverPendingIntent(context, receiver))
}

/** 系统投递时才填入 EXTRA_KEY_EVENT，必须可变，否则接收器拿不到按键；目标组件已显式指定 */
internal fun mediaButtonReceiverPendingIntent(context: Context, receiver: ComponentName): PendingIntent =
    checkNotNull(
        PendingIntentCompat.getBroadcast(
            context,
            0,
            Intent(Intent.ACTION_MEDIA_BUTTON).setComponent(receiver),
            0,
            true,
        )
    )

internal interface PlaybackServicePresentationPort {
    fun initializeSession(callback: MediaSession.Callback)
    fun sessionOrNull(): MediaSession?
    fun audioAttributes(): AudioAttributes
    fun releaseSessionAfterForegroundFailure(reason: String)
    fun releaseSessionForDestroy()
    fun ensureNotificationChannel()
    fun buildBootstrapNotification(): Notification
    fun buildMinimalForegroundNotification(): Notification
    fun buildNotification(inputs: PlaybackServiceNotificationRenderInputs): Notification
    fun publishNotification(inputs: PlaybackServiceNotificationRenderInputs)
    fun notificationPublicationToken(): String? = null
    fun isNotificationPublicationCurrent(token: String): Boolean = false
    fun hasInstalledWidgets(): Boolean
    fun publishWidget(state: PlaybackWidgetState, artwork: Bitmap?)
    fun publishWidgetProgress(state: PlaybackWidgetState)
    fun setMetadata(metadata: MediaMetadata)
    /**
     * 更新会话队列。
     *
     * AOSP 蓝牙栈的 MediaPlayerWrapper.isMetadataSynced() 会比较队列当前项与当前 metadata 的
     * title/artist, 不一致时不立即下发, 而是等 CALLBACK_TIMEOUT_MS(2 秒), 期间的所有更新都会被丢弃。
     * 蓝牙歌词下 metadata 的 TITLE 是随进度变化的歌词, 队列当前项必须跟着变。
     */
    fun setQueue(
        songs: List<SongItem>,
        selectedIndex: Int,
        currentItemTitleOverride: String?,
        currentItemSubtitleOverride: String?,
    )
    /** 当前媒体会话的身份, 用于判断会话是否被替换过 */
    fun sessionIdentity(): Any? = null
    fun artworkUri(song: SongItem): String?
    suspend fun publishArtwork(song: SongItem, bitmap: Bitmap, source: String?): String?
    fun setPlaybackState(state: PlaybackState)
    fun setPlaybackModes(modes: PlaybackServiceModes)
    fun dispatchMediaButtonIntent(intent: Intent?)
    fun elapsedRealtime(): Long
    fun localizedString(resId: Int, arg: String?): String
    fun widgetLabels(): ServiceWidgetLabels
}

internal class AndroidPlaybackServicePresentationPort(
    private val context: Context,
    /** 用 startForeground 更新通知，服务不在前台或系统拒绝时返回 false */
    private val postForegroundNotification: (Notification) -> Boolean = { false },
) : PlaybackServicePresentationPort {
    private val localizedContext: Context
        get() = LanguageManager.applyLanguage(context)

    private val audioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()
    @VisibleForTesting internal var mediaSession: MediaSession? = null
    /** 包住 [mediaSession] 的支持库会话，随机和循环只能经它对外发布 */
    @VisibleForTesting internal var compatSession: MediaSessionCompat? = null
        private set
    private val notificationGeneration = UUID.randomUUID().toString()
    private var notificationSequence = 0L
    private var lastNotificationPublicationToken: String? = null
    /** 临时通知起，最近一条交给 startForeground、还没确认系统已经发布的通知 */
    private var queuedForeground: QueuedForegroundNotification? = null

    override fun initializeSession(callback: MediaSession.Callback) {
        val session = MediaSession(context, "NeriPlayerSession")
        mediaSession = session
        compatSession = MediaSessionCompat.fromMediaSession(context, session)
            .apply { setCallback(CompatMediaSessionCallback(callback)) }
        session.setPlaybackToLocal(audioAttributes)
        setPlaybackState(initialMediaSessionPlaybackState())
        session.registerMediaButtonReceiver(context)
        session.registerSessionActivity()
        session.isActive = true
    }

    /**
     * 车联宿主和系统媒体面板通过会话的启动入口回到播放器，不设置时外部控制器拿不到任何界面。
     * 入口缺失只影响跳转，不能挡住会话创建。
     */
    private fun MediaSession.registerSessionActivity() {
        runCatching { setSessionActivity(mainActivityPendingIntent()) }
            .onFailure { NPLogger.w("NERI-APS", "media session activity unavailable", it) }
    }

    override fun sessionOrNull(): MediaSession? = mediaSession

    override fun audioAttributes(): AudioAttributes = audioAttributes

    override fun releaseSessionAfterForegroundFailure(reason: String) {
        val session = mediaSession ?: return
        // 置空后服务存活时的下一次启动会新建会话，不会继续把控制挂在已释放的会话上
        mediaSession = null
        releaseSessionSafely(session, "media session release failed after FGS failure reason=$reason")
    }

    override fun releaseSessionForDestroy() {
        val session = mediaSession ?: return
        mediaSession = null
        releaseSessionSafely(session, "media session release failed")
    }

    private fun releaseSessionSafely(session: MediaSession, failureMessage: String) {
        CarArtworkProvider.setSessionArtwork(context, null)
        runCatching { releaseSession(session) }
            .onFailure { NPLogger.w("NERI-APS", failureMessage, it) }
    }

    override fun ensureNotificationChannel() {
        val manager = NotificationManagerCompat.from(context)
        val channelName = localizedContext.getString(PlaybackR.string.notification_channel_playback)
        val channel = manager.getNotificationChannel(AudioPlayerService.CHANNEL_ID)
            ?: NotificationChannel(
                AudioPlayerService.CHANNEL_ID,
                channelName,
                NotificationManager.IMPORTANCE_LOW,
            )
        channel.name = channelName
        manager.createNotificationChannel(channel)
    }

    /** 只用来立即交给 startForeground，之后的完整通知要排在它后面 */
    override fun buildBootstrapNotification(): Notification {
        val builder = Notification.Builder(context, AudioPlayerService.CHANNEL_ID)
            .setSmallIcon(AppIconStore.notificationIconRes(context))
            .setContentTitle(localizedContext.getString(CoreCommonR.string.app_name))
            .setContentText(localizedContext.getString(CoreCommonR.string.player_notification_preparing))
            .setContentIntent(mainActivityPendingIntent())
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .applyForegroundServiceBehavior()
        mediaSession?.let { session ->
            builder.setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken))
        }
        return builder.build().withPublicationToken().also { notification ->
            queuedForeground = QueuedForegroundNotification(
                notification.publicationToken(), SystemClock.elapsedRealtime() + FOREGROUND_QUEUE_LIMIT_MS,
            )
        }
    }

    override fun buildMinimalForegroundNotification(): Notification =
        NotificationCompat.Builder(context, AudioPlayerService.CHANNEL_ID)
            .setSmallIcon(AppIconStore.notificationIconRes(context))
            .setContentTitle(localizedContext.getString(CoreCommonR.string.app_name))
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()

    override fun publishNotification(inputs: PlaybackServiceNotificationRenderInputs) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notification = buildNotification(inputs)
        if (!publishBehindQueuedForeground(notification)) {
            manager.notify(AudioPlayerService.NOTIFICATION_ID, notification)
        }
        lastNotificationPublicationToken = notification.publicationToken()
    }

    /**
     * startForeground 的通知由 ActivityManager 排队发布，系统忙时临时通知会晚于随后的 notify，把完整通知盖掉。
     * 前一条还没发布时，新通知也走 startForeground，排在它后面。
     */
    private fun publishBehindQueuedForeground(notification: Notification): Boolean {
        val ahead = queuedForeground ?: return false
        queuedForeground = null
        if (ahead.isPublishedOrExpired() || !postForegroundNotification(notification)) return false
        queuedForeground = ahead.copy(token = notification.publicationToken())
        return true
    }

    /** 查询失败按还没发布处理，不能因此丢掉这次更新 */
    private fun QueuedForegroundNotification.isPublishedOrExpired(): Boolean =
        SystemClock.elapsedRealtime() >= deadlineMs ||
            runCatching { isNotificationPublicationCurrent(token) }.getOrDefault(false)

    override fun notificationPublicationToken(): String? = lastNotificationPublicationToken

    override fun isNotificationPublicationCurrent(token: String): Boolean {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        return manager.activeNotifications.any {
            it.id == AudioPlayerService.NOTIFICATION_ID && it.tag == null &&
                it.notification.extras.getString(MEDIA_NOTIFICATION_PUBLICATION_TOKEN) == token
        }
    }

    override fun hasInstalledWidgets(): Boolean = PlayerDependencies.presentation.hasInstalledWidgets(context)

    override fun publishWidget(state: PlaybackWidgetState, artwork: Bitmap?) {
        PlayerDependencies.presentation.publishWidget(context, state, artwork)
    }

    override fun publishWidgetProgress(state: PlaybackWidgetState) {
        PlayerDependencies.presentation.publishWidgetProgress(context, state)
    }

    // 会话释放后仍可能有排队的元数据、队列或状态更新到达，跳过即可，不能因此崩溃
    override fun setMetadata(metadata: MediaMetadata) {
        val session = mediaSession ?: return
        // 先登记封面再发布元数据，媒体控制器读到封面 URI 时就已经可以打开
        CarArtworkProvider.setSessionArtwork(
            context, metadata.getString(MediaMetadata.METADATA_KEY_ART_URI)?.let(Uri::parse)
        )
        session.setMetadata(metadata)
    }

    override fun setQueue(
        songs: List<SongItem>,
        selectedIndex: Int,
        currentItemTitleOverride: String?,
        currentItemSubtitleOverride: String?,
    ) {
        mediaSession?.setQueue(
            carMediaSessionQueue(
                context = context,
                songs = songs,
                selectedIndex = selectedIndex,
                currentItemTitleOverride = currentItemTitleOverride,
                currentItemSubtitleOverride = currentItemSubtitleOverride,
            )
        )
    }

    override fun artworkUri(song: SongItem): String = CarArtworkProvider.uriFor(context, song).toString()

    override suspend fun publishArtwork(song: SongItem, bitmap: Bitmap, source: String?): String? =
        CarArtworkProvider.publish(context, song, bitmap, source)?.toString()

    // 支持库控制器拿到扩展 Binder 后只从它读播放状态，必须经支持库会话发布，
    // 支持库会把同一个 PlaybackState 再交给系统会话
    override fun setPlaybackState(state: PlaybackState) {
        compatSession?.setPlaybackState(PlaybackStateCompat.fromPlaybackState(state))
    }

    override fun setPlaybackModes(modes: PlaybackServiceModes) {
        val session = compatSession ?: return
        session.setShuffleMode(sessionShuffleMode(modes.shuffleEnabled))
        session.setRepeatMode(sessionRepeatMode(modes.repeatMode))
    }

    override fun dispatchMediaButtonIntent(intent: Intent?) {
        val keyEvent = mediaButtonKeyEvent(intent) ?: return
        val session = mediaSession ?: return
        session.controller.dispatchMediaButtonEvent(keyEvent)
    }

    override fun elapsedRealtime(): Long = SystemClock.elapsedRealtime()

    override fun localizedString(resId: Int, arg: String?): String =
        if (arg == null) localizedContext.getString(resId) else localizedContext.getString(resId, arg)

    override fun widgetLabels(): ServiceWidgetLabels = ServiceWidgetLabels(
        appName = localizedContext.getString(CoreCommonR.string.app_name),
        idleSubtitle = localizedContext.getString(CoreCommonR.string.widget_playback_idle_subtitle),
        buffering = localizedContext.getString(CoreCommonR.string.widget_playback_buffering),
        playing = localizedContext.getString(CoreCommonR.string.widget_playback_playing),
        paused = localizedContext.getString(CoreCommonR.string.widget_playback_paused),
        ready = localizedContext.getString(CoreCommonR.string.widget_playback_ready),
    )

    private fun releaseSession(session: MediaSession) {
        val compat = compatSession
        compatSession = null
        session.isActive = false
        // 支持库会话释放时会断开它的控制器，并一起释放 [session]
        if (compat != null) compat.release() else session.release()
    }

    override fun sessionIdentity(): Any? = mediaSession

    override fun buildNotification(inputs: PlaybackServiceNotificationRenderInputs): Notification {
        ensureNotificationChannel()
        val contentIntent = mainActivityPendingIntent()
        val builder = mediaNotificationBuilder(contentIntent)
        addMediaNotificationActions(builder, inputs, contentIntent)
        applyMediaNotificationText(builder, inputs)
        applyMediaNotificationArtwork(builder, inputs.artwork)
        return finishNotification(builder, inputs).withPublicationToken()
    }

    private fun Notification.withPublicationToken(): Notification = apply {
        extras.putString(MEDIA_NOTIFICATION_PUBLICATION_TOKEN, "$notificationGeneration:${++notificationSequence}")
    }

    private fun Notification.publicationToken(): String =
        checkNotNull(extras.getString(MEDIA_NOTIFICATION_PUBLICATION_TOKEN))

    private fun applyMediaNotificationText(
        builder: Notification.Builder,
        inputs: PlaybackServiceNotificationRenderInputs,
    ) {
        builder.setContentTitle(inputs.title)
        builder.setContentText(inputs.text)
        resolveFlymeStatusBarLyricTicker(
            inputs.lyricState,
            FlymeStatusBarLyricSupport.flags,
            inputs.playbackControlPlaying,
        )?.let { builder.setTicker(it.text) }
    }

    private fun applyMediaNotificationArtwork(builder: Notification.Builder, artwork: Bitmap?) {
        artwork?.let(builder::setLargeIcon)
    }

    private fun mediaNotificationBuilder(contentIntent: PendingIntent): Notification.Builder =
        Notification.Builder(context, AudioPlayerService.CHANNEL_ID)
            .setSmallIcon(AppIconStore.notificationIconRes(context))
            .setContentIntent(contentIntent)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setStyle(
                Notification.MediaStyle()
                    .apply { mediaSession?.let { setMediaSession(it.sessionToken) } }
                    .setShowActionsInCompactView(0, 1, 2),
            )
            .applyForegroundServiceBehavior()

    private fun addMediaNotificationActions(
        builder: Notification.Builder,
        inputs: PlaybackServiceNotificationRenderInputs,
        contentIntent: PendingIntent,
    ) {
        builder.addAction(mediaNotificationAction(
            CoreCommonR.drawable.round_skip_previous_24,
            localizedContext.getString(CoreCommonR.string.player_previous),
            servicePendingIntent(AudioPlayerService.ACTION_PREV, 1),
        ))
        builder.addAction(playbackControlNotificationAction(inputs))
        // Flyme 等按通知 actions 原样排布的系统需与 MediaSession 顺序一致：传输控制在前，自定义动作在后
        builder.addAction(mediaNotificationAction(
            CoreCommonR.drawable.round_skip_next_24,
            localizedContext.getString(CoreCommonR.string.player_next),
            servicePendingIntent(AudioPlayerService.ACTION_NEXT, 4),
        ))
        builder.addAction(favoriteNotificationAction(inputs, contentIntent))
        builder.addAction(floatingLyricsNotificationAction(inputs.floatingLyricsEnabled))
    }

    private fun playbackControlNotificationAction(inputs: PlaybackServiceNotificationRenderInputs): Notification.Action {
        val choice = playbackControlActionChoice(inputs.audioRouteMuted, inputs.playbackControlPlaying)
        val intents = arrayOf(
            servicePendingIntent(AudioPlayerService.ACTION_PLAY, 2),
            servicePendingIntent(AudioPlayerService.ACTION_PAUSE, 3),
            servicePendingIntent(AudioPlayerService.ACTION_RESTORE_VOLUME, 8),
        )
        return mediaNotificationAction(choice.iconRes, localizedContext.getString(choice.titleRes), intents[choice.intentIndex])
    }

    private fun favoriteNotificationAction(
        inputs: PlaybackServiceNotificationRenderInputs,
        contentIntent: PendingIntent,
    ): Notification.Action {
        val intent = if (inputs.interactiveFavorite) contentIntent
        else servicePendingIntent(AudioPlayerService.ACTION_TOGGLE_FAV, 6)
        return mediaNotificationAction(
            favoriteActionIcon(inputs.favorite),
            localizedContext.getString(favoriteActionTitle(inputs.favorite)),
            intent,
        )
    }

    private fun floatingLyricsNotificationAction(enabled: Boolean): Notification.Action =
        mediaNotificationAction(
            floatingLyricsActionIcon(enabled),
            localizedContext.getString(floatingLyricsActionTitle(enabled)),
            servicePendingIntent(AudioPlayerService.ACTION_TOGGLE_FLOATING_LYRICS, 7),
        )

    private fun finishNotification(
        builder: Notification.Builder,
        inputs: PlaybackServiceNotificationRenderInputs,
    ): Notification {
        val notification = builder.build()
        notification.attachXiaomiMusicIslandShareExtras(inputs)
        applyMediaNotificationLyricFlags(notification, inputs)
        return notification
    }

    private fun Notification.attachXiaomiMusicIslandShareExtras(inputs: PlaybackServiceNotificationRenderInputs) {
        val (song, shareUrl) = resolveXiaomiIslandShare(inputs.song, inputs.shareUrl) ?: return
        attachXiaomiMusicIslandShareExtras(song, shareUrl)
    }

    private fun Notification.attachXiaomiMusicIslandShareExtras(song: SongItem, shareUrl: String) {
        runCatching {
            val icon = Bundle().apply {
                putParcelable("miui_media_album_icon", Icon.createWithResource(context, AppIconStore.notificationIconRes(context)))
            }
            val islandBundle = IsLandHelp.isLandMusicShare(
                addpic = icon,
                title = song.displayName(),
                content = song.displayArtist(),
                shareContent = shareUrl,
            )
            extras.putAll(islandBundle)
        }.onFailure { NPLogger.w("NERI-APS", "Xiaomi music island share extras failed", it) }
    }

    private fun applyMediaNotificationLyricFlags(
        notification: Notification,
        inputs: PlaybackServiceNotificationRenderInputs,
    ) {
        val ticker = resolveFlymeStatusBarLyricTicker(
            inputs.lyricState,
            FlymeStatusBarLyricSupport.flags,
            inputs.playbackControlPlaying,
        ) ?: return
        notification.flags = notification.flags.or(ticker.alwaysShowTicker).or(ticker.onlyUpdateTicker)
        notification.extras.putInt(FLYME_TICKER_ICON_KEY, CoreCommonR.drawable.ic_statusbar_lyric)
        notification.extras.putBoolean(FLYME_TICKER_ICON_SWITCH_KEY, false)
    }

    private fun mediaNotificationAction(
        @DrawableRes iconRes: Int,
        title: CharSequence,
        pendingIntent: PendingIntent,
    ): Notification.Action = Notification.Action.Builder(
        Icon.createWithResource(context, iconRes),
        title,
        pendingIntent,
    ).build()

    private fun mainActivityPendingIntent(): PendingIntent = PendingIntent.getActivity(
        context,
        0,
        PlayerDependencies.presentation.mainActivityIntent(context).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun servicePendingIntent(action: String, requestCode: Int): PendingIntent = PendingIntent.getService(
        context,
        requestCode,
        Intent(context, AudioPlayerService::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun Notification.Builder.applyForegroundServiceBehavior(): Notification.Builder {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        return this
    }
}
