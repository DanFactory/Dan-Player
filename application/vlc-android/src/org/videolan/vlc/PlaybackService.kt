/*****************************************************************************
 * PlaybackService.kt
 * Copyright © 2011-2018 VLC authors and VideoLAN
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston MA 02110-1301, USA.
 */

package org.videolan.vlc

import android.annotation.TargetApi
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.SearchManager
import android.app.UiModeManager
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Typeface
import android.media.AudioManager
import android.media.audiofx.AudioEffect
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.MediaDescriptionCompat
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.text.Spannable
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.util.Log
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.MainThread
import androidx.annotation.RequiresApi
import androidx.annotation.StringRes
import androidx.car.app.connection.CarConnection
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.edit
import androidx.core.content.getSystemService
import androidx.core.os.bundleOf
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.Observer
import androidx.lifecycle.ServiceLifecycleDispatcher
import androidx.lifecycle.lifecycleScope
import androidx.media.MediaBrowserServiceCompat
import androidx.media.session.MediaButtonReceiver
import androidx.media.utils.MediaConstants
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ObsoleteCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.channels.actor
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.videolan.libvlc.FactoryManager
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.RendererItem
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.interfaces.IMediaFactory
import org.videolan.libvlc.interfaces.IVLCVout
import org.videolan.libvlc.util.AndroidUtil
import org.videolan.medialibrary.interfaces.Medialibrary
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.resources.ACTION_PLAY_FROM_SEARCH
import org.videolan.resources.ACTION_REMOTE_BACKWARD
import org.videolan.resources.ACTION_REMOTE_FORWARD
import org.videolan.resources.ACTION_REMOTE_GENERIC
import org.videolan.resources.ACTION_REMOTE_LAST_PLAYLIST
import org.videolan.resources.ACTION_REMOTE_PLAY
import org.videolan.resources.ACTION_REMOTE_PLAYPAUSE
import org.videolan.resources.ACTION_REMOTE_SEEK_BACKWARD
import org.videolan.resources.ACTION_REMOTE_SEEK_FORWARD
import org.videolan.resources.ACTION_REMOTE_STOP
import org.videolan.resources.ACTION_REMOTE_SWITCH_VIDEO
import org.videolan.resources.AndroidDevices
import org.videolan.resources.AppContextProvider
import org.videolan.resources.CUSTOM_ACTION
import org.videolan.resources.CUSTOM_ACTION_BOOKMARK
import org.videolan.resources.CUSTOM_ACTION_FAST_FORWARD
import org.videolan.resources.CUSTOM_ACTION_REPEAT
import org.videolan.resources.CUSTOM_ACTION_REWIND
import org.videolan.resources.CUSTOM_ACTION_SHUFFLE
import org.videolan.resources.CUSTOM_ACTION_SPEED
import org.videolan.resources.EXTRA_CUSTOM_ACTION_ID
import org.videolan.resources.EXTRA_PLAY_ONLY
import org.videolan.resources.EXTRA_SEARCH_BUNDLE
import org.videolan.resources.EXTRA_SEEK_DELAY
import org.videolan.resources.EXTRA_PREF_END_POINT
import org.videolan.resources.TV_PREFERENCE_ACTIVITY
import org.videolan.resources.PLAYBACK_SLOT_RESERVATION_SKIP_TO_NEXT
import org.videolan.resources.PLAYBACK_SLOT_RESERVATION_SKIP_TO_PREV
import org.videolan.resources.PLAYLIST_TYPE_ALL
import org.videolan.resources.PLAYLIST_TYPE_AUDIO
import org.videolan.resources.QUICK_SEARCH_BOX_APP_PKG
import org.videolan.resources.NotificationIds
import org.videolan.resources.VLCInstance
import org.videolan.resources.VLCOptions
import org.videolan.resources.WEARABLE_RESERVE_SLOT_SKIP_TO_NEXT
import org.videolan.resources.WEARABLE_RESERVE_SLOT_SKIP_TO_PREV
import org.videolan.resources.WEARABLE_SHOW_CUSTOM_ACTION
import org.videolan.resources.util.VLCCrashHandler
import org.videolan.resources.util.getFromMl
import org.videolan.resources.util.launchForeground
import org.videolan.resources.util.registerReceiverCompat
import org.videolan.resources.util.startForegroundCompat
import org.videolan.tools.AUDIO_RESUME_PLAYBACK
import org.videolan.tools.DrawableCache
import org.videolan.tools.ENABLE_ANDROID_AUTO_SEEK_BUTTONS
import org.videolan.tools.ENABLE_ANDROID_AUTO_SPEED_BUTTONS
import org.videolan.tools.KEY_ALWAYS_FAST_SEEK
import org.videolan.tools.KEY_ANDROID_AUTO_QUEUE_FORMAT_VAL
import org.videolan.tools.KEY_ANDROID_AUTO_QUEUE_INFO_POS_VAL
import org.videolan.tools.KEY_ANDROID_AUTO_SUBTITLE_SCALE_VAL
import org.videolan.tools.KEY_ANDROID_AUTO_TITLE_SCALE_VAL
import org.videolan.tools.KEY_AUDIO_TASK_REMOVED
import org.videolan.tools.KEY_CURRENT_MEDIA_IS_AUDIO
import org.videolan.tools.KEY_ENABLE_HEADSET_DETECTION
import org.videolan.tools.KEY_ENABLE_PLAY_ON_HEADSET_INSERTION
import org.videolan.tools.KEY_METERED_CONNECTION
import org.videolan.tools.KEY_PLAYBACK_SPEED_AUDIO_GLOBAL
import org.videolan.tools.KEY_VIDEO_APP_SWITCH
import org.videolan.tools.LOCKSCREEN_COVER
import org.videolan.tools.POSITION_IN_AUDIO_LIST
import org.videolan.tools.POSITION_IN_SONG
import org.videolan.tools.SHOW_SEEK_IN_COMPACT_NOTIFICATION
import org.videolan.tools.Settings
import org.videolan.tools.formatRateString
import org.videolan.tools.getContextWithLocale
import org.videolan.tools.getResourceUri
import org.videolan.tools.markBidi
import org.videolan.tools.readableSize
import org.videolan.vlc.gui.dialogs.VideoTracksDialog
import org.videolan.vlc.gui.dialogs.adapters.VlcTrack
import org.videolan.vlc.gui.helpers.AudioUtil
import org.videolan.vlc.gui.helpers.NotificationHelper
import org.videolan.vlc.gui.helpers.UiTools
import org.videolan.vlc.gui.helpers.getBitmapFromDrawable
import org.videolan.vlc.gui.video.PopupManager
import org.videolan.vlc.gui.view.PopupAnchorProvider
import org.videolan.vlc.gui.view.PopupLayout
import org.videolan.vlc.gui.video.VideoPlayerActivity
import org.videolan.vlc.media.MediaSessionBrowser
import org.videolan.vlc.media.MediaUtils
import org.videolan.vlc.media.NO_LENGTH_PROGRESS_MAX
import org.videolan.vlc.media.PlayerController
import org.videolan.vlc.media.PlaylistManager
import org.videolan.vlc.util.AccessControl
import org.videolan.vlc.util.FlagSet
import org.videolan.vlc.util.LifecycleAwareScheduler
import org.videolan.vlc.util.NetworkConnectionManager
import org.videolan.vlc.util.Permissions
import org.videolan.vlc.util.PlaybackAction
import org.videolan.vlc.util.RendererLiveData
import org.videolan.vlc.util.SchedulerCallback
import org.videolan.vlc.util.TextUtils
import org.videolan.vlc.util.ThumbnailsProvider
import org.videolan.vlc.util.Util
import org.videolan.vlc.util.VLCAudioFocusHelper
import org.videolan.vlc.util.awaitMedialibraryStarted
import org.videolan.vlc.util.firstNotNullAsSpannable
import org.videolan.vlc.util.isSchemeHttpOrHttps
import org.videolan.vlc.util.isSchemeStreaming
import org.videolan.vlc.widget.MiniPlayerAppWidgetProvider
import org.videolan.vlc.widget.VLCAppWidgetProvider
import org.videolan.vlc.widget.VLCAppWidgetProviderBlack
import org.videolan.vlc.widget.VLCAppWidgetProviderWhite
import videolan.org.commontools.LiveEvent
import java.util.ArrayDeque
import java.util.Calendar
import kotlin.math.absoluteValue

private const val TAG = "VLC/PlaybackService"

class PlaybackService : MediaBrowserServiceCompat(), LifecycleOwner, CoroutineScope, SchedulerCallback {
    override val coroutineContext = Dispatchers.IO + SupervisorJob()
    lateinit var scheduler: LifecycleAwareScheduler

    private var position: Long = -1L
    private val dispatcher = ServiceLifecycleDispatcher(this)

    internal var enabledActions = PlaybackAction.createBaseActions()
    lateinit var playlistManager: PlaylistManager
        private set
    val mediaplayer: MediaPlayer
        get() = playlistManager.player.mediaplayer
    private lateinit var keyguardManager: KeyguardManager
    internal lateinit var settings: SharedPreferences
    private val binder = LocalBinder()
    internal lateinit var medialibrary: Medialibrary
    private lateinit var artworkMap: MutableMap<String, Uri>

    private val callbacks = mutableListOf<Callback>()
    private val subtitleMessage = ArrayDeque<Pair<String,Long>>(1)
    private lateinit var cbActor: SendChannel<CbAction>
    var detectHeadset = true
    var headsetInserted = false
    private lateinit var wakeLock: PowerManager.WakeLock
    private val audioFocusHelper by lazy { VLCAudioFocusHelper(this) }
    private lateinit var browserCallback: MediaBrowserCallback
    var sleepTimerJob: Job? = null
    var waitForMediaEnd = false
    var resetOnInteraction = false
    var sleepTimerInterval = 0L
    private var mediaEndReached = false
    var playQueueFinished = false

    var isInPiPMode: MutableLiveData<Boolean> = MutableLiveData(false)

    // Playback management
    internal lateinit var mediaSession: MediaSessionCompat

    @Volatile
    private var notificationShowing = false
    private var prevUpdateInCarMode = true
    private var lastTime = 0L
    private var lastLength = 0L
    private var lastChapter = 0
    private var lastChaptersCount = 0
    private var lastParentId = ""
    private var widget = 0

    var currentToast: Toast? = null
    var lastErrorTime = 0L
    var nbErrors = 0

    /**
     * Last widget position update timestamp
     */
    private var widgetPositionTimestamp = System.currentTimeMillis()
    private var popupManager: PopupManager? = null

    private val mediaFactory = FactoryManager.getFactory(IMediaFactory.factoryId) as IMediaFactory
    private lateinit var carConnection: CarConnection

    /**
     * Binds a [MediaBrowserCompat] to the service to allow receiving the
     * [MediaSessionCompat.Callback] callbacks even if the service is killed
     */
    lateinit var mediaBrowserCompat:MediaBrowserCompat



    private val receiver = object : BroadcastReceiver() {
        private var wasPlaying = false
        override fun onReceive(context: Context, intent: Intent) {
            val action = intent.action ?: return
            val state = intent.getIntExtra("state", 0)

            // skip all headsets events if there is a call
            if ((context.getSystemService(AUDIO_SERVICE) as AudioManager).mode == AudioManager.MODE_IN_CALL) return

            /*
             * Launch the activity if needed
             */
            if (action.startsWith(ACTION_REMOTE_GENERIC) && !isPlaying && !playlistManager.hasCurrentMedia()) {
                packageManager.getLaunchIntentForPackage(packageName)?.let { context.startActivity(it) }
            }

            /*
             * Remote / headset control events
             */
            when (action) {
                CUSTOM_ACTION -> intent.getStringExtra(EXTRA_CUSTOM_ACTION_ID)?.let { actionId ->
                    mediaSession.controller.transportControls.sendCustomAction(actionId, null)
                    executeUpdate()
                    showNotification()
                }
                VLCAppWidgetProvider.ACTION_WIDGET_INIT -> updateWidget()
                VLCAppWidgetProvider.ACTION_WIDGET_ENABLED, VLCAppWidgetProvider.ACTION_WIDGET_DISABLED -> updateHasWidget()
                MiniPlayerAppWidgetProvider.ACTION_WIDGET_INIT -> updateWidget()
                MiniPlayerAppWidgetProvider.ACTION_WIDGET_ENABLED, MiniPlayerAppWidgetProvider.ACTION_WIDGET_DISABLED -> updateHasWidget()
                AudioManager.ACTION_AUDIO_BECOMING_NOISY -> if (detectHeadset) {
                    if (BuildConfig.DEBUG) Log.i(TAG, "Becoming noisy")
                    headsetInserted = false
                    wasPlaying = isPlaying
                    if (wasPlaying && playlistManager.hasCurrentMedia())
                        pause()
                    // Dan (2026-12-12): pe TV / box, televizorul a trecut pe alta intrare HDMI si box-ul NU a intrat in
                    // standby (cel care intra, ex. Shield, inchide deja la ecran stins - closeForStandby) -> singurul semnal
                    // e iesirea audio HDMI disparuta. Cu PIP deschis (din 31.12 si in fundal) -> inchis (ca la X). Verificat dupa 1,5 s (ruta audio
                    // se schimba dupa semnal); daca HDMI e inca acolo (ex. s-au scos doar castile BT) -> ramane pauza.
                    if (danPlaysBehind()) android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                        val hdmi = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
                            it.type == android.media.AudioDeviceInfo.TYPE_HDMI || it.type == android.media.AudioDeviceInfo.TYPE_HDMI_ARC
                                    || (android.os.Build.VERSION.SDK_INT >= 31 && it.type == android.media.AudioDeviceInfo.TYPE_HDMI_EARC)
                        }
                        if (!hdmi && danPlaysBehind()) danCloseBehind()
                    }, 1500)
                }
                Intent.ACTION_HEADSET_PLUG -> if (detectHeadset && state != 0) {
                    if (BuildConfig.DEBUG) Log.i(TAG, "Headset Inserted.")
                    headsetInserted = true
                    if (wasPlaying && playlistManager.hasCurrentMedia() && settings.getBoolean(KEY_ENABLE_PLAY_ON_HEADSET_INSERTION, false))
                        play()
                }
            }/*
             * headset plug events
             */
        }
    }

    /** Dan (2026-12-12): "Fara tranzitie" (PIP SDR) - momentul inchiderii ferestrei PIP; la primul Vout pe ecran intreg in
     *  5 s -> salt la cadrul-cheie (flush). Fara Vout (X, oprire) -> marcajul expira. */
    @Volatile var danReturnJumpAt = 0L

    private val mediaPlayerListener = MediaPlayer.EventListener { event ->
        org.videolan.vlc.util.DanBlockProtection.onEvent(this, event)   // Dan (2026-12-27): "Protectie blocare interfata"
        // Dan (2026-12-26): la pornirea fiecarui film - ca "Fara tranzitie"; bifa se aplica dupa ce filmul a mers cateva secunde
        if (event.type == MediaPlayer.Event.Opening) org.videolan.vlc.gui.video.PopupManager.danOpeningStart(this)
        else if (event.type == MediaPlayer.Event.TimeChanged) org.videolan.vlc.gui.video.PopupManager.danOpeningTime(this, event.timeChanged)
        // Dan (2026-12-30): "fundal" s-a terminat - imaginea a revenit sau e alt film
        if (danFundalKept && (event.type == MediaPlayer.Event.Vout && event.voutCount > 0 || event.type == MediaPlayer.Event.Opening
                || event.type == MediaPlayer.Event.Stopped || event.type == MediaPlayer.Event.EndReached)) danKeepFundal(false)
        if (danReturnJumpAt > 0L && event.type == MediaPlayer.Event.Vout) {
            val dt = android.os.SystemClock.elapsedRealtime() - danReturnJumpAt
            if (dt >= 5000L) danReturnJumpAt = 0L
            else if (event.voutCount > 0) {   // PIP-ul e in curs de inchidere (isPlayingPopup inca true) - stim deja ca se inchide
                danReturnJumpAt = 0L
                flush()
            }
        }
        // Dan (2026-12-05, H264): rezultatul "profil nedeclarat" (merge / nu merge pe HW) salvat in setari
        if (event.type == MediaPlayer.Event.Playing || event.type == MediaPlayer.Event.MediaChanged
                || event.type == MediaPlayer.Event.EndReached || event.type == MediaPlayer.Event.Stopped)
            org.videolan.resources.VLCInstance.danHwMemSave(this)
        when (event.type) {
            MediaPlayer.Event.Playing -> {
                if (BuildConfig.DEBUG) Log.i(TAG, "MediaPlayer.Event.Playing")
                org.videolan.vlc.util.DanMediaOpen.onPlaying()   // Dan (2026-12-25): wallpaper - inca 3 s fara reguli de oprire
                danRememberVideoHdr()   // Dan (2026-12-13)
                executeUpdate(true)
                danBar?.updatePlayIcon()
                if (danBringOnPlay) {   // Dan (2026-12-31)
                    danBringOnPlay = false
                    android.os.Handler(android.os.Looper.getMainLooper()).post { danRestoreFromBackground() }
                }
                if (danReturnWithPip) android.os.Handler(android.os.Looper.getMainLooper()).post { danReturnFromBackground() }   // Dan (2026-12-31)
                if (AndroidDevices.isTv && (isPlayingPopup || playlistManager.danPipMinimized)) onNewPlayback()   // Dan (2026-12-30): "Deschide" din panoul sistemului = filmul de acum
                lastTime = getTime()
                audioFocusHelper.changeAudioFocus(true)
                if (!wakeLock.isHeld) wakeLock.acquire()
                showNotification()
                nbErrors = 0
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    NetworkConnectionManager.isMetered.value?.let {
                        checkMetered(it)
                    }
                }
            }
            MediaPlayer.Event.Paused -> {
                if (BuildConfig.DEBUG) Log.i(TAG, "MediaPlayer.Event.Paused")
                executeUpdate(true)
                danBar?.updatePlayIcon()   // Dan (2026-12-31)
                showNotification()
                if (wakeLock.isHeld) wakeLock.release()
            }
            MediaPlayer.Event.EncounteredError -> executeUpdate()
            MediaPlayer.Event.LengthChanged -> {
                lastChaptersCount = getChapters(-1)?.size ?: 0
                if (lastLength == 0L) {
                    executeUpdate(true)
                }
            }
            MediaPlayer.Event.PositionChanged -> {
                if (length == 0L) position = (NO_LENGTH_PROGRESS_MAX.toLong() * event.positionChanged).toLong()
                if (getTime() < 1000L && getTime() < lastTime) publishState()
                lastTime = getTime()
                if (widget != 0) updateWidgetPosition(event.positionChanged)
                val curChapter = chapterIdx
                if (lastChapter != curChapter) {
                    executeUpdate()
                    showNotification()
                }
                lastChapter = curChapter
            }
            MediaPlayer.Event.ESAdded -> if (event.esChangedType == IMedia.Track.Type.Video && (playlistManager.videoBackground || !playlistManager.switchToVideo())) {
                /* CbAction notification content intent: resume video or resume audio activity */
                updateMetadata()
            }
            MediaPlayer.Event.MediaChanged -> if (BuildConfig.DEBUG) Log.d(TAG, "onEvent: MediaChanged")
            MediaPlayer.Event.EndReached -> {
                mediaEndReached = true
                playQueueFinished = !playlistManager.hasNext() || playlistManager.stopAfter == currentMediaPosition
            }
        }
        cbActor.trySend(CbMediaPlayerEvent(event))
    }

    val sessionPendingIntent: PendingIntent
        get() {
            return when {
                // Dan (2026-12-29): telefon/tableta, film care merge doar cu sunetul -> ecranul e deschis DIRECT din notificare
                // (Android 12+ nu lasa un ecran sa porneasca dintr-un broadcast de notificare)
                danFilmAsSound() -> {
                    val notificationIntent = Intent(this, StartActivity::class.java).setAction(DAN_ACTION_RESUME_FILM)
                    PendingIntent.getActivity(this, 0, notificationIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                }
                // Dan (2026-12-30): TV, "fundal" din meniul PIP -> tot un ecran deschis direct (nu o comanda, vezi mai jos)
                AndroidDevices.isTv && playlistManager.danPipMinimized -> {
                    val notificationIntent = Intent(this, StartActivity::class.java).setAction(DAN_ACTION_RESUME_FILM)
                    PendingIntent.getActivity(this, 0, notificationIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                }
                // telefon/tableta: muzica in lista ascunsa din PIP -> doar programul
                !AndroidDevices.isTv && playlistManager.videoBackground && !canSwitchToVideo() ->
                    PendingIntent.getActivity(this, 0, Intent(this, StartActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                // Dan (2026-12-30): TV, film in fereastra PIP -> mereu ecranul de film. La reluarea / schimbarea piesei fereastra e o
                // clipa fara imagine, iar "Deschide" din panoul sistemului primea o comanda in locul ecranului si deschidea aplicatia.
                // Dan (2026-12-30): melodia din PIP NU (suprafata ferestrei e legata si la muzica) - ea merge in playerul audio, mai jos
                !danTvSong() && (playlistManager.player.isVideoPlaying() || danTvPopupFilm()) -> {//PIP
                    val notificationIntent = Intent(this, VideoPlayerActivity::class.java).apply { putExtra(VideoPlayerActivity.FROM_EXTERNAL, true) }
                    PendingIntent.getActivity(this, 0, notificationIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                }
                // Dan (2026-12-30): TV, orice altceva (muzica, film doar cu sunet) -> tot ecran intreg (danOpenFullScreen)
                AndroidDevices.isTv -> {
                    val notificationIntent = Intent(this, StartActivity::class.java).setAction(DAN_ACTION_RESUME_FILM)
                    PendingIntent.getActivity(this, 0, notificationIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                }
                playlistManager.videoBackground || canSwitchToVideo() && !currentMediaHasFlag(MediaWrapper.MEDIA_FORCE_AUDIO) -> {//resume video playback
                    /* Resume VideoPlayerActivity from ACTION_REMOTE_SWITCH_VIDEO intent */
                    val notificationIntent = Intent(ACTION_REMOTE_SWITCH_VIDEO)
                    PendingIntent.getBroadcast(this, 0, notificationIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                }
                else -> { /* Show audio player */
                    val notificationIntent = Intent(this, StartActivity::class.java)
                    PendingIntent.getActivity(this, 0, notificationIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                }
            }
        }

    /** Dan (2026-12-30): DOAR TV - piesa curenta e o melodie (stiuta ca sunet si fara pista video). */
    fun danTvSong() = AndroidDevices.isTv && currentMediaWrapper?.type == MediaWrapper.TYPE_AUDIO && videoTracksCount == 0

    private fun danTvPopupFilm() = AndroidDevices.isTv && isPlayingPopup && !currentMediaHasFlag(MediaWrapper.MEDIA_FORCE_AUDIO)
            && (currentMediaWrapper?.type == MediaWrapper.TYPE_VIDEO || canSwitchToVideo())

    @Volatile
    private var isForeground = false

    private var currentWidgetCover: String? = null

    val isPodcastMode: Boolean
        @MainThread
        get() = playlistManager.getMediaListSize() == 1 && isPodcastPlaying

    val isPodcastPlaying: Boolean
        @MainThread
        get() = playlistManager.getCurrentMedia()?.isPodcast == true

    val speed: Float
        @MainThread
        get() = playlistManager.player.speed.value ?: 1.0F

    val isPlaying: Boolean
        @MainThread
        get() = playlistManager.player.isPlaying()

    val isSeekable: Boolean
        @MainThread
        get() = playlistManager.player.seekable

    val isPausable: Boolean
        @MainThread
        get() = playlistManager.player.pausable

    val isPaused: Boolean
        @MainThread
        get() = playlistManager.player.isPaused()

    val isShuffling: Boolean
        @MainThread
        get() = playlistManager.shuffling

    var shuffleType: Int
        @MainThread
        get() = if (playlistManager.shuffling) PlaybackStateCompat.SHUFFLE_MODE_ALL else PlaybackStateCompat.SHUFFLE_MODE_NONE
        @MainThread
        set(shuffleType) {
            when {
                shuffleType == PlaybackStateCompat.SHUFFLE_MODE_ALL && !isShuffling -> shuffle()
                shuffleType == PlaybackStateCompat.SHUFFLE_MODE_NONE && isShuffling -> shuffle()
                shuffleType == PlaybackStateCompat.SHUFFLE_MODE_GROUP && !isShuffling -> shuffle()
                shuffleType == PlaybackStateCompat.SHUFFLE_MODE_GROUP && isShuffling -> publishState()
            }
        }

    var repeatType: Int
        @MainThread
        get() = PlaylistManager.repeating.value
        @MainThread
        set(repeatType) {
            playlistManager.setRepeatType(if (repeatType == PlaybackStateCompat.REPEAT_MODE_GROUP) PlaybackStateCompat.REPEAT_MODE_ALL else repeatType)
            publishState()
        }

    val isVideoPlaying: Boolean
        @MainThread
        get() = playlistManager.player.isVideoPlaying()

    /**
     * Dan (2026-11-20): "e ceva de aratat in playerul video?" - pentru alegerea dintre playerul
     * video si cel audio ("Redare in curs", extinderea ferestrei PIP). isVideoPlaying singur nu
     * ajunge: dupa un film, fereastra PIP tine suprafata legata si la piesa audio care urmeaza,
     * deci raspundea "video" pentru un mp3. O piesa e video daca suprafata e legata SI piesa e
     * film (tipul din biblioteca) sau are o pista video.
     */
    val hasVideoToShow: Boolean
        @MainThread
        get() = isVideoPlaying && (currentMediaWrapper?.type == MediaWrapper.TYPE_VIDEO || videoTracksCount > 0)

    /**
     * Dan (2026-12-11): "Acum se reda" cu un FILM care merge doar cu sunetul in fundal (modul Fundal, dupa BACK/HOME):
     * filmul revine in playerul video, cu imaginea (acelasi drum ca "Reda ca video" din playerul audio). true = deschis.
     * Audio / fara film -> false (apelantul deschide playerul audio, ca inainte).
     */
    @MainThread
    fun danResumeVideoFromBackground(): Boolean {
        val mw = currentMediaWrapper ?: return false
        if (hasVideoToShow) return false
        // Dan (2026-12-29): telefon/tableta - si streamurile cu imagine ascunse cu linia din PIP
        if (mw.type != MediaWrapper.TYPE_VIDEO && (!playlistManager.danPipMinimized || !canSwitchToVideo())) return false
        mw.removeFlags(MediaWrapper.MEDIA_FORCE_AUDIO)
        return switchToVideo()
    }

    /** Dan (2026-12-30): DOAR TV, "Deschide" din panoul sistemului -> MEREU ecran intreg, indiferent de stare (PIP, "fundal",
     *  pauza, film sau muzica). false = nu se reda nimic (programul porneste ca de obicei).
     *  [outside] = ai venit din afara programului: BACK te duce inapoi acolo, nu in Home-ul Dan Player. */
    @MainThread
    fun danOpenFullScreen(outside: Boolean = !org.videolan.tools.isAppStarted()): Boolean {
        if (!AndroidDevices.isTv || !hasMedia()) return false
        if (isPlayingPopup && hasVideoToShow) {
            danExpandPopup()   // isi retine singur de unde ai venit
            return true
        }
        if (danResumeVideoFromBackground()) {
            markPlayerOrigin(outside)   // citit de player la creare, dupa ce se termina apelul de aici
            return true
        }
        val screen = if (hasVideoToShow) Intent(this, VideoPlayerActivity::class.java)
        else {
            closePopupForAudioPlayer()
            Intent().setClassName(this, org.videolan.resources.TV_AUDIOPLAYER_ACTIVITY)
                    .putExtra(org.videolan.resources.EXTRA_DAN_FROM_OUTSIDE, outside)
        }
        danOwnLaunchAt = android.os.SystemClock.uptimeMillis()   // nu e iesire din program
        startActivity(screen.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return true
    }

    val album: String?
        @MainThread
        get() {
            val media = playlistManager.getCurrentMedia()
            return if (media != null) MediaUtils.getMediaAlbum(this@PlaybackService, media) else null
        }

    val albumPrev: String?
        @MainThread
        get() {
            val prev = playlistManager.getPrevMedia()
            return if (prev != null) MediaUtils.getMediaAlbum(this@PlaybackService, prev) else null
        }

    val albumNext: String?
        @MainThread
        get() {
            val next = playlistManager.getNextMedia()
            return if (next != null) MediaUtils.getMediaAlbum(this@PlaybackService, next) else null
        }

    val artist: String?
        @MainThread
        get() {
            val media = playlistManager.getCurrentMedia()
            return if (media != null) MediaUtils.getMediaArtist(this@PlaybackService, media) else null
        }

    val artistPrev: String?
        @MainThread
        get() {
            val prev = playlistManager.getPrevMedia()
            return if (prev != null) MediaUtils.getMediaArtist(this@PlaybackService, prev) else null
        }

    val artistNext: String?
        @MainThread
        get() {
            val next = playlistManager.getNextMedia()
            return if (next != null) MediaUtils.getMediaArtist(this@PlaybackService, next) else null
        }

    val title: String?
        @MainThread
        get() {
            val media = playlistManager.getCurrentMedia()
            // Dan (2026-12-19): film deschis cu "Deschide ca DVD" -> numele folderului (setarile programului)
            org.videolan.vlc.util.DanDvdFolder.title(this, media?.uri)?.let { return it }
            return if (media != null) if (media.nowPlaying != null) media.nowPlaying else media.title else null
        }

    val titlePrev: String?
        @MainThread
        get() {
            val prev = playlistManager.getPrevMedia()
            return prev?.title
        }

    val titleNext: String?
        @MainThread
        get() {
            val next = playlistManager.getNextMedia()
            return next?.title
        }

    val coverArt: String?
        @MainThread
        get() {
            val media = playlistManager.getCurrentMedia()
            return media?.artworkMrl
        }

    val prevCoverArt: String?
        @MainThread
        get() {
            val prev = playlistManager.getPrevMedia()
            return prev?.artworkMrl
        }

    val nextCoverArt: String?
        @MainThread
        get() {
            val next = playlistManager.getNextMedia()
            return next?.artworkMrl
        }

    fun getCurrentChapter(): String? {
        return getChapters(-1)?.let { chapters ->
            val curChapter = chapterIdx
            if (curChapter >= 0 && chapters.isNotEmpty()) {
                TextUtils.formatChapterTitle(this, curChapter + 1, chapters[curChapter].name)
            } else null
        }
    }

    suspend fun trackInfo(): String? {
        val mediaWrapper = playlistManager.getCurrentMedia() ?: return null
        val media = withContext(Dispatchers.IO) {
            val libVlc = VLCInstance.getInstance(this@PlaybackService)
            mediaFactory.getFromUri(libVlc, mediaWrapper.uri).apply { parse() }
        }
        val tracks = media.getAudioTracks()
        media.release()
        return if (tracks.size == 1) tracks.first().formatTrackInfoString(this) else null
    }

    suspend fun prevTrackInfo(): String? {
        val mediaWrapper = playlistManager.getPrevMedia() ?: return null
        val media = withContext(Dispatchers.IO) {
            val libVlc = VLCInstance.getInstance(this@PlaybackService)
            mediaFactory.getFromUri(libVlc, mediaWrapper.uri).apply { parse() }
        }
        val tracks = media.getAudioTracks()
        media.release()
        return if (tracks.size == 1) tracks.first().formatTrackInfoString(this) else null
    }

    suspend fun nextTrackInfo(): String? {
        val mediaWrapper = playlistManager.getNextMedia() ?: return null
        val media = withContext(Dispatchers.IO) {
            val libVlc = VLCInstance.getInstance(this@PlaybackService)
            mediaFactory.getFromUri(libVlc, mediaWrapper.uri).apply { parse() }
        }
        val tracks = media.getAudioTracks()
        media.release()
        return if (tracks.size == 1) tracks.first().formatTrackInfoString(this) else null
    }

    fun IMedia.AudioTrack.formatTrackInfoString(context: Context): String {
        val trackInfo = mutableListOf<String>()
        if (bitrate > 0)
            trackInfo.add(context.getString(R.string.track_bitrate_info, bitrate.toLong().readableSize()))
        trackInfo.add(context.getString(R.string.track_codec_info, codec))
        trackInfo.add(context.getString(R.string.track_samplerate_info, rate))
        return TextUtils.separatedString(trackInfo.toTypedArray()).replace("\n", "")
    }



    val length: Long
        @MainThread
        get() = playlistManager.player.getLength()

    val lastStats: IMedia.Stats?
        get() = playlistManager.player.previousMediaStats

    val isPlayingPopup: Boolean
        @MainThread
        get() = popupManager != null

    /** Dan (2026-12-23): bifa "Suprafata subtitrari PIP activa permanent" schimbata cu PIP deschis -> stratul reaplicat acum. */
    fun danPipLayerRefresh() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            org.videolan.vlc.gui.video.DanSurfaceLayer.onSpuChanged()
            popupManager?.danWindowLayerUpdate()
        }
    }

    /** Dan (2026-11-28): log TEMPORAR DIAG_LOAD - radacina ferestrei PIP (pentru numararea redesenarilor). */
    fun danPopupRoot(): android.view.View? = popupManager?.danRoot()

    val mediaListSize: Int
        get() = playlistManager.getMediaListSize()

    val media: List<MediaWrapper>
        @MainThread
        get() = playlistManager.getMediaList()

    // Dan (ANALIZA PLAYLIST, punctul 1, 2026-09-24): accesor punctual "da-mi piesa de la
    // pozitia N" - separat de `media` (lista intreaga, expusa azi playerelor pentru afisare).
    // Necesar cand se comuta la o piesa specifica dintr-o lista deja incarcata (ex. din
    // Playlist, in timp ce alta piesa reda in fundal) - NU depinde de cat de mult din lista
    // vad playerele mai departe.
    @MainThread
    fun getMediaAt(position: Int): MediaWrapper? = playlistManager.getMedia(position)

    val previousTotalTime
        @MainThread
        get() = playlistManager.previousTotalTime()

    val mediaLocations: List<String>
        @MainThread
        get() {
            return mutableListOf<String>().apply { for (mw in playlistManager.getMediaList()) add(mw.location) }
        }

    val currentMediaLocation: String?
        @MainThread
        get() = playlistManager.getCurrentMedia()?.location

    val currentMediaPosition: Int
        @MainThread
        get() = playlistManager.currentIndex

    val currentMediaWrapper: MediaWrapper?
        @MainThread
        get() = this@PlaybackService.playlistManager.getCurrentMedia()

    val rate: Float
        @MainThread
        get() = playlistManager.player.getRate()

    val titles: Array<out MediaPlayer.Title>?
        @MainThread
        get() = playlistManager.player.getTitles()

    var chapterIdx: Int
        @MainThread
        get() = playlistManager.player.getChapterIdx()
        @MainThread
        set(chapter) {
            playlistManager.player.setChapterIdx(chapter)
            getChapters(-1)?.let {
                publishState(it[chapter].timeOffset)
            }
        }

    var titleIdx: Int
        @MainThread
        get() = playlistManager.player.getTitleIdx()
        @MainThread
        set(title) = playlistManager.player.setTitleIdx(title)

    val volume: Int
        @MainThread
        get() = playlistManager.player.getVolume()

    val audioTracksCount: Int
        @MainThread
        get() = playlistManager.player.getAudioTracksCount()

    val audioTracks: Array<out VlcTrack>?
        @MainThread
        get() = playlistManager.player.getAudioTracks()

    val audioTrack: String
        @MainThread
        get() = playlistManager.player.getAudioTrack()

    val videoTracksCount: Int
        @MainThread
        get() = if (hasMedia()) playlistManager.player.getVideoTracksCount() else 0

    val videoTracks: Array<out VlcTrack>?
        @MainThread
        get() = playlistManager.player.getVideoTracks()

    val currentVideoTrack: VlcTrack?
        @MainThread
        get() = playlistManager.player.getCurrentVideoTrack()

    val videoTrack: String
        @MainThread
        get() = playlistManager.player.getVideoTrack()

    val spuTracks: Array<out VlcTrack>?
        @MainThread
        get() = playlistManager.player.getSpuTracks()

    val spuTrack: String
        @MainThread
        get() = playlistManager.player.getSpuTrack()

    val spuTracksCount: Int
        @MainThread
        get() = playlistManager.player.getSpuTracksCount()

    val audioDelay: Long
        @MainThread
        get() = playlistManager.player.getAudioDelay()

    val spuDelay: Long
        @MainThread
        get() = playlistManager.player.getSpuDelay()

    interface Callback {
        fun update()
        fun onMediaEvent(event: IMedia.Event)
        fun onMediaPlayerEvent(event: MediaPlayer.Event)
    }

    private inner class LocalBinder : Binder() {
        internal val service: PlaybackService
            get() = this@PlaybackService
    }

    override fun attachBaseContext(newBase: Context?) {
        super.attachBaseContext(newBase?.getContextWithLocale(AppContextProvider.locale))
    }

    override fun getApplicationContext(): Context {
        return super.getApplicationContext().getContextWithLocale(AppContextProvider.locale)
    }

    @RequiresApi(Build.VERSION_CODES.O)
    override fun onCreate() {
        scheduler = LifecycleAwareScheduler(this)
        dispatcher.onServicePreSuperOnCreate()
        setupScope()
        forceForeground()
        super.onCreate()
        org.videolan.vlc.util.DanDiagLoad.start() // Dan (2026-11-28): log TEMPORAR DIAG_LOAD
        org.videolan.vlc.util.DanDiagClip.start(this) // DANDIAG_CLIP (comutator DanDiag.CLIP)
        NotificationHelper.createNotificationChannels(applicationContext)
        settings = Settings.getInstance(this)
        playlistManager = PlaylistManager(this)
        Util.checkCpuCompatibility(this)

        medialibrary = Medialibrary.getInstance()
        artworkMap = HashMap<String, Uri>()

        browserCallback = MediaBrowserCallback(this)
        browserCallback.registerCallback {
            notifyChildrenChanged(MediaSessionBrowser.ID_HOME)
            when (it.updateType) {
                UpdateType.MEDIA -> notifyChildrenChanged(MediaSessionBrowser.ID_LAST_ADDED)
                UpdateType.ARTIST -> notifyChildrenChanged(MediaSessionBrowser.ID_ARTIST)
                UpdateType.ALBUM -> notifyChildrenChanged(MediaSessionBrowser.ID_ALBUM)
                UpdateType.GENRE -> notifyChildrenChanged(MediaSessionBrowser.ID_GENRE)
                UpdateType.PLAYLIST -> notifyChildrenChanged(MediaSessionBrowser.ID_PLAYLIST)
                UpdateType.HISTORY -> notifyChildrenChanged(MediaSessionBrowser.ID_HISTORY)
                UpdateType.SHUFFLE -> notifyChildrenChanged(lastParentId)
            }
        }

        detectHeadset = settings.getBoolean(KEY_ENABLE_HEADSET_DETECTION, true)

        // Make sure the audio player will acquire a wake-lock while playing. If we don't do
        // that, the CPU might go to sleep while the song is playing, causing playback to stop.
        val pm = applicationContext.getSystemService<PowerManager>()!!
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, TAG)

        updateHasWidget()
        if (!this::mediaSession.isInitialized) initMediaSession()

        val filter = IntentFilter().apply {
            priority = Integer.MAX_VALUE
            addAction(VLCAppWidgetProvider.ACTION_WIDGET_INIT)
            addAction(VLCAppWidgetProvider.ACTION_WIDGET_ENABLED)
            addAction(VLCAppWidgetProvider.ACTION_WIDGET_DISABLED)
            addAction(MiniPlayerAppWidgetProvider.ACTION_WIDGET_INIT)
            addAction(MiniPlayerAppWidgetProvider.ACTION_WIDGET_ENABLED)
            addAction(MiniPlayerAppWidgetProvider.ACTION_WIDGET_DISABLED)
            addAction(Intent.ACTION_HEADSET_PLUG)
            addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            addAction(CUSTOM_ACTION)
        }
        registerReceiverCompat(receiver, filter, false)
        // Dan (2026-11-21): doar pe TV - vezi standbyReceiver.
        if (org.videolan.resources.AndroidDevices.isTv) {
            registerReceiverCompat(standbyReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF), false)
            standbyReceiverRegistered = true
            (getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager)
                    .registerDisplayListener(standbyDisplayListener, android.os.Handler(android.os.Looper.getMainLooper()))
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            carConnection = CarConnection(this)
            carConnection.type.observeForever {
                if (it != null) executeUpdate(true)
            }
        }

        keyguardManager = getSystemService()!!
        renderer.observe(this, Observer { setRenderer(it) })
        restartPlayer.observe(this, Observer { restartPlaylistManager() })
        headSetDetection.observe(this, Observer { detectHeadset(it) })
        equalizer.observe(this, Observer { setEqualizer(it) })
        serviceFlow.value = this
        mediaBrowserCompat = MediaBrowserInstance.getInstance(this)
        PlaylistManager.playingState.value = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            NetworkConnectionManager.isMetered.observe(this) {
                checkMetered(it)
            }
        }
    }

    private fun checkMetered(metered: Boolean) {
        if (!metered) return
        val meteredAction = (settings.getString(KEY_METERED_CONNECTION, "0") ?: "0").toInt()
        if (meteredAction != 0 && isSchemeStreaming(currentMediaLocation)) {
            if (meteredAction == 1) {
                stop()
                //we also check that the current activity isn't VideoPlayerActivity to avoid displaying the
                //snackbar in the activity that will be closed by the call to stop()
                (AppContextProvider.currentActivity as? FragmentActivity)?.takeIf { it !is VideoPlayerActivity }?.let {activity ->
                    UiTools.snackerConfirm(activity, getString(R.string.metered_connection_stopped), confirmMessage = R.string.preferences) {
                        lifecycleScope.launch {
                            val intent = Intent(Intent.ACTION_VIEW).setClassName(activity, TV_PREFERENCE_ACTIVITY)
                            intent.putExtra(EXTRA_PREF_END_POINT, KEY_METERED_CONNECTION)
                            activity.startActivity(intent)
                        }
                    }
                } ?: run {
                    Toast.makeText(this, R.string.metered_connection_stopped, Toast.LENGTH_LONG).show()
                }
            } else {
                (AppContextProvider.currentActivity as? FragmentActivity)?.let {activity ->
                    UiTools.snackerConfirm(activity, getString(R.string.metered_connection_warning), confirmMessage = R.string.preferences) {
                        lifecycleScope.launch {
                            val intent = Intent(Intent.ACTION_VIEW).setClassName(activity, TV_PREFERENCE_ACTIVITY)
                            intent.putExtra(EXTRA_PREF_END_POINT, KEY_METERED_CONNECTION)
                            activity.startActivity(intent)
                        }
                    }
                } ?: run {
                    Toast.makeText(this, R.string.metered_connection_warning, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    @OptIn(ObsoleteCoroutinesApi::class)
    private fun setupScope() {
        cbActor = lifecycleScope.actor(capacity = Channel.UNLIMITED) {
            for (update in channel) when (update) {
                CbUpdate -> for (callback in callbacks) callback.update()
                is CbMediaEvent -> for (callback in callbacks) callback.onMediaEvent(update.event)
                is CbMediaPlayerEvent -> for (callback in callbacks) callback.onMediaPlayerEvent(update.event)
                is CbRemove -> callbacks.remove(update.cb)
                is CbAdd -> callbacks.add(update.cb)
                ShowNotification -> showNotificationInternal()
                is HideNotification -> hideNotificationInternal(update.remove)
                UpdateMeta -> updateMetadataInternal()
                UpdateState -> executeUpdate(true)
            }
        }
    }

    private fun updateHasWidget() {
        val manager = AppWidgetManager.getInstance(this) ?: return
        widget = when {
            manager.getAppWidgetIds(ComponentName(this, VLCAppWidgetProviderWhite::class.java)).isNotEmpty() -> 1
            manager.getAppWidgetIds(ComponentName(this, VLCAppWidgetProviderBlack::class.java)).isNotEmpty() -> 2
            manager.getAppWidgetIds(ComponentName(this, MiniPlayerAppWidgetProvider::class.java)).isNotEmpty() -> 3
            else -> 0
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        forceForeground(intent?.extras?.getBoolean("foreground", false) == true)
        dispatcher.onServicePreSuperOnStart()
        setupScope()
        when (intent?.action) {
            Intent.ACTION_MEDIA_BUTTON -> {
                if (AndroidDevices.hasTsp || AndroidDevices.hasPlayServices) MediaButtonReceiver.handleIntent(mediaSession, intent)
            }
            ACTION_REMOTE_PLAYPAUSE,
            ACTION_REMOTE_PLAY,
            ACTION_REMOTE_LAST_PLAYLIST -> {
                if (playlistManager.hasCurrentMedia()) {
                    if (intent.getBooleanExtra(EXTRA_PLAY_ONLY, false)) {
                        if (!isPlaying)
                            play()
                    } else if (isPlaying) pause()
                    else play()
                } else loadLastAudioPlaylist()
            }
            ACTION_REMOTE_BACKWARD -> previous(false)
            ACTION_REMOTE_FORWARD -> next()
            ACTION_REMOTE_STOP -> stop()
            ACTION_REMOTE_SEEK_FORWARD -> seek(getTime() + intent.getLongExtra(EXTRA_SEEK_DELAY, 0L) * 1000L)
            ACTION_REMOTE_SEEK_BACKWARD -> seek(getTime() - intent.getLongExtra(EXTRA_SEEK_DELAY, 0L) * 1000L)
            ACTION_PLAY_FROM_SEARCH -> {
                if (!this::mediaSession.isInitialized) initMediaSession()
                intent.getBundleExtra(EXTRA_SEARCH_BUNDLE)?.let {
                    mediaSession.controller.transportControls
                            .playFromSearch(it.getString(SearchManager.QUERY), it)
                }
            }
            ACTION_REMOTE_SWITCH_VIDEO -> {
                // Dan - Obiectiv PIP nativ VLC: aceeasi recuperare ca in
                // PopupManager.expandToVideoPlayer() - switchToVideo() poate esua pe o valoare
                // nativa volatila; daca esueaza, redeschidem fereastra in loc sa ramana ecranul
                // gol (buton "Extinde" din notificare).
                removePopup()
                if (hasMedia()) {
                    currentMediaWrapper!!.removeFlags(MediaWrapper.MEDIA_FORCE_AUDIO)
                    if (!playlistManager.switchToVideo()) {
                        showPopupDirect()
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent) {
        if (settings.getBoolean(KEY_AUDIO_TASK_REMOVED, false)) stop()
    }

    override fun onDestroy() {
        serviceFlow.value = null
        dispatcher.onServicePreSuperOnDestroy()
        PlaylistManager.playingState.value = false
        danStopBackgroundKeys()   // Dan (2026-12-31): bara de fundal nu ramane pe ecran
        super.onDestroy()
        browserCallback.removeCallbacks()
        if (!settings.getBoolean(AUDIO_RESUME_PLAYBACK, true)) (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).cancel(NotificationIds.PLAYBACK.id)
        if (this::mediaSession.isInitialized) mediaSession.release()
        //Call it once mediaSession is null, to not publish playback state
        stop(systemExit = true)

        unregisterReceiver(receiver)
        if (standbyReceiverRegistered) {
            unregisterReceiver(standbyReceiver)
            (getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager)
                    .unregisterDisplayListener(standbyDisplayListener)
            standbyReceiverRegistered = false
        }
        playlistManager.onServiceDestroyed()
    }

    override fun onBind(intent: Intent): IBinder? {
        dispatcher.onServicePreSuperOnBind()
        return if (SERVICE_INTERFACE == intent.action) super.onBind(intent) else binder
    }

    val vout: IVLCVout?
        get() {
            return playlistManager.player.getVout()
        }

    @TargetApi(Build.VERSION_CODES.O)
    private fun forceForeground(launchedInForeground: Boolean = false) {
        if (!AndroidUtil.isOOrLater || isForeground) return
        val ctx = applicationContext
        val stopped = PlayerController.playbackState == PlaybackStateCompat.STATE_STOPPED || PlayerController.playbackState == PlaybackStateCompat.STATE_NONE
        if (stopped && !launchedInForeground) {
            if (BuildConfig.DEBUG) Log.i("PlaybackService", "Service not in foreground and player is stopped. Skipping the notification")
            return
        }
        val notification = if (this::notification.isInitialized && !stopped) notification
        else {
            val pi = if (::playlistManager.isInitialized) sessionPendingIntent else null
            NotificationHelper.createPlaybackNotification(ctx, false,
                    ctx.resources.getString(R.string.loading), "", "", null, false, true,
                    true, speed, isPodcastMode, false, enabledActions, null, pi)
        }
        startForegroundCompat(NotificationIds.PLAYBACK, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        isForeground = true
        if (stopped) lifecycleScope.launch { hideNotification(true) }
    }

    private fun sendStartSessionIdIntent() {
        val sessionId = VLCOptions.audiotrackSessionId
        if (sessionId == 0) return

        val intent = Intent(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION)
        intent.putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sessionId)
        intent.putExtra(AudioEffect.EXTRA_PACKAGE_NAME, packageName)
        if (isVideoPlaying) intent.putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MOVIE)
        else intent.putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
        sendBroadcast(intent)
    }

    private fun sendStopSessionIdIntent() {
        val sessionId = VLCOptions.audiotrackSessionId
        if (sessionId == 0) return

        val intent = Intent(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION)
        intent.putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sessionId)
        intent.putExtra(AudioEffect.EXTRA_PACKAGE_NAME, packageName)
        sendBroadcast(intent)
    }

    fun setBenchmark() {
        playlistManager.isBenchmark = true
    }

    fun setHardware() {
        playlistManager.isHardware = true
    }

    fun setTime(time: Long, fast: Boolean = false) {
        val shouldFast = fast || (!playlistManager.isBenchmark && settings.getBoolean(KEY_ALWAYS_FAST_SEEK, false))
        playlistManager.player.setTime(time, shouldFast)
        publishState(time)
    }

    fun getTime() = playlistManager.player.getCurrentTime()

    fun onMediaPlayerEvent(event: MediaPlayer.Event) = mediaPlayerListener.onEvent(event)

    fun onPlaybackStopped(systemExit: Boolean) {
        if (!systemExit) hideNotification(isForeground)
        removePopup()
        if (wakeLock.isHeld) wakeLock.release()
        audioFocusHelper.changeAudioFocus(false)
        // We must publish state before resetting mCurrentIndex
        publishState()
        executeUpdate()
    }

    // Dan: nu mai e private - PopupManager.expandToVideoPlayer() are nevoie sa verifice
    // aceasta precondiție ÎNAINTE de a distruge fereastra proprie (Obiectiv PIP nativ VLC,
    // punctul 2b).
    fun canSwitchToVideo() = playlistManager.player.canSwitchToVideo()

    fun onMediaEvent(event: IMedia.Event) = cbActor.trySend(CbMediaEvent(event))

    fun executeUpdate(pubState: Boolean = false) {
        cbActor.trySend(CbUpdate)
        updateWidget()
        updateMetadata()
        broadcastMetadata()
        if (pubState)
            publishState()
    }

    fun showNotification(): Boolean {
        notificationShowing = true
        return cbActor.trySend(ShowNotification).isSuccess
    }

    @TargetApi(Build.VERSION_CODES.LOLLIPOP)
    private fun showNotificationInternal() {
        // Dan (2026-12-29): telefon/tableta au notificarea de redare; box-urile fara Android TV raman ca inainte
        if (!AndroidDevices.isAndroidTv && AndroidDevices.isTv && Settings.showTvUi) return
        if (isPlayingPopup || !hasRenderer() && isVideoPlaying) {
            hideNotificationInternal(true)
            return
        }
        val mw = playlistManager.getCurrentMedia()
        if (mw != null) {
            val coverOnLockscreen = settings.getBoolean(LOCKSCREEN_COVER, true)
            val seekInCompactView = settings.getBoolean(SHOW_SEEK_IN_COMPACT_NOTIFICATION, false)
            val playing = isPlaying
            val sessionToken = mediaSession.sessionToken
            val ctx = this@PlaybackService
            val metaData = mediaSession.controller.metadata
            lifecycleScope.launch(Dispatchers.Default) {
                delay(100)
                if (isPlayingPopup || !notificationShowing) return@launch
                try {
                    val title = if (metaData == null) mw.title else metaData.getString(MediaMetadataCompat.METADATA_KEY_TITLE)
                    val artist = if (metaData == null) mw.artistName else metaData.getString(MediaMetadataCompat.METADATA_KEY_ALBUM_ARTIST)
                    val album = if (metaData == null) mw.albumName else metaData.getString(MediaMetadataCompat.METADATA_KEY_ALBUM)
                    var cover = if (coverOnLockscreen && metaData != null)
                        metaData.getBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART) else null
                    if (coverOnLockscreen && cover == null)
                        cover = AudioUtil.readCoverBitmap(Uri.decode(mw.artworkMrl), 256)
                    if (cover == null || cover.isRecycled)
                        cover = org.videolan.vlc.gui.helpers.danNowPlayingCard(ctx, org.videolan.vlc.gui.helpers.danNowPlayingKind(mw, videoTracksCount > 0))

                    notification = NotificationHelper.createPlaybackNotification(ctx,
                            canSwitchToVideo(), title, artist, album, cover, playing, isPausable,
                            isSeekable, speed, isPodcastMode, seekInCompactView, enabledActions,
                            sessionToken, sessionPendingIntent)
                    if (isPlayingPopup) return@launch
                    if (!VlcMigrationHelper.isLolliPopOrLater || playing || audioFocusHelper.lossTransient) {
                        if (!isForeground) {
                            ctx.launchForeground(Intent(ctx, PlaybackService::class.java)) {
                                startForegroundCompat(NotificationIds.PLAYBACK, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
                                isForeground = true
                            }
                        } else
                            NotificationManagerCompat.from(ctx).notify(NotificationIds.PLAYBACK.id, notification)
                    } else {
                        if (isForeground) {
                            ServiceCompat.stopForeground(ctx, ServiceCompat.STOP_FOREGROUND_DETACH)
                            isForeground = false
                        }
                        NotificationManagerCompat.from(ctx).notify(NotificationIds.PLAYBACK.id, notification)
                    }
                } catch (e: IllegalArgumentException) {
                    // On somme crappy firmwares, shit can happen
                    Log.e(TAG, "Failed to display notification", e)
                } catch (e: IllegalStateException) {
                    Log.e(TAG, "Failed to display notification", e)
                } catch (e: RuntimeException) {
                    Log.e(TAG, "Failed to display notification", e)
                } catch (e: ArrayIndexOutOfBoundsException) {
                    // Happens on Android 7.0 (Xperia L1 (G3312))
                    Log.e(TAG, "Failed to display notification", e)
                }
            }
        }
    }

    private lateinit var notification: Notification

    private fun currentMediaHasFlag(flag: Int): Boolean {
        val mw = playlistManager.getCurrentMedia()
        return mw != null && mw.hasFlag(flag)
    }

    private fun hideNotification(remove: Boolean): Boolean {
        notificationShowing = false
        return if (::cbActor.isInitialized) cbActor.trySend(HideNotification(remove)).isSuccess else false
    }

    private fun hideNotificationInternal(remove: Boolean) {
        if (!isPlayingPopup && isForeground) {
            ServiceCompat.stopForeground(this@PlaybackService, if (remove) ServiceCompat.STOP_FOREGROUND_REMOVE else ServiceCompat.STOP_FOREGROUND_DETACH)
            isForeground = false
        }
        NotificationManagerCompat.from(this@PlaybackService).cancel(NotificationIds.PLAYBACK.id)
    }

    fun onNewPlayback() = mediaSession.setSessionActivity(sessionPendingIntent)

    fun onPlaylistLoaded() {
        notifyTrackChanged()
        updateMediaQueue()
    }

    @MainThread
    fun pause() = playlistManager.pause()

    @MainThread
    fun play() = playlistManager.play()

    @MainThread
    @JvmOverloads
    fun stop(systemExit: Boolean = false, video: Boolean = false) {
        playlistManager.stop(systemExit, video)
    }

    /**
     * Dan (2026-11-21): boxul TV intra in standby (ecranul se stinge) -> aplicatia se inchide.
     * Android NU inchide aplicatia la standby: ecranul se stinge, dar serviciul de redare (in
     * prim-plan) ramane viu si media canta mai departe. Aici: fereastra PIP se inchide ca de la
     * butonul "Inchide" (pozitia salvata, redarea oprita), orice alta redare se opreste (stop()
     * inchide si playerul video - EXIT_PLAYER - si pe cel audio), iar ecranele TV se inchid la
     * semnalul ACTION_DAN_CLOSE_APP (BaseTvActivity). Doar pe TV: pe telefon/tableta muzica cu
     * ecranul stins e comportamentul normal.
     */
    private var standbyReceiverRegistered = false
    private val standbyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_SCREEN_OFF) return
            closeForStandby()
        }
    }

    /**
     * Dan (2026-11-21): SCREEN_OFF vine abia dupa intrarea in somn (~1,2 s dupa stingerea
     * ecranului); intre timp HDMI reface volumul si sunetul revine putin. Starea ecranului (OFF)
     * vine imediat -> inchidem atunci. SCREEN_OFF ramane plasa de siguranta. !isInteractive =
     * chiar standby, nu alta schimbare a ecranului.
     */
    private val standbyDisplayListener = object : android.hardware.display.DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != android.view.Display.DEFAULT_DISPLAY) return
            val display = (getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager)
                    .getDisplay(displayId) ?: return
            if (display.state != android.view.Display.STATE_OFF) return
            if ((getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).isInteractive) return
            closeForStandby()
        }
    }

    /** Dan (2026-11-22): folosit si de DanPipAccessibilityService (modulul optional application/pip-accessibility) la iesirea pe canale TV / HDMI. */
    fun closeForStandby() {
        if (isPlayingPopup) closePopup()
        else if (hasMedia()) stop()
        androidx.localbroadcastmanager.content.LocalBroadcastManager.getInstance(this@PlaybackService)
                .sendBroadcast(Intent(ACTION_DAN_CLOSE_APP))
    }

    private fun initMediaSession() {
        val mbrIntent = MediaButtonReceiver.buildMediaButtonPendingIntent(this, PlaybackStateCompat.ACTION_PLAY_PAUSE)
        val mbrName = ComponentName(this, MediaButtonReceiver::class.java)
        val playbackState = PlaybackStateCompat.Builder()
                .setActions(enabledActions.getCapabilities())
                .setState(PlaybackStateCompat.STATE_NONE, 0, 0f)
                .build()
        mediaSession = MediaSessionCompat(this, "VLC", mbrName, mbrIntent).apply {
            setFlags(MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS or MediaSessionCompat.FLAG_HANDLES_TRANSPORT_CONTROLS)
            setCallback(MediaSessionCallback(this@PlaybackService))
            setPlaybackState(playbackState)
        }
        try {
            mediaSession.isActive = true
        } catch (e: NullPointerException) {
            // Some versions of KitKat do not support AudioManager.registerMediaButtonIntent
            // with a PendingIntent. They will throw a NullPointerException, in which case
            // they should be able to activate a MediaSessionCompat with only transport
            // controls.
            mediaSession.isActive = false
            mediaSession.setFlags(MediaSessionCompat.FLAG_HANDLES_TRANSPORT_CONTROLS)
            mediaSession.isActive = true
        }

        sessionToken = mediaSession.sessionToken
    }

    private fun updateMetadata() {
        cbActor.trySend(UpdateMeta)
    }

    private suspend fun updateMetadataInternal() {
        val media = playlistManager.getCurrentMedia() ?: return
        if (!this::mediaSession.isInitialized) initMediaSession()
        val ctx = this@PlaybackService
        val length = length
        lastLength = length
        val chapterTitle = if (lastChaptersCount > 0) getCurrentChapter() else null
        val displayMsg = getSubtitleMessage()
        val danHasVideo = videoTracksCount > 0
        displayMsg?.let { scheduler.scheduleAction(UPDATE_META, 5_000L) }
        val bob = withContext(Dispatchers.Default) {
            val carMode = isCarMode()
            val title = media.nowPlaying ?: media.title
            val coverOnLockscreen = settings.getBoolean(LOCKSCREEN_COVER, true)
            val bob = MediaMetadataCompat.Builder().apply {
                putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
                putString(MediaMetadataCompat.METADATA_KEY_MEDIA_ID, MediaSessionBrowser.generateMediaId(media))
                putString(MediaMetadataCompat.METADATA_KEY_GENRE, MediaUtils.getMediaGenre(ctx, media))
                putLong(MediaMetadataCompat.METADATA_KEY_TRACK_NUMBER, media.trackNumber.toLong())
                putString(MediaMetadataCompat.METADATA_KEY_ARTIST, MediaUtils.getMediaArtist(ctx, media))
                putString(MediaMetadataCompat.METADATA_KEY_ALBUM_ARTIST, MediaUtils.getMediaReferenceArtist(ctx, media))
                putString(MediaMetadataCompat.METADATA_KEY_ALBUM, MediaUtils.getMediaAlbum(ctx, media))
                putLong(MediaMetadataCompat.METADATA_KEY_DURATION, if (length != 0L) length else -1L)
            }
            if (carMode) {
                val speedStr = buildString {
                    append(speed.formatRateString())
                    if (settings.getBoolean(KEY_PLAYBACK_SPEED_AUDIO_GLOBAL, false))
                        append(" (${getString(R.string.playback_speed_all_tracks)})")
                    else
                        append(" (${getString(R.string.playback_speed_this_track)})")
                }
                var carTitle = title
                var carSubtitle = MediaUtils.getDisplaySubtitle(ctx, media)
                val shortQueue = settings.getInt(KEY_ANDROID_AUTO_QUEUE_FORMAT_VAL, 1) == 0
                val queueInfo = MediaUtils.getQueuePosition(currentMediaPosition, mediaListSize, shortQueue)

                /* Add the queue position information to the underlying string */
                when (settings.getInt(KEY_ANDROID_AUTO_QUEUE_INFO_POS_VAL, 3)) {
                    1 -> carTitle = TextUtils.separatedString(queueInfo, carTitle.markBidi())
                    2 -> carTitle = TextUtils.separatedString(carTitle.markBidi(), queueInfo)
                    3 -> carSubtitle = TextUtils.separatedString(queueInfo, carSubtitle)
                }
                if (speed != 1F) carSubtitle = TextUtils.separatedString(speedStr, carSubtitle)
                /**
                 * This section allows for variability in the title and subtitle contents.
                 */
                // Set Display Title
                val displayTitle = arrayOf(chapterTitle, carTitle).firstNotNullAsSpannable()?.also {
                    val titleScaleFactor = settings.getInt(KEY_ANDROID_AUTO_TITLE_SCALE_VAL, 100) / 100f
                    it.setSpan(RelativeSizeSpan(titleScaleFactor), 0, it.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                // Set Display Subtitle Font Size
                val displaySubtitle = arrayOf(displayMsg, carSubtitle).firstNotNullAsSpannable()?.also {
                    val subTitleScaleFactor = settings.getInt(KEY_ANDROID_AUTO_SUBTITLE_SCALE_VAL, 100) / 100f
                    it.setSpan(RelativeSizeSpan(subTitleScaleFactor), 0, it.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                    // Add italics for subtitle messages
                    if (displayMsg != null) { it.setSpan(StyleSpan(Typeface.ITALIC), 0, it.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE) }
                }
                // Add the data to the Bundle
                bob.putText(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, displayTitle)
                bob.putText(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE, displaySubtitle)
                bob.putText(MediaMetadataCompat.METADATA_KEY_DISPLAY_DESCRIPTION, MediaUtils.getMediaAlbum(ctx, media))
            }
            if (Permissions.canReadStorage(ctx) && coverOnLockscreen) {
                val albumArtUri = when {
                    isSchemeHttpOrHttps(media.artworkMrl) -> {
                        //ArtworkProvider will cache remote images
                        ArtworkProvider.buildUri(ctx, Uri.Builder()
                                .appendPath(ArtworkProvider.REMOTE)
                                .appendQueryParameter(ArtworkProvider.PATH, media.artworkMrl)
                                .build())
                    }
                    else -> {
                        //The media id may be 0 on resume
                        val mw = getFromMl { findMedia(media) }
                        val mediaId = MediaSessionBrowser.generateMediaId(mw)
                        artworkMap[mediaId] ?: ArtworkProvider.buildMediaUri(ctx, mw)
                    }
                }
                // Dan (2026-12-25): felul cartonasului generic merge in adresa (media din afara bibliotecii are id 0, tipul s-ar
                // pierde); adresa noua -> launcher-ul nu mai arata poza veche tinuta minte
                val danKind = org.videolan.vlc.gui.helpers.danNowPlayingKind(media, danHasVideo)
                bob.putString(MediaMetadataCompat.METADATA_KEY_ALBUM_ART_URI,
                        albumArtUri.buildUpon().appendQueryParameter(org.videolan.vlc.gui.helpers.DAN_CARD_PARAM, danKind).build().toString())
                if (!carMode) {
                    val cover = AudioUtil.readCoverBitmap(Uri.decode(media.artworkMrl), 512)
                    val config = cover?.config
                    if (config != null)
                    //In case of format not supported
                        bob.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, cover.copy(config, false))
                    else
                        bob.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, org.videolan.vlc.gui.helpers.danNowPlayingCard(ctx, danKind))
                }
            }
            return@withContext bob.build()
        }
        if (this@PlaybackService::mediaSession.isInitialized) mediaSession.setMetadata(bob)
    }

    /** Dan (2026-12-29): bifa "Anunt catre sistem redare" (doar TV; in rest se anunta mereu). */
    fun danAnnounces() = !AndroidDevices.isAndroidTv || settings.getBoolean(org.videolan.tools.KEY_DAN_ANNOUNCE_PLAYBACK, true)

    /** Bifa schimbata in timpul redarii: anuntul se reface pe loc. */
    fun danAnnounceChanged() = publishState()

    private fun publishState(position: Long? = null) {
        if (!this::mediaSession.isInitialized) return
        if (AndroidDevices.isAndroidTv) scheduler.cancelAction(END_MEDIASESSION)
        val pscb = PlaybackStateCompat.Builder()
        var actions = PlaybackAction.createActivePlaybackActions()
        val hasMedia = playlistManager.hasCurrentMedia()
        var time = position ?: getTime()
        var state = PlayerController.playbackState
        when (state) {
            PlaybackStateCompat.STATE_PLAYING -> actions.addAll(PlaybackAction.ACTION_PAUSE, PlaybackAction.ACTION_STOP)
            PlaybackStateCompat.STATE_PAUSED -> actions.addAll(PlaybackAction.ACTION_PLAY, PlaybackAction.ACTION_STOP)
            else -> {
                actions.add(PlaybackAction.ACTION_PLAY)
                val media = if (AndroidDevices.isAndroidTv && !AndroidUtil.isOOrLater && hasMedia) playlistManager.getCurrentMedia() else null
                if (media != null) { // Hack to show a now paying card on Android TV
                    val length = media.length
                    time = media.time
                    val progress = if (length <= 0L) 0f else time / length.toFloat()
                    if (progress < 0.95f) {
                        state = PlaybackStateCompat.STATE_PAUSED
                        scheduler.scheduleAction(END_MEDIASESSION, 900_000L)
                    }
                }
            }
        }
        // Dan (2026-12-29): "Anunt catre sistem redare" debifat -> sistemul primeste "pauza" cat filmul merge (redarea neatinsa); starea adevarata ramane [state]
        if (state == PlaybackStateCompat.STATE_PLAYING && !danAnnounces()) pscb.setState(PlaybackStateCompat.STATE_PAUSED, time, 0f)
        else pscb.setState(state, time, if (isPaused) 0f else playlistManager.player.getRate())
        pscb.setActiveQueueItemId(playlistManager.currentIndex.toLong())
        val repeatType = PlaylistManager.repeating.value
        val podcastMode = isPodcastMode
        if (repeatType != PlaybackStateCompat.REPEAT_MODE_NONE || hasNext())
            actions.add(PlaybackAction.ACTION_SKIP_TO_NEXT)
        if (repeatType != PlaybackStateCompat.REPEAT_MODE_NONE || hasPrevious() || (isSeekable && !podcastMode))
            actions.add(PlaybackAction.ACTION_SKIP_TO_PREVIOUS)

        when {
            podcastMode -> {
                manageAutoActions(actions, pscb, repeatType, true)
                pscb.addCustomAction(CUSTOM_ACTION_BOOKMARK, getString(R.string.add_bookmark), R.drawable.ic_bookmark_add)
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !isCarMode() -> addCustomSeekActions(pscb)
            else -> manageAutoActions(actions, pscb, repeatType)
        }
        pscb.setActions(actions.getCapabilities())
        mediaSession.setRepeatMode(repeatType)
        mediaSession.setShuffleMode(if (isShuffling) PlaybackStateCompat.SHUFFLE_MODE_ALL else PlaybackStateCompat.SHUFFLE_MODE_NONE)
        mediaSession.setExtras(Bundle().apply {
            putBoolean(WEARABLE_RESERVE_SLOT_SKIP_TO_NEXT, !podcastMode)
            putBoolean(WEARABLE_RESERVE_SLOT_SKIP_TO_PREV, !podcastMode)
            putBoolean(PLAYBACK_SLOT_RESERVATION_SKIP_TO_NEXT, !podcastMode)
            putBoolean(PLAYBACK_SLOT_RESERVATION_SKIP_TO_PREV, !podcastMode)
        })
        currentMediaWrapper?.takeIf { it.id != 0L }?.let { mw ->
            pscb.setExtras(Bundle().apply {
                putString(MediaConstants.PLAYBACK_STATE_EXTRAS_KEY_MEDIA_ID, MediaSessionBrowser.generateMediaId(mw))
            })
        }
        // Nu dezactiva MediaSession-ul cat timp mai exista media in coada (hasMedia), chiar daca
        // starea momentana e STOPPED - cazul PlaylistManager.playIndex() opreste explicit audio-ul
        // inainte de a deschide un video nou (player.stop()), ceea ce altfel dezactiva sesiunea
        // pentru cateva sute de ms. Google TV vede sesiunea disparand, distruge sesiunea Cast
        // asociata, si la refacere trimite o comanda STOP inapoi prin MediaSessionCallback.onStop()
        // - care oprea tot playerul, inclusiv video-ul abia deschis (vezi Tema/video_crash_2_opus.md).
        // Un stop real tot dezactiveaza sesiunea normal: PlaylistManager.stop() goleste playlist-ul
        // (deci hasMedia devine false) INAINTE sa apeleze publishState().
        val mediaIsActive = state != PlaybackStateCompat.STATE_STOPPED || hasMedia
        val update = mediaSession.isActive != mediaIsActive
        updateMediaQueueSlidingWindow()
        mediaSession.setPlaybackState(pscb.build())
        enabledActions = actions
        mediaSession.isActive = mediaIsActive
        mediaSession.setQueueTitle(getString(R.string.music_now_playing))
        if (update) {
            if (mediaIsActive) sendStartSessionIdIntent()
            else sendStopSessionIdIntent()
        }
    }

    private fun manageAutoActions(actions: FlagSet<PlaybackAction>, pscb: PlaybackStateCompat.Builder, repeatType: Int, podcastMode: Boolean = false) {
        if (playlistManager.canRepeat())
            actions.add(PlaybackAction.ACTION_SET_REPEAT_MODE)
        if (playlistManager.canShuffle())
            actions.add(PlaybackAction.ACTION_SET_SHUFFLE_MODE)
        /* Always add the icons, regardless of the allowed actions */
        if (!podcastMode) {
            val shuffleResId = when {
                isShuffling -> R.drawable.ic_auto_shuffle_enabled
                else -> R.drawable.ic_auto_shuffle_disabled
            }
            pscb.addCustomAction(CUSTOM_ACTION_SHUFFLE, getString(R.string.shuffle_title), shuffleResId)
        }
        if (!podcastMode || repeatType != PlaybackStateCompat.REPEAT_MODE_NONE) {
            val repeatResId = when (repeatType) {
                PlaybackStateCompat.REPEAT_MODE_ALL -> R.drawable.ic_auto_repeat_pressed
                PlaybackStateCompat.REPEAT_MODE_ONE -> R.drawable.ic_auto_repeat_one_pressed
                else -> R.drawable.ic_auto_repeat_normal
            }
            pscb.addCustomAction(CUSTOM_ACTION_REPEAT, getString(R.string.repeat_title), repeatResId)
        }
        addCustomSeekActions(pscb, podcastMode or settings.getBoolean(ENABLE_ANDROID_AUTO_SEEK_BUTTONS, false))
        addCustomSpeedActions(pscb, podcastMode or settings.getBoolean(ENABLE_ANDROID_AUTO_SPEED_BUTTONS, false))
    }

    private fun addCustomSeekActions(pscb: PlaybackStateCompat.Builder, showSeekActions: Boolean = true) {
        if (!showSeekActions) return
        val ctx = applicationContext
        /* Rewind */
        pscb.addCustomAction(PlaybackStateCompat.CustomAction.Builder(CUSTOM_ACTION_REWIND,
                getString(R.string.playback_rewind),
                DrawableCache.getDrawableFromMemCache(ctx, "ic_auto_rewind_${Settings.audioJumpDelay}", R.drawable.ic_auto_rewind))
                .setExtras(Bundle().apply { putBoolean(WEARABLE_SHOW_CUSTOM_ACTION, true) })
                .build())
        /* Fast Forward */
        pscb.addCustomAction(PlaybackStateCompat.CustomAction.Builder(CUSTOM_ACTION_FAST_FORWARD,
                getString(R.string.playback_forward),
                DrawableCache.getDrawableFromMemCache(ctx, "ic_auto_forward_${Settings.audioJumpDelay}", R.drawable.ic_auto_forward))
                .setExtras(Bundle().apply { putBoolean(WEARABLE_SHOW_CUSTOM_ACTION, true) })
                .build())
    }

    private fun addCustomSpeedActions(pscb: PlaybackStateCompat.Builder, showSpeedActions: Boolean = true) {
        if (showSpeedActions) {
            val speedIcons = hashMapOf(
                    0.50f to R.drawable.ic_auto_speed_0_50,
                    0.80f to R.drawable.ic_auto_speed_0_80,
                    1.00f to R.drawable.ic_auto_speed_1_00,
                    1.10f to R.drawable.ic_auto_speed_1_10,
                    1.20f to R.drawable.ic_auto_speed_1_20,
                    1.50f to R.drawable.ic_auto_speed_1_50,
                    2.00f to R.drawable.ic_auto_speed_2_00
            )
            val speedResId = speedIcons[speedIcons.keys.minByOrNull { (speed - it).absoluteValue }]
                    ?: R.drawable.ic_auto_speed
            pscb.addCustomAction(CUSTOM_ACTION_SPEED, getString(R.string.playback_speed), speedResId)
        }
    }

    fun notifyTrackChanged() {
        subtitleMessage.clear()
        updateMetadata()
        updateWidget()
        broadcastMetadata()
    }

    fun onMediaListChanged() {
        executeUpdate()
        updateMediaQueue()
    }

    @MainThread
    fun next(force: Boolean = true) = playlistManager.next(force)

    @MainThread
    fun previous(force: Boolean) = playlistManager.previous(force)

    @MainThread
    fun shuffle() {
        playlistManager.shuffle()
        publishState()
        browserCallback.onShuffleChanged()
    }

    private fun updateWidget() {
        if (widget != 0 && !isVideoPlaying) {
            updateWidgetState()
        }
    }

    private fun sendWidgetBroadcast(intent: Intent) {
        intent.component = ComponentName(this@PlaybackService, if (widget == 1) VLCAppWidgetProviderWhite::class.java else if (widget == 3) MiniPlayerAppWidgetProvider::class.java else VLCAppWidgetProviderBlack::class.java)
        sendBroadcast(intent)
    }

    fun updateWidgetState() {
        val widgetIntents = arrayOf(Intent(VLCAppWidgetProvider.ACTION_WIDGET_UPDATE), Intent(MiniPlayerAppWidgetProvider.ACTION_WIDGET_UPDATE))
        lifecycleScope.launch(Dispatchers.Default) { widgetIntents.forEach { sendWidgetBroadcast(it) } }
    }

    private fun updateWidgetPosition(pos: Float) {
        val mw = playlistManager.getCurrentMedia()
        if (mw == null || widget == 0 || isVideoPlaying) return
        // no more than one widget mUpdateMeta for each 1/50 of the song
        val timestamp = System.currentTimeMillis()
        if (BuildConfig.DEBUG) Log.d("AppWidget", "PositionChanged // $widgetPositionTimestamp")
        if (!playlistManager.hasCurrentMedia() || timestamp - widgetPositionTimestamp < 500)
            return
        widgetPositionTimestamp = timestamp
        sendWidgetBroadcast(Intent(MiniPlayerAppWidgetProvider.ACTION_WIDGET_UPDATE_POSITION)
                .putExtra("position", pos))
    }

    private fun broadcastMetadata() {
        val media = playlistManager.getCurrentMedia()
        if (isVideoPlaying) return
        if (lifecycleScope.isActive) lifecycleScope.launch(Dispatchers.Default) {
            sendBroadcast(Intent("com.android.music.metachanged")
                    .putExtra("track", media?.nowPlaying ?: media?.title)
                    .putExtra("artist", if (media != null) MediaUtils.getMediaArtist(this@PlaybackService, media) else null)
                    .putExtra("album", if (media != null) MediaUtils.getMediaAlbum(this@PlaybackService, media) else null)
                    .putExtra("duration", media?.length ?: 0)
                    .putExtra("playing", isPlaying)
                    .putExtra("package", "org.videolan.vlc")
                    .apply {
                        if (lastChaptersCount > 0) getCurrentChapter()?.let { putExtra("chapter", it) }
                    })
        }
    }

    private fun loadLastAudioPlaylist() {
        if (!AndroidDevices.isAndroidTv) {
            // If playback in background is enabled it should load the last media of any type
            // not only audio
            // If playback in background isn't enabled, then only audio should be played whether the
            // last media played is audio or not
            val videoPlaybackInBackground = settings.getString(KEY_VIDEO_APP_SWITCH, "0").let { it == "1" || it == "3" }
            val lastMediaPlayedIsAudio = settings.getBoolean(KEY_CURRENT_MEDIA_IS_AUDIO, false)

            val playlistType = if (lastMediaPlayedIsAudio || !videoPlaybackInBackground)
                PLAYLIST_TYPE_AUDIO
            else
                PLAYLIST_TYPE_ALL
            loadLastPlaylist(playlistType)
        }
    }

    fun loadLastPlaylist(type: Int) {
        forceForeground(true)
        if (!playlistManager.loadLastPlaylist(type)) {
            Toast.makeText(this, getString(R.string.resume_playback_error), Toast.LENGTH_LONG).show()
            stopService(Intent(applicationContext, PlaybackService::class.java))
        }
    }

    fun showToast(text: String, duration: Int, isError: Boolean = false) {
        scheduler.cancelAction(SHOW_TOAST)
        scheduler.startAction(SHOW_TOAST, bundleOf("text" to text, "duration" to duration, "isError" to isError))
    }

    @MainThread
    fun canShuffle() = playlistManager.canShuffle()

    @MainThread
    fun hasMedia() = PlaylistManager.hasMedia()

    @MainThread
    fun hasPlaylist() = playlistManager.hasPlaylist()

    @MainThread
    fun addCallback(cb: Callback) = cbActor.trySend(CbAdd(cb))

    @MainThread
    fun removeCallback(cb: Callback) = cbActor.trySend(CbRemove(cb))

    private fun restartPlaylistManager() = playlistManager.restartCurrentMedia()
    fun restartMediaPlayer() = playlistManager.restartCurrentMedia()

    fun saveMediaMeta() = playlistManager.saveMediaMeta()

    fun isValidIndex(positionInPlaylist: Int) = playlistManager.isValidPosition(positionInPlaylist)

    /**
     * Loads a selection of files (a non-user-supplied collection of media)
     * into the primary or "currently playing" playlist.
     *
     * @param mediaPathList A list of locations to load
     * @param position The position to start playing at
     */
    @MainThread
    private fun loadLocations(mediaPathList: List<String>, position: Int) = playlistManager.loadLocations(mediaPathList, position)

    @MainThread
    fun loadUri(uri: Uri?) = loadLocation(uri!!.toString())

    @MainThread
    fun loadLocation(mediaPath: String) = loadLocations(listOf(mediaPath), 0)

    @MainThread
    fun load(mediaList: Array<MediaWrapper>?, position: Int) {
        mediaList?.let { load(it.toList(), position) }
    }

    @MainThread
    fun load(mediaList: List<MediaWrapper>, position: Int): Job {
        if (mediaList.size == 1 && org.videolan.tools.DanDiag.ENABLED) Log.i(TAG, "DIAG PlaybackService.load: single-item call, size=${mediaList.size} position=$position", Exception("DIAG real caller stack"))
        return lifecycleScope.launch { playlistManager.load(mediaList, position) }
    }

    private fun updateMediaQueue() = lifecycleScope.launch(start = CoroutineStart.UNDISPATCHED) {
        if (!this@PlaybackService::mediaSession.isInitialized) initMediaSession()
        artworkMap = HashMap<String, Uri>().also {
            val ctx = this@PlaybackService
            val artworkToUriCache = HashMap<String, Uri>()
            for (media in playlistManager.getMediaList()) {
                try {
                    val artworkMrl = media.artworkMrl
                    if (!artworkMrl.isNullOrEmpty() && isPathValid(artworkMrl)) {
                        val artworkUri = artworkToUriCache.getOrPut(artworkMrl) { ArtworkProvider.buildMediaUri(ctx, media) }
                        val key = MediaSessionBrowser.generateMediaId(media)
                        it[key] = artworkUri
                    }
                } catch (e: java.lang.NullPointerException) {
                    Log.e("PlaybackService", "Caught NullPointerException", e)
                    VLCCrashHandler.saveLog(e, "NullPointerException in PlaybackService updateMediaQueue")
                }
            }
            artworkToUriCache.clear()
        }
        updateMediaQueueSlidingWindow(true)
    }

    /**
     * Set the mediaSession queue to a sliding window of fifteen tracks max, with the current song
     * centered in the queue (when possible). Fifteen tracks are used instead of seventeen to
     * prevent the "Search By Name" bar from appearing on the top of the window.
     * If Android Auto is exited, set the entire queue on the next update so that Bluetooth
     * headunits that report the track number show the correct value in the playlist.
     */
    private fun updateMediaQueueSlidingWindow(mediaListChanged: Boolean = false) = lifecycleScope.launch(start = CoroutineStart.UNDISPATCHED) {
        if (isCarMode()) {
            val mediaList = playlistManager.getMediaList()
            val halfWindowSize = 7
            val windowSize = 2 * halfWindowSize + 1
            val songNum = currentMediaPosition + 1
            var fromIndex = 0
            var toIndex = (mediaList.size).coerceAtMost(windowSize)
            if (songNum > halfWindowSize) {
                toIndex = (songNum + halfWindowSize).coerceAtMost(mediaList.size)
                fromIndex = (toIndex - windowSize).coerceAtLeast(0)
            }
            //The on-screen queue icon will disappear if an empty queue is passed.
            if (mediaList.isNotEmpty()) buildQueue(mediaList, fromIndex, toIndex)
            prevUpdateInCarMode = true
        } else if (mediaListChanged || prevUpdateInCarMode) {
            buildQueue(playlistManager.getMediaList())
            prevUpdateInCarMode = false
        }
    }

    private fun buildQueue(mediaList: List<MediaWrapper>, fromIndex: Int = 0, toIndex: Int = mediaList.size) = lifecycleScope.launch(start = CoroutineStart.UNDISPATCHED) {
        if (!this@PlaybackService.lifecycle.currentState.isAtLeast(Lifecycle.State.CREATED)) return@launch
        val ctx = this@PlaybackService
        val queue = withContext(Dispatchers.Default) {
            ArrayList<MediaSessionCompat.QueueItem>(toIndex - fromIndex).also {
                for ((position, media) in mediaList.subList(fromIndex, toIndex).withIndex()) {
                    val title: String? = media.nowPlaying ?: media.title
                    val mediaId = MediaSessionBrowser.generateMediaId(media)
                    val iconUri = when {
                        isSchemeHttpOrHttps(media.artworkMrl) -> {
                            //ArtworkProvider will cache remote images
                            ArtworkProvider.buildUri(ctx, Uri.Builder()
                                    .appendPath(ArtworkProvider.REMOTE)
                                    .appendQueryParameter(ArtworkProvider.PATH, media.artworkMrl)
                                    .build())
                        }
                        ThumbnailsProvider.isMediaVideo(media) -> ArtworkProvider.buildMediaUri(ctx, media)
                        else -> artworkMap[mediaId] ?: ctx.resources.getResourceUri(R.drawable.ic_auto_nothumb)
                    }
                    val mediaDesc = MediaDescriptionCompat.Builder()
                            .setTitle(title)
                            .setSubtitle(MediaUtils.getMediaArtist(ctx, media))
                            .setDescription(MediaUtils.getMediaAlbum(ctx, media))
                            .setIconUri(iconUri)
                            .setMediaUri(media.uri)
                            .setMediaId(mediaId)
                            .build()
                    it.add(MediaSessionCompat.QueueItem(mediaDesc, (fromIndex + position).toLong()))
                }
            }
        }
        mediaSession.setQueue(queue)
    }

    fun displayPlaybackError(@StringRes resId: Int) {
        if (!this@PlaybackService::mediaSession.isInitialized) initMediaSession()
        val ctx = this@PlaybackService
        if (isPlaying) {
            stop()
        }
        val playbackState = PlaybackStateCompat.Builder()
                .setState(PlaybackStateCompat.STATE_ERROR, 0, 0f)
                .setErrorMessage(PlaybackStateCompat.ERROR_CODE_NOT_SUPPORTED, ctx.getString(resId))
                .build()
        mediaSession.setPlaybackState(playbackState)
    }

    fun displaySubtitleMessage(vararg messages: String?) {
        var endTime = System.currentTimeMillis()
        subtitleMessage.clear()
        messages.forEach { msg ->
            endTime += 5000L
            msg?.let { subtitleMessage.addLast(Pair(it, endTime)) }
        }
        executeUpdate()
    }

    private fun getSubtitleMessage(): String? {
        return subtitleMessage.peek()?.let {
            when {
                System.currentTimeMillis() > it.second -> {
                    subtitleMessage.poll()
                    subtitleMessage.peek()?.first
                }
                else -> it.first
            }
        }
    }

    @MainThread
    fun load(media: MediaWrapper) = load(listOf(media), 0)

    /**
     * Play a media from the media list (playlist)
     *
     * @param index The index of the media
     * @param flags LibVLC.MEDIA_* flags
     */
    @JvmOverloads
    fun playIndex(index: Int, flags: Int = 0) {
        lifecycleScope.launch(start = CoroutineStart.UNDISPATCHED) { playlistManager.playIndex(index, flags) }
    }

    fun playIndexOrLoadLastPlaylist(index: Int) {
        if (hasMedia()) playIndex(index)
        else {
            settings.edit {
                putLong(POSITION_IN_SONG, 0L)
                putInt(POSITION_IN_AUDIO_LIST, index)
            }
            loadLastPlaylist(PLAYLIST_TYPE_AUDIO)
        }
    }

    @MainThread
    fun flush() {
        /* HACK: flush when activating a video track. This will force an
         * I-Frame to be displayed right away. */
        if (isSeekable) {
            // Dan (2026-12-12): a doua cerere in mai putin de 1 s (dovedit la intrarea in PIP SDR: doua salturi la rand) -> sarita
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - danLastFlush < 1000) return
            danLastFlush = now
            val time = getTime()
            if (time > 0)
                seek(time)
        }
    }
    private var danLastFlush = 0L

    /**
     * Use this function to show an URI in the audio interface WITHOUT
     * interrupting the stream.
     *
     * Mainly used by VideoPlayerActivity in response to loss of video track.
     */

    @MainThread
    fun showWithoutParse(index: Int, forPopup: Boolean = false) {
        // Dan (2026-11-20): "Suprafata (Surface)" - spre PIP pe strat, imaginea nu se opreste
        if (!(forPopup && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && org.videolan.vlc.gui.video.DanSurfaceLayer.handoff))
            playlistManager.setVideoTrackEnabled(false)
        val media = playlistManager.getMedia(index) ?: return
        // Show an URI without interrupting/losing the current stream
        if (BuildConfig.DEBUG) Log.v(TAG, "Showing index " + index + " with playing URI " + media.uri)
        playlistManager.currentIndex = index
        notifyTrackChanged()
        PlaylistManager.showAudioPlayer.value = !isVideoPlaying && !forPopup
        showNotification()
    }

    fun setVideoTrackEnabled(enabled: Boolean) = playlistManager.setVideoTrackEnabled(enabled)

    /** Dan (2026-12-06): chemat de PlaylistManager cand pista video se opreste - PIP: negrul din rama revine imediat. */
    fun danPipVideoStopping() { popupManager?.danVideoStopping() }

    fun switchToVideo() = playlistManager.switchToVideo()

    @MainThread
    fun switchToPopup(index: Int) {
        // Dan (2026-12-06): PIP SDR 2 - film HDR: imaginea OPRITA complet inainte de fereastra (pista video oprita, motorul
        // dezlegat de suprafata ecranului intreg); doar pista audio continua. Fereastra porneste imaginea pe suprafata ei.
        if (org.videolan.vlc.gui.video.PopupManager.danSdr2FreshEntry) {
            playlistManager.setVideoTrackEnabled(false)
            vout?.detachViews()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) org.videolan.vlc.gui.video.DanSurfaceLayer.onPlaybackStopped()
            Log.i(TAG, "PIP SDR 2: film HDR - imaginea oprita complet, doar sunetul continua")
        }
        playlistManager.saveMediaMeta()
        showWithoutParse(index, true)
        showPopup()
        popupManager?.danSoundCoverFromFull()   // Dan (2026-12-30): telefon/tableta
    }

    /** Dan (2026-12-01): PIP View "separat" - fereastra inchisa si filmul redeschis DIRECT in PIP (ca din playlist). */
    /** Dan (2026-12-05): PIP SDR - chemat de playlist INAINTE de pornirea filmului urmator. */
    @MainThread
    fun danPipBeforeNextFilm() { popupManager?.danPrepareNextFilm() }

    @MainThread
    fun danSepReopenDirect() {
        if (popupManager == null || !hasMedia()) return
        // Dan (2026-12-02): FARA repornirea filmului (showPopupDirect -> playIndex deschidea fisierul din nou: ~1,5 s negru,
        // log Mi 14:28:49-51). Ca la intrarea obisnuita in PIP (switchToPopup): pista video oprita, fereastra noua, pista
        // repornita in onSurfacesCreated - doar decodorul imaginii porneste din nou, redarea si sunetul continua.
        playlistManager.setVideoTrackEnabled(false)
        PopupManager.danKeepOldWindow = true   // Dan (2026-12-06): fereastra veche (neagra) ramane pana se deseneaza cea noua
        removePopup()
        showPopupOverCurrent()
    }

    /** Dan (2026-12-29): telefon/tableta - film (sau stream cu imagine) care merge acum doar cu sunetul. */
    private fun danFilmAsSound(): Boolean {
        if (AndroidDevices.isTv || playlistManager.player.isVideoPlaying()) return false
        val mw = playlistManager.getCurrentMedia() ?: return false
        return if (mw.type == MediaWrapper.TYPE_VIDEO) playlistManager.videoBackground || !mw.hasFlag(MediaWrapper.MEDIA_FORCE_AUDIO)
        else playlistManager.danPipMinimized && canSwitchToVideo()
    }

    private var danKeepForeground = false

    /** Dan (2026-12-29): PIP-ul isi scoate notificarea. true = NU o opri (linia din PIP: notificarea de redare ii ia locul). */
    fun danPopupForegroundEnds(): Boolean {
        if (AndroidDevices.isTv && !danKeepForeground) return false   // Dan (2026-12-30): TV doar la "fundal" din meniu
        isForeground = danKeepForeground
        return danKeepForeground
    }

    /** Dan (2026-12-30): DOAR TV, "fundal" - motorul pastreaza filmul (comprimat) de la ultimul cadru-cheie; la revenire
     *  sunetul nu se taie (fara salt pe loc) si imaginea porneste de acolo. */
    var danFundalKept = false
        private set

    private fun danKeepFundal(on: Boolean) {
        danFundalKept = on
        val player = mediaplayer
        player.danNoJumpOnReturn = on
        (player.libVLC as? org.videolan.libvlc.LibVLC)?.danSetGopBg(on)
    }

    /** codecurile la care motorul recunoaste cadrul-cheie (es_out.c DanGopIsKey); celelalte -> saltul pe loc, ca inainte */
    private fun danFundalCodec(): Boolean {
        val codec = (mediaplayer.currentVideoTrack as? IMedia.VideoTrack)?.codec ?: return false
        return listOf("H264", "HEVC", "AV1", "VP9", "MPEG-1/2").any { codec.contains(it, true) }
    }

    /**
     * Dan (2026-12-29): DOAR telefon/tableta - linia din dreapta sus a ferestrei PIP: fereastra dispare, imaginea se opreste,
     * sunetul continua (ca modul Fundal). Si piesele urmatoare merg doar cu sunet, pana la revenirea din "Acum se reda" /
     * notificare.
     * Dan (2026-12-30): si pe TV, butonul "fundal" din meniul PIP - aceeasi stare ca modul Fundal de la BACK din player.
     */
    @MainThread
    fun danMinimizePopup() {
        if (!isPlayingPopup) return
        val mw = currentMediaWrapper ?: return
        val film = mw.type == MediaWrapper.TYPE_VIDEO || canSwitchToVideo()
        playlistManager.danMinimizePip()
        if (film) {
            if (AndroidDevices.isTv && isPlaying && danFundalCodec()) danKeepFundal(true)   // inainte de oprirea pistei video
            mw.addFlags(MediaWrapper.MEDIA_FORCE_AUDIO)
            // inainte de inchiderea ferestrei: altfel PIP SDR reporneste imaginea la iesire
            playlistManager.setVideoTrackEnabled(false)
        }
        val keys = popupManager
        danKeepForeground = true
        removePopup()
        danKeepForeground = false
        if (AndroidDevices.isTv && keys != null) danStartBackgroundKeys(keys)
        danReturnJumpAt = 0L
        if (film) showWithoutParse(currentMediaPosition)
        else showNotification()
        onNewPlayback()
    }

    /** Dan (2026-12-31): "Iesire extern in fundal" - iesirea din program de pe ecranul intreg: aceeasi stare ca butonul "fundal",
     *  direct, fara sa apara fereastra PIP. [returnWithPip] = la intoarcerea in program revine PIP-ul; modul "Fundal" (Mod fundal/PIP)
     *  ramane pe sunet, ca pana acum. */
    @MainThread
    fun danFullToBackground(returnWithPip: Boolean) {
        if (isPlayingPopup) return
        val mw = currentMediaWrapper ?: return
        playlistManager.saveMediaMeta()
        playlistManager.danMinimizePip()
        if (isPlaying && danFundalCodec()) danKeepFundal(true)   // inainte de oprirea pistei video
        mw.addFlags(MediaWrapper.MEDIA_FORCE_AUDIO)
        playlistManager.setVideoTrackEnabled(false)
        mediaplayer.detachViews()
        danStartBackgroundKeys(popupManager ?: PopupManager(this))
        danReturnWithPip = returnWithPip
        danReturnJumpAt = 0L
        showWithoutParse(currentMediaPosition)
        onNewPlayback()
    }

    /* Dan (2026-12-30): TV, "fundal" - tasta aleasa in "Control PIP extern" (MUTE / VOLUME) aduce PIP-ul inapoi, din afara
     * programului. Vezi PopupManager.danListenInBackground. */
    private var danBackgroundKeys: PopupManager? = null
    /** Dan (2026-12-31): sunetul singur vine din bifa "Iesire extern in fundal" -> la intoarcerea in program revine PIP-ul.
     *  Dupa butonul "fundal" nu (ramane pe sunet). */
    private var danReturnWithPip = false
    private val danBackgroundKeysObserver = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_START) {
            danBackgroundKeys?.danForegroundChanged()
            danPostBar()
        }
    }

    /* Dan (2026-12-31): banda PIP ramane sus cat redarea merge in fundal in afara programului (DanBackgroundBar). */
    private var danBar: org.videolan.vlc.gui.video.DanBackgroundBar? = null
    private var danBringOnPlay = false
    val danBarMenuOpen: Boolean
        get() = danBar?.menuOpen == true

    /** true = butoanele barei s-au deschis; false = fara bara (nu e Google TV) */
    fun danOpenBarMenu(): Boolean {
        val bar = danBar ?: return false
        bar.openMenu()
        return true
    }

    fun danCloseBarMenu() { danBar?.closeMenu() }

    private fun danPostBar() { android.os.Handler(android.os.Looper.getMainLooper()).post { danUpdateBar() } }

    private fun danUpdateBar() {
        val keys = danBackgroundKeys
        val wanted = keys != null && AndroidDevices.isTv && !danNoPipOutside()
                && org.videolan.vlc.gui.video.DanBackgroundBar.enabled(this)
                && !ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                && org.videolan.vlc.util.Permissions.canDrawOverlays(this) && keys.danBarHint() != null
        if (wanted == (danBar != null)) return
        if (!wanted) {
            danRemoveBar()
            return
        }
        val width = if (lastBoxWidthPx > 0) lastBoxWidthPx + 2 * PopupLayout.FRAME_SIDE else resources.getDimensionPixelSize(R.dimen.video_pip_width)
        org.videolan.vlc.gui.video.DanBackgroundBar(this, keys!!, width).let { if (it.show()) danBar = it }
    }

    private fun danRemoveBar() {
        val bar = danBar ?: return
        if (bar.menuOpen) danBackgroundKeys?.hideMenu()   // sunetul oprit de MUTE revine
        danBar = null
        bar.remove()
    }

    /** Butonul de ecran complet din bara: prima apasare aduce doar PIP-ul. Pe pauza: porneste redarea si PIP-ul vine odata cu ea. */
    fun danBringPipFromBar() {
        if (isPlaying) danRestoreFromBackground()
        else {
            danBringOnPlay = true
            play()
        }
    }

    private fun danStartBackgroundKeys(keys: PopupManager) {
        danStopBackgroundKeys()
        danBackgroundKeys = keys
        keys.danListenInBackground()
        ProcessLifecycleOwner.get().lifecycle.addObserver(danBackgroundKeysObserver)
        danPostBar()
    }

    /** "fundal" s-a terminat, oricum (film nou, oprire, ecran intreg, PIP revenit) - chemat si de PlaylistManager. */
    fun danStopBackgroundKeys() {
        danReturnWithPip = false
        danBringOnPlay = false
        danRemoveBar()
        val keys = danBackgroundKeys ?: return
        danBackgroundKeys = null
        ProcessLifecycleOwner.get().lifecycle.removeObserver(danBackgroundKeysObserver)
        keys.danStopListeningInBackground()
    }

    @MainThread
    fun danRestoreFromBackground() { if (!danNoPipOutside()) danBringPopupBack(true) }

    /** Dan (2026-12-31): inapoi in program dupa "Iesire extern in fundal" -> PIP-ul revine, la locul ecranului din fata. Film pus pe
     *  pauza cat erai afara: revine cand porneste iar (Event.Playing). */
    @MainThread
    fun danReturnFromBackground() { if (danReturnWithPip && danPageTakesPip) danBringPopupBack(false) }

    private fun danBringPopupBack(outside: Boolean) {
        if (isPlayingPopup || !playlistManager.danPipMinimized || !hasMedia() || !isPlaying || isVideoPlaying) return
        if (!org.videolan.vlc.util.Permissions.canDrawOverlays(this)) return
        val film = currentMediaWrapper?.type == MediaWrapper.TYPE_VIDEO || canSwitchToVideo()
        playlistManager.danEndMinimized()   // opreste si ascultarea tastelor
        if (outside) rememberPopupAnchor(PopupLayout.ANCHOR_BOTTOM_RIGHT, 0)
        showPopupOverCurrent()
        if (outside) popupManager?.danLeaveToCorner()
        if (!film) popupManager?.updateAudioCover()
        onNewPlayback()
    }

    @MainThread
    fun removePopup() {
        ProcessLifecycleOwner.get().lifecycle.removeObserver(popupBackgroundObserver)
        popupManager?.removePopup()
        popupManager = null
    }

    // Dan - Obiectiv PIP nativ VLC, punctul 4 (fix v2): dublu-BACK (BaseTvActivity) cere aici
    // deschiderea meniului REAL de pe fereastra proprie (butoane, nu dialog pe ecranul din
    // spate) - vezi PopupManager.showMenu()/PopupLayout.setMenuActive().
    @MainThread
    fun showPopupMenu() {
        popupManager?.showMenu()
    }

    /** Dan (2026-12-20): PIP ascuns (complet transparent, filmul merge cu sunet) cat esti in "Fluxuri" / "Adaugare server". */
    var danPopupHiddenForMenu = false
        private set

    @MainThread
    fun setPopupHiddenForMenu(hidden: Boolean) {
        if (!hidden && !danPopupHiddenForMenu) return
        danPopupHiddenForMenu = hidden
        popupManager?.danSetMenuHidden(hidden)
    }

    @MainThread
    fun closePopup() {
        popupManager?.close()
    }

    /** Dan (2026-12-31): TV / box, se reda "in spate": fereastra PIP, "fundal" (cu sau fara bara) sau orice sunet cu programul iesit din
     *  fata. Ecranul intreg si playerul audio deschis nu intra aici. */
    fun danPlaysBehind(): Boolean = AndroidDevices.isTv && (isPlayingPopup || hasMedia() && !isVideoPlaying
            && (playlistManager.danPipMinimized || !ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)))

    /** Dan (2026-12-31): alt video / alta muzica a pornit in sistem sau televizorul a trecut pe alta intrare -> redarea din spate se
     *  INCHIDE, ca la X (pozitia salvata), nu ramane pe pauza. */
    @MainThread
    fun danCloseBehind() {
        val keys = danBackgroundKeys
        if (isPlayingPopup) closePopup()
        else if (keys != null) keys.danBarStop()
        else stop()
    }

    /** Dan (2026-12-12): filmul din fereastra PIP pe ecran intreg (ca butonul de extindere). */
    fun danExpandPopup() {
        popupManager?.danExpand()
    }

    // Dan - fereastra proprie se ascunde animat cand focusul D-pad de pe ecranul din spate se
    // apropie de zona ei (BaseTvActivity.OnGlobalFocusChangeListener).
    @MainThread
    fun setPopupHiddenForFocus(hidden: Boolean) {
        popupManager?.setHiddenForFocus(hidden)
    }

    @MainThread
    fun getPopupScreenRect() = popupManager?.getScreenRect()

    // Dan (2026-09-20): DE UNDE a pornit playerul, retinut in MOMENTUL ACTIUNII (ex. extinderea
    // ferestrei PIP), nu cand se creeaza playerul. Motivul: cand task-ul aplicatiei vine in
    // fata, ecranul care era deasupra (de obicei Home) se reia pentru o fractiune de secunda
    // INAINTE ca playerul sa apuce sa porneasca - deci orice verificare facuta in player vede
    // gresit "am venit din aplicatie". Se consuma o singura data, de player.
    @Volatile
    private var pendingPlayerOriginOutside: Boolean? = null

    @MainThread
    fun markPlayerOrigin(outsideApp: Boolean) {
        pendingPlayerOriginOutside = outsideApp
    }

    fun consumePlayerOrigin(): Boolean? {
        val value = pendingPlayerOriginOutside
        pendingPlayerOriginOutside = null
        return value
    }

    /**
     * Dan (2026-09-20): pozitia ferestrei PIP proprii, in functie de ecranul aflat in fata
     * (apelat din BaseTvActivity.onResume si la trecerea aplicatiei in fundal).
     * [mode] = PopupLayout.ANCHOR_* ; [topPx] = marginea de sus a selectiei cardului central din
     * History (calculata de apelant, care are resursele randului).
     * Pe telefon/tableta se aplica doar prima data - vezi PopupLayout.setAnchor().
     */
    /** Dan (2026-12-29): iesire din program - PIP-ul se stinge odata cu interfata (vezi PopupLayout.danLeaving). Android
     *  anunta la fel si cand programul isi porneste singur un ecran (danOwnLaunchAt) -> nu conteaza. */
    @MainThread
    fun danPopupLeaving() {
        if (!isPlayingPopup || danNoPipOutside()) return
        if (android.os.SystemClock.uptimeMillis() - danOwnLaunchAt < 1500L) return
        (popupManager?.danRoot() as? org.videolan.vlc.gui.view.PopupLayout)?.danLeaving(DAN_LEAVE_DELAY_MS)
    }

    /** Un ecran al nostru a aparut: nu era iesire. */
    @MainThread
    fun danPopupStaying() {
        (popupManager?.danRoot() as? org.videolan.vlc.gui.view.PopupLayout)?.danCancelLeaving()
    }

    /** Dan (2026-11-29): pagina noua in fata - fereastra PIP sare direct la locul ei (vezi PopupLayout.danPageEntered). */
    @MainThread
    fun danPopupPageEntered() {
        (popupManager?.danRoot() as? org.videolan.vlc.gui.view.PopupLayout)?.danPageEntered()
    }

    @MainThread
    fun setPopupAnchor(mode: Int, topPx: Int, leftPx: Int = 0, bottomEdgePx: Int = 0) {
        // Dan (2026-09-20, fix): se retine MEREU, chiar daca fereastra nu exista inca - altfel,
        // cand PIP-ul e deschis dintr-un ecran deja in prim-plan (ex. direct din Playlist),
        // onResume-ul acelui ecran rulase INAINTE sa existe fereastra, deci nimeni nu-i mai dadea
        // pozitia si ramanea la valoarea implicita (confirmat in log: fereastra la 1440,614 in loc
        // de coltul dreapta-jos). Valorile retinute se aplica la crearea ferestrei (showPopup).
        lastAnchorMode = mode
        lastAnchorTopPx = topPx
        lastAnchorLeftPx = leftPx
        lastAnchorBottomEdgePx = bottomEdgePx
        popupManager?.setAnchor(mode, topPx, leftPx, bottomEdgePx)
    }

    // Dan (2026-09-20) - ultima pozitie/cutie ceruta de un ecran; vezi setPopupAnchor().
    // Dan (2026-11-28): mutate in companion (vezi rememberPopupAnchor) - se retin si inainte sa existe serviciul.

    /**
     * Dan (2026-09-20): marimea imaginii din fereastra PIP - pe TV exact cat un card din History,
     * ca fereastra sa il poata acoperi. Ignorata pe telefon/tableta (vezi PopupLayout).
     */
    @MainThread
    fun setPopupVideoArea(widthPx: Int, heightPx: Int) {
        lastBoxWidthPx = widthPx
        lastBoxHeightPx = heightPx
        popupManager?.setVideoAreaSize(widthPx, heightPx)
    }

    @MainThread
    private fun showPopup() {
        if (popupManager == null) popupManager = PopupManager(this)
        popupManager!!.showPopup()
        // Dan (2026-09-20, fix definitiv): fereastra tocmai a aparut - o pozitioneaza ECRANUL
        // CARE E ACUM IN FATA, intrebat direct. Valoarea retinuta nu e de ajuns: ea putea ramane
        // de la un ecran anterior daca ecranul curent intrase in prim-plan mai demult (confirmat
        // pe device: Home deschis de mai mult timp, fereastra pornita din History primea pozitia
        // de Playlist). Valorile retinute raman doar ca rezerva.
        val current = AppContextProvider.currentActivity as? PopupAnchorProvider
        if (current != null) current.applyPopupAnchor()
        else {
            if (lastBoxWidthPx > 0 && lastBoxHeightPx > 0) popupManager?.setVideoAreaSize(lastBoxWidthPx, lastBoxHeightPx)
            popupManager?.setAnchor(lastAnchorMode, lastAnchorTopPx, lastAnchorLeftPx, lastAnchorBottomEdgePx)
        }
        hideNotification(true)
        // Dan (2026-09-20): cand aplicatia iese in fundal (butonul Home), fereastra merge in
        // coltul dreapta-jos. ProcessLifecycleOwner reactioneaza DOAR la iesirea reala din
        // aplicatie, nu si la trecerea de la un ecran al nostru la altul (unde onStop-ul
        // ecranului vechi ar sosi dupa onResume-ul celui nou si ar suprascrie pozitia corecta).
        // Observatorul traieste cat timp exista fereastra - scos in removePopup().
        ProcessLifecycleOwner.get().lifecycle.addObserver(popupBackgroundObserver)
    }

    /* Dan (2026-12-25): iesire din program (HOME, alta aplicatie, screensaver) cu fereastra PIP deschisa si bifa "PIP in afara
     * playerului" scoasa -> inchisa ca la X (pozitia salvata). Filmul deschis DIN ALTA aplicatie (DNO) ramane in PIP: acolo
     * PIP-ul se cere din meniul playerului, actiune voluntara. false = nimic de facut (bifa pusa = ca inainte). */
    @MainThread
    fun danClosePopupOutside(): Boolean {
        if (!isPlayingPopup || !danNoPipOutside()) return false
        if (currentMediaWrapper?.let { it.hasFlag(MediaWrapper.MEDIA_DIRECT_NETWORK_OPEN)
                || it.hasFlag(MediaWrapper.MEDIA_EXTERNAL_FALLBACK_OPEN) } == true) return false
        android.os.Handler(android.os.Looper.getMainLooper()).post { if (isPlayingPopup) closePopup() }
        return true
    }

    /** true = TV / box, PIP-ul propriu si bifa "PIP in afara playerului" scoasa */
    fun danNoPipOutside(): Boolean = AndroidDevices.isTv && settings.getBoolean(org.videolan.tools.POPUP_FORCE_LEGACY, true)
            && !settings.getBoolean(org.videolan.tools.KEY_DAN_PIP_OUTSIDE, true)

    /** Dan (2026-12-31): bifa "Iesire extern in fundal" (TV / box, PIP-ul propriu, "PIP in afara playerului" pornit).
     *  Filmul deschis DIN ALTA aplicatie nu intra aici: acolo PIP-ul se cere din meniul playerului. */
    fun danExitToBackground(): Boolean = settings.getBoolean(org.videolan.tools.KEY_DAN_PIP_EXIT_BACKGROUND, false) && danFundalWithKeys()

    /** Dan (2026-12-31): filmul trecut in fundal poate avea bara si tasta din "Control PIP extern" (si modul "Fundal"). */
    fun danFundalWithKeys(): Boolean = AndroidDevices.isTv && settings.getBoolean(org.videolan.tools.POPUP_FORCE_LEGACY, true)
            && settings.getBoolean(org.videolan.tools.KEY_DAN_PIP_OUTSIDE, true)
            && currentMediaWrapper?.let { it.hasFlag(MediaWrapper.MEDIA_DIRECT_NETWORK_OPEN)
                    || it.hasFlag(MediaWrapper.MEDIA_EXTERNAL_FALLBACK_OPEN) } == false

    // Dan (2026-09-20) - vezi showPopup()
    private val popupBackgroundObserver = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_STOP && danExitToBackground())   // Dan (2026-12-31)
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                if (!isPlayingPopup || ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@post
                popupManager?.hideMenu()
                danMinimizePopup()
                danReturnWithPip = danBackgroundKeys != null
            }
        else if (event == Lifecycle.Event.ON_STOP && !danClosePopupOutside()) {
            rememberPopupAnchor(PopupLayout.ANCHOR_BOTTOM_RIGHT, 0)
            if (!AndroidDevices.isTv) setPopupHiddenForMenu(false)   // Dan (2026-12-29): in afara programului se vede mereu
            popupManager?.danLeaveToCorner()   // Dan (2026-12-26): dintr-o data, fara alunecare
        }
        // Dan (2026-12-25): mesajul de sub PIP - "apasa HOME" doar in afara playerului (dupa ce starea s-a schimbat)
        if (event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_START)
            android.os.Handler(android.os.Looper.getMainLooper()).post { popupManager?.danForegroundChanged() }
    }

    // Dan - Obiectiv PIP nativ VLC, punctul 1: deschidere directa in fereastra proprie, fara
    // media deja incarcata (spre deosebire de switchToPopup(), care presupune un playIndex()
    // deja in curs si apeleaza showWithoutParse() inainte). Flagul explicit pe instanta
    // PopupManager (setat inainte de showPopup()) e citit in onSurfacesCreated() - hasMedia() nu
    // poate distinge "lista populata" de "media chiar incarcata pe player", vezi comentariul de
    // acolo pentru cauza exacta a bug-ului demonstrat pe device.
    @MainThread
    /* Dan (2026-12-13): antetul video folosit de film (anuntat de motor) tinut minte: in memoria sesiunii mereu, in
     * biblioteca doar in afara Incognito / Incognito DNO. Vezi DanVideoHdrMemory / es_out.c. */
    private fun danRememberVideoHdr() {
        val mw = currentMediaWrapper ?: return
        if (mw.type != MediaWrapper.TYPE_VIDEO) return
        val mp = mediaplayer
        launch(Dispatchers.IO) {
            delay(2000)
            if (currentMediaWrapper?.uri != mw.uri) return@launch
            val hdr = try { if (mp.isReleased) null else mp.danGetVideoHdr() } catch (e: Throwable) { null } ?: return@launch
            val sp = Settings.getInstance(this@PlaybackService)
            val private = Settings.incognitoMode ||
                    (mw.hasFlag(MediaWrapper.MEDIA_DIRECT_NETWORK_OPEN) && sp.getBoolean(org.videolan.tools.KEY_INCOGNITO_DNO, false))
            org.videolan.resources.util.DanVideoHdrMemory.remember(mw, hdr, savedOnDisk = !private)
        }
    }

    fun showPopupDirect() {
        if (popupManager == null) popupManager = PopupManager(this)
        popupManager!!.startPlaybackOnSurfaceReady = true
        showPopup()
    }

    /**
     * Dan (2026-09-27): fereastra peste o redare care a pornit DEJA.
     *
     * Ca showPopupDirect(), dar fara startPlaybackOnSurfaceReady: la o piesa audio redarea
     * porneste pe loc in playIndex(), deci fereastra doar se ataseaza peste ea - o repornire ar
     * taia sunetul si ar relua piesa de la zero.
     */
    @MainThread
    fun showPopupOverCurrent() {
        if (popupManager == null) popupManager = PopupManager(this)
        showPopup()
    }

    /**
     * Dan (2026-11-20): audio din fereastra PIP pe ecran intreg - ca la video: fereastra se
     * INCHIDE cand se deschide playerul audio si se REDESCHIDE la iesirea din el (BACK, Home).
     * Se redeschide doar daca playerul audio a fost deschis din fereastra (marcajul de mai jos).
     */
    private var popupClosedForAudioPlayer = false

    /**
     * Dan (2026-11-20): playerul audio pe tot ecranul e vizibil (setat de el in onStart/onStop).
     * Fereastra PIP nu se deschide automat peste un ecran intreg - nici peste playerul audio
     * (playIndex, schimbarea piesei), la fel cum nu se deschide peste playerul video.
     */
    @Volatile
    var fullscreenAudioPlayerVisible = false

    /**
     * Dan (2026-11-21): fereastra PIP peste o piesa audio care merge deja, cu poza ei (Event.Playing
     * poate sa fi trecut). Doar daca suprafata video e libera (niciun ecran nu o mai tine).
     */
    @MainThread
    fun showAudioPopupOverCurrent() {
        if (isPlayingPopup || !hasMedia() || isVideoPlaying) return
        if (!org.videolan.vlc.util.Permissions.canDrawOverlays(this)) return
        showPopupOverCurrent()
        popupManager?.updateAudioCover()
    }

    /** Inainte de deschiderea playerului audio: inchide fereastra, daca e deschisa, si tine minte. */
    @MainThread
    fun closePopupForAudioPlayer() {
        if (AndroidDevices.isTv && !isPlayingPopup && playlistManager.danPipMinimized)
            playlistManager.danEndMinimized()   // Dan (2026-12-30): piesa audio din "fundal" -> la iesirea din playerul audio revine PIP-ul
        else {
            if (!isPlayingPopup) return
            removePopup()
        }
        popupClosedForAudioPlayer = true
        // Home de pe telecomanda: semnalul de iesire REALA a aplicatiei in fundal (acelasi ca la
        // fereastra, popupBackgroundObserver) - nu si deschiderea unui alt ecran al aplicatiei.
        ProcessLifecycleOwner.get().lifecycle.addObserver(audioPlayerBackgroundObserver)
    }

    private val audioPlayerBackgroundObserver = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_STOP) reopenPopupAfterAudioPlayer(leaving = true)
    }

    /**
     * La iesirea din playerul audio: redeschide fereastra peste redarea care merge deja (fara
     * repornire). Doar daca a fost inchisa pentru playerul audio, muzica merge si niciun ecran
     * nu tine suprafata video. Altfel doar sterge marcajul (ex. redarea s-a terminat).
     */
    @MainThread
    fun reopenPopupAfterAudioPlayer(leaving: Boolean = false) {
        if (!popupClosedForAudioPlayer) return
        popupClosedForAudioPlayer = false
        ProcessLifecycleOwner.get().lifecycle.removeObserver(audioPlayerBackgroundObserver)
        if (leaving && danNoPipOutside()) return   // Dan (2026-12-25): muzica merge mai departe, fara fereastra
        if (isPlayingPopup || !hasMedia() || !isPlaying || isVideoPlaying) return
        if (leaving && danExitToBackground()) {   // Dan (2026-12-31): doar sunetul, fara fereastra; tasta aleasa o aduce
            playlistManager.danMinimizePip()
            danStartBackgroundKeys(popupManager ?: PopupManager(this))
            danReturnWithPip = true
            return
        }
        if (!org.videolan.vlc.util.Permissions.canDrawOverlays(this)) return
        showPopupOverCurrent()
        // Poza piesei se pune de obicei la Event.Playing; aici piesa se reda deja, deci evenimentul
        // nu mai vine - fara apelul asta fereastra ramanea neagra.
        popupManager?.updateAudioCover()
    }

    /**
     * Append to the current existing playlist
     */

    @MainThread
    fun append(mediaList: Array<MediaWrapper>, index: Int = 0) = append(mediaList.toList(), index)

    @MainThread
    fun append(mediaList: List<MediaWrapper>, index: Int = 0) = lifecycleScope.launch(start = CoroutineStart.UNDISPATCHED) {
        playlistManager.append(mediaList, index)
        onMediaListChanged()
    }

    @MainThread
    fun append(media: MediaWrapper) = append(listOf(media))

    /**
     * Insert into the current existing playlist
     */

    @MainThread
    fun insertNext(mediaList: Array<MediaWrapper>) = insertNext(mediaList.toList())

    @MainThread
    private fun insertNext(mediaList: List<MediaWrapper>) {
        playlistManager.insertNext(mediaList)
        onMediaListChanged()
    }

    @MainThread
    fun insertNext(media: MediaWrapper) = insertNext(listOf(media))

    /**
     * Move an item inside the playlist.
     */
    @MainThread
    fun moveItem(positionStart: Int, positionEnd: Int) = playlistManager.moveItem(positionStart, positionEnd)

    @MainThread
    fun insertItem(position: Int, mw: MediaWrapper) = playlistManager.insertItem(position, mw)

    @MainThread
    fun remove(position: Int) = playlistManager.remove(position)

    @MainThread
    fun removeLocation(location: String) = playlistManager.removeLocation(location)

    @MainThread
    operator fun hasNext() = playlistManager.hasNext()

    @MainThread
    fun hasPrevious() = playlistManager.hasPrevious()

    @MainThread
    fun detectHeadset(enable: Boolean) {
        detectHeadset = enable
    }

    @MainThread
    fun setRate(rate: Float, save: Boolean) {
        playlistManager.player.setRate(rate, save)
        lifecycleScope.launch(Dispatchers.Main) {
            executeUpdate(true)
        }
    }

    @MainThread
    fun increaseRate() {
        if (rate < 4) setRate(rate + 0.2F, true)
    }

    @MainThread
    fun decreaseRate() {
        if (rate > 0.4) setRate(rate - 0.2F, true)
    }

    @MainThread
    fun resetRate() {
        setRate(1F, true)
    }

    @MainThread
    fun navigate(where: Int) = playlistManager.player.navigate(where)

    @MainThread
    fun getChapters(title: Int) = playlistManager.player.getChapters(title)

    @MainThread
    fun setVolume(volume: Int) = playlistManager.player.setVolume(volume)

    @MainThread
    @JvmOverloads
    fun seek(time: Long, length: Double = this.length.toDouble(), fromUser: Boolean = false, fast: Boolean = false) {
        if (length > 0.0) this.setTime(time, fast) else {
            setPosition((time.toFloat() / NO_LENGTH_PROGRESS_MAX.toFloat()))
            publishState(time)
        }
        // Required to update timeline when paused
        if (fromUser && isPaused) showNotification()
    }

    @MainThread
    fun updateViewpoint(yaw: Float, pitch: Float, roll: Float, fov: Float, absolute: Boolean): Boolean {
        return playlistManager.player.updateViewpoint(yaw, pitch, roll, fov, absolute)
    }

    @MainThread
    fun saveStartTime(time: Long) {
        playlistManager.savedTime = time
    }

    @MainThread
    private fun setPosition(pos: Float) = playlistManager.player.setPosition(pos)

    @MainThread
    fun setAudioTrack(index: String) = playlistManager.player.setAudioTrack(index)

    @MainThread
    fun unselectTrackType(trackType: VideoTracksDialog.TrackType) {
        playlistManager.player.unselectTrackType(trackType)
    }

    @MainThread
    fun setAudioDigitalOutputEnabled(enabled: Boolean) = playlistManager.player.setAudioDigitalOutputEnabled(enabled)

    /** Dan (2026-11-24): "Iesire audio" schimbata - se aplica imediat pe playerul curent. */
    @MainThread
    fun applyAudioOutputMode() = playlistManager.player.applyAudioOutputMode()

    @MainThread
    fun setVideoTrack(index: String) = playlistManager.player.setVideoTrack(index)

    @MainThread
    fun addSubtitleTrack(path: String, select: Boolean) = playlistManager.player.addSubtitleTrack(path, select)

    @MainThread
    fun addSubtitleTrack(uri: Uri, select: Boolean) = playlistManager.player.addSubtitleTrack(uri, select)

    @MainThread
    fun setSpuTrack(index: String) = playlistManager.setSpuTrack(index)

    @MainThread
    fun setAudioDelay(delay: Long) = playlistManager.setAudioDelay(delay)

    @MainThread
    fun setSpuDelay(delay: Long) = playlistManager.setSpuDelay(delay)

    @MainThread
    fun hasRenderer() = playlistManager.player.hasRenderer

    @MainThread
    fun setRenderer(item: RendererItem?) {
        val wasOnRenderer = hasRenderer()
        if (wasOnRenderer && !hasRenderer() && canSwitchToVideo())
            VideoPlayerActivity.startOpened(applicationContext,
                    playlistManager.getCurrentMedia()!!.uri, playlistManager.currentIndex)
        playlistManager.setRenderer(item)
        if (!wasOnRenderer && item != null) audioFocusHelper.changeAudioFocus(false)
        else if (wasOnRenderer && item == null && isPlaying) audioFocusHelper.changeAudioFocus(true)
    }

    @MainThread
    fun setEqualizer(equalizer: MediaPlayer.Equalizer?) = playlistManager.player.setEqualizer(equalizer)

    @MainThread
    fun setVideoScale(scale: Float) = playlistManager.player.setVideoScale(scale)

    @MainThread
    fun setVideoAspectRatio(aspect: String?) = playlistManager.player.setVideoAspectRatio(aspect)

    override fun onTaskTriggered(id: String, data:Bundle) {
        when (id) {
            SHOW_TOAST -> {
                var text = data.getString("text")
                val duration = data.getInt("duration")
                val isError = data.getBoolean("isError")
                if (isError) {
                    when {
                        nbErrors > 2 && System.currentTimeMillis() - lastErrorTime < 500 -> return
                        nbErrors >= 2 -> text = getString(R.string.playback_multiple_errors)
                    }
                    currentToast?.cancel()
                    nbErrors++
                    lastErrorTime = System.currentTimeMillis()
                }
                currentToast = Toast.makeText(applicationContext, text, duration)
                currentToast?.show()
            }
            UPDATE_META -> updateMetadata()
            END_MEDIASESSION -> if (::mediaSession.isInitialized) mediaSession.isActive = false
        }
    }

    override val lifecycle: Lifecycle
        get() = dispatcher.lifecycle

    /*
     * Browsing
     */

    override fun onGetRoot(clientPackageName: String, clientUid: Int, rootHints: Bundle?): BrowserRoot? {
        val ctx = this@PlaybackService
        AccessControl.logCaller(clientUid, clientPackageName)
        if (!Permissions.canReadStorage(ctx)) {
            Log.w(TAG, "Returning null MediaBrowserService root. READ_EXTERNAL_STORAGE permission not granted.")
            return null
        }
        return when {
            rootHints?.containsKey(BrowserRoot.EXTRA_SUGGESTED) == true -> BrowserRoot(MediaSessionBrowser.ID_SUGGESTED, null)
            else -> {
                val rootId = when (clientPackageName) {
                    QUICK_SEARCH_BOX_APP_PKG -> MediaSessionBrowser.ID_SUGGESTED
                    else -> MediaSessionBrowser.ID_ROOT
                }
                val extras = MediaSessionBrowser.getContentStyle().apply {
                    putBoolean(BrowserRoot.EXTRA_SUGGESTED, true)
                    putBoolean(MediaConstants.BROWSER_SERVICE_EXTRAS_KEY_SEARCH_SUPPORTED, true)
                }
                BrowserRoot(rootId, extras)
            }
        }
    }

    override fun onLoadChildren(parentId: String, result: Result<List<MediaBrowserCompat.MediaItem>>) {
        result.detach()
        val rootHints = browserRootHints
        val reload = parentId == MediaSessionBrowser.ID_LAST_ADDED && parentId != lastParentId
        lastParentId = parentId
        lifecycleScope.launch(start = CoroutineStart.UNDISPATCHED) {
            awaitMedialibraryStarted()
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    result.sendResult(MediaSessionBrowser.browse(applicationContext, parentId, isShuffling, rootHints))
                    if (reload && !medialibrary.isWorking) applicationContext.reloadLibrary()
                } catch (e: RuntimeException) {
                    Log.e(TAG, "Failed to load children for $parentId", e)
                }
            }
        }
    }

    override fun onSearch(query: String, extras: Bundle?, result: Result<List<MediaBrowserCompat.MediaItem>>) {
        result.detach()
        val rootHints = browserRootHints
        lifecycleScope.launch(start = CoroutineStart.UNDISPATCHED) {
            awaitMedialibraryStarted()
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    result.sendResult(MediaSessionBrowser.search(applicationContext, query, rootHints))
                } catch (e: RuntimeException) {
                    Log.e(TAG, "Failed to search for $query", e)
                }
            }
        }
    }

    /**
     * Start the loop that checks for the sleep timer consumption
     */
    private fun startSleepTimerJob() {
        stopSleepTimerJob()
        sleepTimerJob = launch {
            while (isActive) {
                playerSleepTime.value?.let {
                    val timerExpired = System.currentTimeMillis() > it.timeInMillis
                    val shouldStop = if (waitForMediaEnd) timerExpired && mediaEndReached else timerExpired
                    if (shouldStop) {
                        withContext(Dispatchers.Main) { if (isPlaying) stop() else setSleepTimer(null) }
                    }
                }
                if (mediaEndReached) mediaEndReached = false
                delay(1000)
            }
        }
    }

    private fun stopSleepTimerJob() {
        if (BuildConfig.DEBUG) Log.d("SleepTimer", "stopSleepTimerJob")
        sleepTimerJob?.cancel()
        sleepTimerJob = null
    }

    /**
     * Change the sleep timer time
     * @param time a [Calendar] object for the new sleep timer time. Set to null to cancel the sleep timer
     */
    fun setSleepTimer(time: Calendar?) {
        if (time != null && time.timeInMillis < System.currentTimeMillis()) return
        playerSleepTime.value = time
        if (time == null) stopSleepTimerJob() else startSleepTimerJob()
    }

    companion object {
        /** Dan (2026-12-29): telefon/tableta - ecranul din fata ascunde PIP-ul (pus de BaseTvActivity.onResume; pe TV mereu false) */
        var danTouchPageHidesPip = false
        /** Dan (2026-12-29): notificarea de redare pe telefon/tableta -> filmul revine cu imagine (StartActivity) */
        const val DAN_ACTION_RESUME_FILM = "dan.resume.film"
        /** Dan (2026-12-29): de la HOME pana se stinge PIP-ul - cat dispare interfata (vezi PopupLayout.danLeaving) */
        private const val DAN_LEAVE_DELAY_MS = 450L
        /** Ultima pornire a unui ecran al programului (uptimeMillis) */
        @Volatile var danOwnLaunchAt = 0L
        /** Dan (2026-12-31): in fata e un ecran TV al nostru pe care sta PIP-ul (pus de BaseTvActivity) */
        @Volatile var danPageTakesPip = false
        /** Dan (2026-11-21): boxul TV a intrat in standby - ecranele TV se inchid (BaseTvActivity). */
        const val ACTION_DAN_CLOSE_APP = "org.videolan.vlc.DAN_CLOSE_APP"
        val serviceFlow = MutableStateFlow<PlaybackService?>(null)
        val instance: PlaybackService?
            get() = serviceFlow.value

        /* Dan (2026-11-28): pozitia/cutia ferestrei PIP ceruta de ecranul din fata. Statice: la primul film
         * dupa pornirea playerului, Home isi da pozitia INAINTE sa existe serviciul; inainte se pierdea, iar
         * fereastra aparea intai in coltul dreapta-jos (pozitia implicita) si abia apoi se muta peste card. */
        private var lastAnchorMode = PopupLayout.ANCHOR_BOTTOM_RIGHT
        private var lastAnchorTopPx = 0
        private var lastAnchorLeftPx = 0
        private var lastAnchorBottomEdgePx = 0
        private var lastBoxWidthPx = 0
        private var lastBoxHeightPx = 0

        /** Retine pozitia ferestrei PIP cand serviciul inca nu exista (o aplica la crearea ferestrei). */
        @MainThread
        fun rememberPopupAnchor(mode: Int, topPx: Int, leftPx: Int = 0, bottomEdgePx: Int = 0) {
            lastAnchorMode = mode
            lastAnchorTopPx = topPx
            lastAnchorLeftPx = leftPx
            lastAnchorBottomEdgePx = bottomEdgePx
        }

        /** Retine cutia imaginii ferestrei PIP cand serviciul inca nu exista. */
        @MainThread
        fun rememberPopupVideoArea(widthPx: Int, heightPx: Int) {
            lastBoxWidthPx = widthPx
            lastBoxHeightPx = heightPx
        }

        val renderer = RendererLiveData()
        val restartPlayer = LiveEvent<Boolean>()
        val headSetDetection = LiveEvent<Boolean>()
        val equalizer = LiveEvent<MediaPlayer.Equalizer?>()
        val waitConfirmation = LiveEvent<String?>()
        val lastError = LiveEvent<String?>()

        private const val SHOW_TOAST = "show_toast"
        private const val END_MEDIASESSION = "end_mediasession"
        private const val UPDATE_META = "update_meta"

        val playerSleepTime by lazy(LazyThreadSafetyMode.NONE) { MutableLiveData<Calendar?>().apply { value = null } }

        fun start(context: Context) {
            if (instance != null) return
            val serviceIntent = Intent(context, PlaybackService::class.java)
            context.launchForeground(serviceIntent)
        }

        fun loadLastAudio(context: Context, playOnly: Boolean = false) {
            val i = Intent(ACTION_REMOTE_LAST_PLAYLIST, null, context, PlaybackService::class.java).apply {
                if (playOnly) putExtra(EXTRA_PLAY_ONLY, true)
            }
            context.launchForeground(i)
        }

        fun hasRenderer() = renderer.value != null

        fun updateState() {
            instance?.let {
                it.cbActor.trySend(UpdateState)
            }
        }
    }

    fun getTime(realTime: Long): Int {
        playlistManager.abRepeat.value?.let {
            if (it.start != -1L && it.stop != -1L) return when {
                playlistManager.abRepeatOn.value!! -> {
                    val start = it.start
                    val end = it.stop
                    when {
                        start != -1L && realTime < start -> {
                            start.toInt()
                        }
                        end != -1L && realTime > it.stop -> {
                            end.toInt()
                        }
                        else -> realTime.toInt()
                    }
                }
                else -> realTime.toInt()
            }
        }

        return if (length == 0L) position.toInt() else realTime.toInt()
    }

    fun isCarMode(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            carConnection.type.value?.let { it > CarConnection.CONNECTION_TYPE_NOT_CONNECTED } == true
        } else {
            (getSystemService(UI_MODE_SERVICE) as UiModeManager).currentModeType == Configuration.UI_MODE_TYPE_CAR
        }
    }
}

// Actor actions sealed classes
private sealed class CbAction

private object CbUpdate : CbAction()
private class CbMediaEvent(val event: IMedia.Event) : CbAction()
private class CbMediaPlayerEvent(val event: MediaPlayer.Event) : CbAction()
private class CbAdd(val cb: PlaybackService.Callback) : CbAction()
private class CbRemove(val cb: PlaybackService.Callback) : CbAction()
private object ShowNotification : CbAction()
private class HideNotification(val remove: Boolean) : CbAction()
private object UpdateMeta : CbAction()
private object UpdateState : CbAction()

fun PlaybackService.manageAbRepeatStep(abRepeatReset: View, abRepeatStop: View, abRepeatContainer: View, abRepeatAddMarker: TextView) {
    when {
        playlistManager.abRepeatOn.value != true -> {
            abRepeatReset.visibility = View.GONE
            abRepeatStop.visibility = View.GONE
            abRepeatContainer.visibility = View.GONE
        }
        playlistManager.abRepeat.value?.start != -1L && playlistManager.abRepeat.value?.stop != -1L -> {
            abRepeatReset.visibility = View.VISIBLE
            abRepeatStop.visibility = View.VISIBLE
            abRepeatContainer.visibility = View.GONE
        }
        playlistManager.abRepeat.value?.start == -1L && playlistManager.abRepeat.value?.stop == -1L -> {
            abRepeatContainer.visibility = View.VISIBLE
            abRepeatAddMarker.text = getString(R.string.abrepeat_add_first_marker)
            abRepeatReset.visibility = View.GONE
            abRepeatStop.visibility = View.GONE
        }
        playlistManager.abRepeat.value?.start == -1L || playlistManager.abRepeat.value?.stop == -1L -> {
            abRepeatAddMarker.text = getString(R.string.abrepeat_add_second_marker)
            abRepeatContainer.visibility = View.VISIBLE
            abRepeatReset.visibility = View.GONE
            abRepeatStop.visibility = View.GONE
        }
    }
}

