/*****************************************************************************
 * VideoPlayerActivity.java
 *
 * Copyright © 2011-2017 VLC authors and VideoLAN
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

package org.videolan.vlc.gui.video

import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.app.Activity
import android.app.KeyguardManager
import android.app.PictureInPictureParams
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothHeadset
import android.content.BroadcastReceiver
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.support.v4.media.session.PlaybackStateCompat
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Parcelable
import android.os.PowerManager
import android.text.Editable
import android.text.TextWatcher
import android.util.DisplayMetrics
import android.util.Log
import android.util.Rational
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.Surface
import android.view.SurfaceView
import android.view.View
import android.view.View.OnClickListener
import android.view.View.OnLongClickListener
import android.view.WindowManager
import android.view.animation.Animation
import android.view.animation.AnimationSet
import android.view.animation.DecelerateInterpolator
import android.view.animation.RotateAnimation
import android.view.inputmethod.BaseInputConnection
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.SeekBar.OnSeekBarChangeListener
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.appcompat.app.BaseContextWrappingDelegate
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintSet
import androidx.constraintlayout.widget.Guideline
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.content.getSystemService
import androidx.core.net.toFile
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.databinding.BindingAdapter
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import androidx.vectordrawable.graphics.drawable.AnimatedVectorDrawableCompat
import org.videolan.tools.KEY_HARDWARE_ACCELERATION
import org.videolan.tools.KEY_VIDEO_CONFIRM_RESUME
import org.videolan.tools.Settings
import org.videolan.tools.isAppStarted
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import kotlinx.coroutines.delay
import androidx.window.layout.WindowLayoutInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.videolan.libvlc.Dialog
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.util.AndroidUtil
import org.videolan.libvlc.util.DisplayManager
import org.videolan.libvlc.util.VLCVideoLayout
import org.videolan.medialibrary.MLServiceLocator
import org.videolan.medialibrary.Tools
import org.videolan.medialibrary.interfaces.Medialibrary
import org.videolan.medialibrary.interfaces.media.Bookmark
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.medialibrary.media.MediaLibraryItem
import org.videolan.resources.AndroidDevices
import org.videolan.resources.AppContextProvider
import org.videolan.resources.EXIT_PLAYER
import org.videolan.resources.PLAYLIST_TYPE_ALL
import org.videolan.resources.PLAY_DISABLE_HARDWARE
import org.videolan.resources.PLAY_EXTRA_FROM_START
import org.videolan.resources.PLAY_EXTRA_ITEM_LOCATION
import org.videolan.resources.PLAY_EXTRA_ITEM_TITLE
import org.videolan.resources.PLAY_EXTRA_OPENED_POSITION
import org.videolan.resources.PLAY_EXTRA_START_TIME
import org.videolan.resources.PLAY_EXTRA_SUBTITLES_LOCATION
import org.videolan.resources.PLAY_FROM_SERVICE
import org.videolan.resources.PLAY_FROM_VIDEOGRID
import org.videolan.resources.TV_AUDIOPLAYER_ACTIVITY
import org.videolan.resources.buildPkgString
import org.videolan.resources.util.parcelable
import org.videolan.resources.util.parcelableList
import org.videolan.tools.BRIGHTNESS_VALUE
import org.videolan.tools.DISPLAY_UNDER_NOTCH
import org.videolan.tools.ENABLE_BRIGHTNESS_GESTURE
import org.videolan.tools.ENABLE_DOUBLE_TAP_PLAY
import org.videolan.tools.ENABLE_DOUBLE_TAP_SEEK
import org.videolan.tools.ENABLE_FASTPLAY
import org.videolan.tools.ENABLE_SCALE_GESTURE
import org.videolan.tools.ENABLE_SEEK_BUTTONS
import org.videolan.tools.ENABLE_SWIPE_SEEK
import org.videolan.tools.ENABLE_VOLUME_GESTURE
import org.videolan.tools.KEY_AUDIO_BOOST
import org.videolan.tools.KEY_AUDIO_PREFERRED_LANGUAGE
import org.videolan.tools.KEY_CHROMA
import org.videolan.tools.KEY_DEBLOCKING
import org.videolan.tools.KEY_ENABLE_CLONE_MODE
import org.videolan.tools.KEY_HW_IMAGE_BRIGHTNESS
import org.videolan.tools.KEY_HW_IMAGE_CONTRAST
import org.videolan.tools.KEY_HW_IMAGE_ENGINE
import org.videolan.tools.KEY_HW_IMAGE_GAMMA
import org.videolan.tools.KEY_HW_IMAGE_HUE
import org.videolan.tools.KEY_HW_IMAGE_SATURATION
import org.videolan.tools.KEY_HW_IMAGE_SHARPEN
import org.videolan.tools.KEY_HW_SHARPEN_ALGO
import org.videolan.tools.KEY_HW_VIDEO_FILTER_SHARPEN
import org.videolan.tools.KEY_IMAGE_ADJUST_BRIGHTNESS
import org.videolan.tools.KEY_IMAGE_ADJUST_CONTRAST
import org.videolan.tools.KEY_IMAGE_ADJUST_GAMMA
import org.videolan.tools.KEY_IMAGE_ADJUST_HUE
import org.videolan.tools.KEY_IMAGE_ADJUST_SATURATION
import org.videolan.tools.KEY_IMAGE_SHARPEN_SIGMA
import org.videolan.tools.KEY_SHARPEN_ALGO
import org.videolan.tools.KEY_SUBTITLE_PREFERRED_LANGUAGE
import org.videolan.tools.KEY_SWSCALE_MODE
import org.videolan.tools.KEY_VIDEO_APP_SWITCH
import org.videolan.tools.KEY_VIDEO_CONFIRM_RESUME
import org.videolan.tools.KEY_VIDEO_FILTER_ADJUST
import org.videolan.tools.KEY_VIDEO_FILTER_GRADFUN
import org.videolan.tools.KEY_VIDEO_FILTER_POSTPROC
import org.videolan.tools.KEY_VIDEO_FILTER_SHARPEN
import org.videolan.tools.KEY_VIDEO_MATCH_FRAME_RATE
import org.videolan.tools.LAST_LOCK_ORIENTATION
import org.videolan.tools.LOCK_USE_SENSOR
import org.videolan.tools.POPUP_FORCE_LEGACY
import org.videolan.tools.PREF_TIPS_SHOWN
import org.videolan.tools.SAVE_BRIGHTNESS
import org.videolan.tools.SCREENSHOT_MODE
import org.videolan.tools.SCREEN_ORIENTATION
import org.videolan.tools.VIDEO_PAUSED
import org.videolan.tools.VIDEO_RATIO
import org.videolan.tools.VIDEO_RESUME_TIME
import org.videolan.tools.VIDEO_RESUME_URI
import org.videolan.tools.VIDEO_TRANSITION_SHOW
import org.videolan.tools.dp
import org.videolan.tools.getContextWithLocale
import org.videolan.tools.isStarted
import org.videolan.tools.isVisible
import org.videolan.tools.putSingle
import org.videolan.tools.setGone
import org.videolan.tools.setInvisible
import org.videolan.tools.setVisible
import org.videolan.vlc.BuildConfig
import org.videolan.vlc.PlaybackService
import org.videolan.vlc.R
import org.videolan.vlc.VlcMigrationHelper
import org.videolan.vlc.getAllTracks
import org.videolan.vlc.getSelectedVideoTrack
import org.videolan.vlc.gui.DialogActivity
import org.videolan.vlc.gui.HeaderMediaListActivity
import org.videolan.vlc.gui.HeaderMediaListActivity.Companion.ARTIST_FROM_ALBUM
import org.videolan.vlc.gui.SecondaryActivity
import org.videolan.vlc.gui.audio.AudioBrowserFragment
import org.videolan.vlc.gui.audio.PlaylistAdapter
import org.videolan.vlc.gui.browser.EXTRA_MRL
import org.videolan.vlc.gui.dialogs.CONFIRM_BOOKMARK_RENAME_DIALOG_RESULT
import org.videolan.vlc.gui.dialogs.CtxActionReceiver
import org.videolan.vlc.gui.dialogs.EqualizerFragmentDialog
import org.videolan.vlc.gui.dialogs.PlaybackSpeedDialog
import org.videolan.vlc.gui.dialogs.RENAME_DIALOG_MEDIA
import org.videolan.vlc.gui.dialogs.RENAME_DIALOG_NEW_NAME
import org.videolan.vlc.gui.dialogs.RenderersDialog
import org.videolan.vlc.gui.dialogs.SleepTimerDialog
import org.videolan.vlc.gui.dialogs.VLCBottomSheetDialogFragment.Companion.shouldInterceptRemote
import org.videolan.vlc.gui.dialogs.adapters.VlcTrack
import org.videolan.vlc.gui.dialogs.showContext
import org.videolan.vlc.gui.helpers.BitmapUtil
import org.videolan.vlc.gui.helpers.KeycodeListener
import org.videolan.vlc.gui.helpers.PlayerKeyListenerDelegate
import org.videolan.vlc.gui.helpers.PlayerOptionsDelegate
import org.videolan.vlc.gui.helpers.UiTools
import org.videolan.resources.VLCInstance
import org.videolan.vlc.gui.helpers.UiTools.addToPlaylist
import org.videolan.vlc.gui.helpers.UiTools.showPinIfNeeded
import org.videolan.vlc.gui.helpers.hf.StoragePermissionsDelegate
import org.videolan.vlc.interfaces.IPlaybackSettingsController
import org.videolan.vlc.media.NO_LENGTH_PROGRESS_MAX
import org.videolan.vlc.media.PlaylistManager
import org.videolan.vlc.media.ResumeStatus
import org.videolan.vlc.media.WaitConfirmation
import org.videolan.vlc.repository.ExternalSubRepository
import org.videolan.vlc.repository.SlaveRepository
import org.videolan.vlc.util.ContextOption
import org.videolan.vlc.util.ContextOption.CTX_ADD_TO_PLAYLIST
import org.videolan.vlc.util.ContextOption.CTX_FAV_ADD
import org.videolan.vlc.util.ContextOption.CTX_FAV_REMOVE
import org.videolan.vlc.util.ContextOption.CTX_GO_TO_ALBUM
import org.videolan.vlc.util.ContextOption.CTX_GO_TO_ARTIST
import org.videolan.vlc.util.ContextOption.CTX_REMOVE_FROM_PLAYLIST
import org.videolan.vlc.util.ContextOption.CTX_SHARE
import org.videolan.vlc.util.ContextOption.CTX_STOP_AFTER_THIS
import org.videolan.vlc.util.DialogDelegate
import org.videolan.vlc.util.FileUtils
import org.videolan.vlc.util.FileUtils.getUri
import org.videolan.vlc.util.FlagSet
import org.videolan.vlc.util.FrameRateManager
import org.videolan.vlc.util.IDialogManager
import org.videolan.vlc.util.LocaleUtil
import org.videolan.vlc.util.LocaleUtil.localeEquivalent
import org.videolan.vlc.util.Permissions
import org.videolan.vlc.util.Util
import org.videolan.vlc.util.hasNotch
import org.videolan.vlc.util.isTalkbackIsEnabled
import org.videolan.vlc.util.share
import org.videolan.vlc.viewmodels.BookmarkModel
import org.videolan.vlc.viewmodels.PlaylistModel
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import kotlin.math.roundToInt


open class VideoPlayerActivity : AppCompatActivity(), PlaybackService.Callback, PlaylistAdapter.IPlayer, OnClickListener, OnLongClickListener, StoragePermissionsDelegate.CustomActionController, TextWatcher, IDialogManager, KeycodeListener {

    var hasPhysicalNotch: Boolean = false
    private var subtitlesExtraPath: String? = null
    private lateinit var startedScope: CoroutineScope
    private var videoRemoteJob: Job? = null
    var service: PlaybackService? = null
    lateinit var medialibrary: Medialibrary
    var videoLayout: VLCVideoLayout? = null
    lateinit var displayManager: DisplayManager
    var rootView: View? = null
    var videoUri: Uri? = null
    var savedMediaList: ArrayList<MediaWrapper>? = null
    var savedMediaIndex: Int = 0
    private var askResume = true

    var playlistModel: PlaylistModel? = null

    lateinit var settings: SharedPreferences

    private var isDragging: Boolean = false
    var isShowing: Boolean = false
    var isShowingDialog: Boolean = false
    internal var isLoading: Boolean = false
        private set
    private var isPlaying = false
    private var loadingImageView: ImageView? = null
    var enableCloneMode: Boolean = false
    lateinit var orientationMode: PlayerOrientationMode

    private var currentAudioTrack = "-2"
    private var currentSpuTrack = "-2"

    var isLocked = false

    /* -1 is a valid track (Disable) */
    private var lastAudioTrack = "-2"
    private var lastSpuTrack = "-2"
    var lockBackButton = false
    private var wasPaused = false
    private var savedTime: Long = -1

    lateinit var windowLayoutInfo: WindowLayoutInfo
    private var currentConfirmationDialog: AlertDialog? = null
    val resumeDialogObserver: (t: WaitConfirmation?) -> Unit = {
        if (it != null)
            showConfirmResumeDialog(it)
        else
            currentConfirmationDialog?.dismiss()
    }

    /**
     * For uninterrupted switching between audio and video mode
     */
    private var switchingView: Boolean = false
    private var switchToPopup: Boolean = false
    private var danToBackground = false   // Dan (2026-12-31): "Iesire extern in fundal"

    /* Dan (2026-11-30): filmul curent a fost deschis DIN AFARA (DNO / alta aplicatie). Retinut la Playing, fiindca la
     * sfarsitul filmului lista e deja golita cand vine EXIT_PLAYER. */
    private var danOpenedFromOutside = false

    /* Dan (2026-11-30): iesirea din playerul deschis DIN AFARA intoarce in aplicatia de unde ai venit (managerul extern).
     * Playerul e singleTask in sarcina Dan player; daca ecranul principal Dan player era viu in fundal (iesire cu HOME),
     * finish() singur lasa in fata Home-ul Dan player. Sarcina trece in spate neatinsa - ca la iesirea in PIP (:1002). */
    private fun danReturnToCaller() {
        val mw = service?.currentMediaWrapper
        val outside = danOpenedFromOutside || (mw != null && (mw.hasFlag(MediaWrapper.MEDIA_DIRECT_NETWORK_OPEN)
                || mw.hasFlag(MediaWrapper.MEDIA_EXTERNAL_FALLBACK_OPEN)))
        if (outside && !isFinishing) moveTaskToBack(true)
    }

    /**
     * Dan (2026-09-20): playerul a fost deschis cu aplicatia in fundal (din lansator, din Setari,
     * din alta aplicatie). La iesirea in PIP, in loc sa inchidem doar playerul - ceea ce ar scoate
     * la iveala Home-ul nostru, ramas la baza activitatii - trimitem toata aplicatia in fundal,
     * deci reapare exact locul de unde ai intrat (confirmat pe device: intrat din lansator, iesit
     * in PIP, aparea Home).
     */
    private var enteredWithAppInBackground = false

    //Volume
    internal lateinit var audiomanager: AudioManager
        private set
    internal var audioMax: Int = 0
        private set
    internal var isAudioBoostEnabled: Boolean = false
        private set
    private var isMute = false
    private var volSave: Int = 0
    internal var volume: Float = 0.toFloat()
    internal var originalVol: Float = 0.toFloat()
    private var warningToast: Toast? = null

    internal var fov: Float = 0.toFloat()
    lateinit var touchDelegate: VideoTouchDelegate
    val statsDelegate: VideoStatsDelegate by lazy(LazyThreadSafetyMode.NONE) { VideoStatsDelegate(this, { overlayDelegate.showOverlayTimeout(OVERLAY_INFINITE) }, { overlayDelegate.showOverlay(true) }) }
    val delayDelegate: VideoDelayDelegate by lazy(LazyThreadSafetyMode.NONE) { VideoDelayDelegate(this@VideoPlayerActivity) }
    val screenshotDelegate: VideoPlayerScreenshotDelegate by lazy(LazyThreadSafetyMode.NONE) { VideoPlayerScreenshotDelegate(this@VideoPlayerActivity) }
    val overlayDelegate: VideoPlayerOverlayDelegate by lazy(LazyThreadSafetyMode.NONE) { VideoPlayerOverlayDelegate(this@VideoPlayerActivity) }
    val resizeDelegate: VideoPlayerResizeDelegate by lazy(LazyThreadSafetyMode.NONE) { VideoPlayerResizeDelegate(this@VideoPlayerActivity) }
    val orientationDelegate: VideoPlayerOrientationDelegate by lazy(LazyThreadSafetyMode.NONE) { VideoPlayerOrientationDelegate(this@VideoPlayerActivity) }
    private val playerKeyListenerDelegate: PlayerKeyListenerDelegate by lazy(LazyThreadSafetyMode.NONE) { PlayerKeyListenerDelegate(this@VideoPlayerActivity) }
    val tipsDelegate: VideoTipsDelegate by lazy(LazyThreadSafetyMode.NONE) { VideoTipsDelegate(this@VideoPlayerActivity) }
    var isTv: Boolean = false

    private val dialogsDelegate = DialogDelegate()
    private var baseContextWrappingDelegate: AppCompatDelegate? = null
    var waitingForPin = false

    /**
     * Flag to indicate whether the media should be paused once loaded
     * (e.g. lock screen, or to restore the pause state)
     */
    private var playbackStarted = false
    // Dan (2026-11-20): revenire din PIP cu "Suprafata (Surface)" - redarea continua, nu se reincarca
    private var layerContinuePlayback = false

    // Navigation handling (DVD, Blu-Ray...)
    var menuIdx = -1
    var isNavMenu = false

    /* for getTime and seek */
    private var forcedTime: Long = -1
    private var lastTime: Long = -1

    private var alertDialog: AlertDialog? = null

    var isBenchmark = false

    private val addedExternalSubs = ArrayList<org.videolan.vlc.mediadb.models.ExternalSub>()
    private var downloadedSubtitleLiveData: LiveData<List<org.videolan.vlc.mediadb.models.ExternalSub>>? = null
    private var previousMediaPath: String? = null
    // Setat in stopPlayback() cand sesiunea a fost deja preluata de un audio (vezi garda de mai
    // jos); AudioPlayerActivity e lansata abia in onDestroy(), garantat DUPA teardown-ul complet
    // al ferestrei/suprafetei video - nu imediat, ca sa nu se suprapuna vizual cu inchiderea PIP.
    private var pendingAudioHandoff = false

    // Dan (2026-11-21): film pe tot ecranul intr-o sesiune de playlist PIP2/Auto, urmat de o piesa
    // audio - playerul se inchide (switchToAudioMode), iar piesa merge in fereastra PIP, cu poza.
    // Fereastra se deschide in onDestroy, cand suprafata video e deja eliberata.
    private var pendingAudioPopup = false

    private val isInteractive: Boolean
        @TargetApi(Build.VERSION_CODES.KITKAT_WATCH)
        get() {
            val pm = applicationContext.getSystemService<PowerManager>()!!
            return if (VlcMigrationHelper.isLolliPopOrLater) pm.isInteractive else pm.isScreenOn
        }

    val playlistObserver = Observer<List<MediaWrapper>> { mediaWrappers -> if (mediaWrappers != null) overlayDelegate.playlistAdapter.update(mediaWrappers) }

    private var addNextTrack = false

    internal val isPlaybackSettingActive: Boolean
        get() = delayDelegate.playbackSetting != IPlaybackSettingsController.DelayState.OFF

    /**
     * Handle resize of the surface and the overlay
     */
    val handler: Handler = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            service?.run {
                when (msg.what) {
                    FADE_OUT -> overlayDelegate.hideOverlay(false)
                    FADE_OUT_INFO -> overlayDelegate.fadeOutInfo(overlayDelegate.overlayInfo)
                    FADE_OUT_BRIGHTNESS_INFO -> overlayDelegate.fadeOutInfo(overlayDelegate.getOverlayBrightness())
                    FADE_OUT_VOLUME_INFO -> overlayDelegate.fadeOutInfo(overlayDelegate.getOverlayVolume())
                    START_PLAYBACK -> startPlayback()
                    AUDIO_SERVICE_CONNECTION_FAILED -> exit(RESULT_CONNECTION_FAILED)
                    RESET_BACK_LOCK -> lockBackButton = true
                    CHECK_VIDEO_TRACKS -> if (videoTracksCount < 1 && audioTracksCount > 0) {
                        Log.i(TAG, "No video track, open in audio mode")
                        switchToAudioMode(true)
                    }
                    RE_APPLY_IMAGE -> { applyImageSettings(); applyHwImageSettings() }
                    LOADING_ANIMATION -> startLoading()
                    HIDE_INFO -> overlayDelegate.hideOverlay(true)
                    SHOW_INFO -> overlayDelegate.showOverlay()
                    HIDE_SEEK -> touchDelegate.hideSeekOverlay()
                    HIDE_SETTINGS -> delayDelegate.endPlaybackSetting()
                    FADE_OUT_SCREENSHOT -> screenshotDelegate.hide()
                    else -> {
                    }
                }
            }
        }
    }

    private val switchAudioRunnable: Runnable = Runnable {
        // Dan (2026-12-25): stream in PIP-ul de sistem care inca se incarca (nicio pista) - se asteapta, fereastra nu se inchide
        if (danStreamInSystemPip() && service?.videoTracksCount == 0 && service?.audioTracksCount == 0) {
            danRecheckAudio()
            return@Runnable
        }
        if (displayManager.isPrimary && service?.hasMedia() == true && service?.videoTracksCount == 0) {
            Log.i(TAG, "Video track lost, switching to audio")
            switchingView = true
            exit(RESULT_VIDEO_TRACK_LOST)
        }
    }

    /**
     * handle changes of the seekbar (slicer)
     */
    val seekListener = object : OnSeekBarChangeListener {

        override fun onStartTrackingTouch(seekBar: SeekBar) {
            isDragging = true
            overlayDelegate.showOverlayTimeout(OVERLAY_INFINITE)
        }

        override fun onStopTrackingTouch(seekBar: SeekBar) {
            isDragging = false
            overlayDelegate.showOverlay(true)
            seek(seekBar.progress.toLong(), fromUser = true, fast = false)
        }

        override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
            if (!isFinishing && fromUser && service?.isSeekable == true) {
                seek(progress.toLong(), fromUser, isDragging)
                if (service?.length != 0L) overlayDelegate.showInfo(Tools.millisToString(progress.toLong()), 1000)
            }
            if (fromUser) {
                overlayDelegate.showOverlay(true)
                overlayDelegate.hudBinding.playerOverlaySeekbar.forceAccessibilityUpdate()
            }
        }
    }

    internal val isOnPrimaryDisplay: Boolean
        get() = displayManager.isPrimary

    val currentScaleType: MediaPlayer.ScaleType
        get() = service?.mediaplayer?.videoScale ?: MediaPlayer.ScaleType.SURFACE_BEST_FIT

    private val isOptionsListShowing: Boolean
        get() = optionsDelegate?.isShowing() == true

    /* XXX: After a seek, playbackService.getTime can return the position before or after
             * the seek position. Therefore we return forcedTime in order to avoid the seekBar
             * to move between seek position and the actual position.
             * We have to wait for a valid position (that is after the seek position).
             * to re-init lastTime and forcedTime to -1 and return the actual position.
             */
    val time: Long
        get() {
            var time = service?.getTime() ?: 0L
            if (forcedTime != -1L && lastTime != -1L) {
                if (lastTime > forcedTime) {
                    if (time in (forcedTime + 1)..lastTime || time > lastTime) {
                        forcedTime = -1
                        lastTime = forcedTime
                    }
                } else {
                    if (time > forcedTime) {
                        forcedTime = -1
                        lastTime = forcedTime
                    }
                }
            } else if (time == 0L) service?.currentMediaWrapper?.time?.let { time = it }
            return if (forcedTime == -1L) time else forcedTime
        }

    private val downloadedSubtitleObserver = Observer<List<org.videolan.vlc.mediadb.models.ExternalSub>> { externalSubs ->
        for (externalSub in externalSubs) {
            if (!addedExternalSubs.contains(externalSub)) {
                service?.addSubtitleTrack(externalSub.subtitlePath, currentSpuTrack == "-2")
                addedExternalSubs.add(externalSub)
            }
        }
    }

    private val screenRotation: Int
        get() {
            val wm = applicationContext.getSystemService<WindowManager>()!!
            return wm.defaultDisplay?.rotation ?: Surface.ROTATION_0
        }

    private var optionsDelegate: PlayerOptionsDelegate? = null

    lateinit var bookmarkModel: BookmarkModel
    val isPlaylistVisible: Boolean
        get() = overlayDelegate.playlistContainer.visibility == View.VISIBLE

    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            if (intent == null) return
            service?.let { service ->
                when (intent.action) {
                    BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED, BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED -> {
                        val savedDelay = settings.getLong(KEY_BLUETOOTH_DELAY, 0L)
                        val currentDelay = service.audioDelay
                        if (savedDelay != 0L) {
                            val connected = intent.getIntExtra(BluetoothA2dp.EXTRA_STATE, -1) == BluetoothA2dp.STATE_CONNECTED
                            if (connected && currentDelay == 0L)
                                toggleBtDelay(true)
                            else if (!connected && savedDelay == currentDelay)
                                toggleBtDelay(false)
                        }
                    }
                }
            }
        }
    }

    private val serviceReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == PLAY_FROM_SERVICE) onNewIntent(intent)
            else if (intent.action == EXIT_PLAYER) { danReturnToCaller(); exitOK() }
        }
    }

    override fun getApplicationContext(): Context {
        return super.getApplicationContext().getContextWithLocale(AppContextProvider.locale)
    }

    override fun getDelegate() = baseContextWrappingDelegate
            ?: BaseContextWrappingDelegate(super.getDelegate()).apply { baseContextWrappingDelegate = this }

    override fun createConfigurationContext(overrideConfiguration: Configuration) = super.createConfigurationContext(overrideConfiguration).getContextWithLocale(AppContextProvider.locale)

    @TargetApi(Build.VERSION_CODES.LOLLIPOP)
    override fun onCreate(savedInstanceState: Bundle?) {
        // Dan (2026-09-20): daca playerul se deschide cand NICIUN ecran al aplicatiei nu e in
        // fata (ai venit din lansator, din Setari, din alta aplicatie), la iesirea in PIP
        // trebuie sa te intorci ACOLO, nu la Home. Se retine aici, inainte de orice altceva,
        // fiindca dupa ce playerul devine activ, currentActivity e chiar el.
        // Dan (2026-09-20): intai valoarea retinuta de cine a pornit playerul (ex. extinderea din
        // fereastra PIP, care o citeste in momentul actiunii); daca nu exista, se cade pe starea
        // de acum, valabila pt. deschiderile obisnuite din aplicatie sau din alta aplicatie.
        enteredWithAppInBackground = PlaybackService.instance?.consumePlayerOrigin()
                ?: !isAppStarted()
        super.onCreate(savedInstanceState)

        dialogsDelegate.observeDialogs(this, this)
        Util.checkCpuCompatibility(this)

        settings = Settings.getInstance(this)

        /* Services and miscellaneous */
        audiomanager = applicationContext.getSystemService<AudioManager>()!!
        audioMax = audiomanager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        isAudioBoostEnabled = settings.getBoolean(KEY_AUDIO_BOOST, true)

        enableCloneMode = clone ?: settings.getBoolean(KEY_ENABLE_CLONE_MODE, false)
        displayManager = DisplayManager(this, PlaybackService.renderer, false, enableCloneMode, isBenchmark)
        setContentView(if (displayManager.isPrimary) R.layout.player else R.layout.player_remote_control)


        rootView = findViewById(R.id.player_root)


        overlayDelegate.playlist = findViewById(R.id.video_playlist)
        overlayDelegate.playlistSearchText = findViewById(R.id.playlist_search_text)
        overlayDelegate.playlistContainer = findViewById(R.id.video_playlist_container)
        overlayDelegate.closeButton = findViewById(R.id.close_button)
        overlayDelegate.hingeArrowRight = findViewById(R.id.hinge_go_right)
        overlayDelegate.hingeArrowLeft = findViewById(R.id.hinge_go_left)
        overlayDelegate.playlistSearchText.editText?.addTextChangedListener(this)

        overlayDelegate.playerUiContainer = findViewById(R.id.player_ui_container)

        val screenOrientationSetting = Integer.valueOf(settings.getString(SCREEN_ORIENTATION, "99" /*SCREEN ORIENTATION SENSOR*/)!!)
        val sensor = settings.getBoolean(LOCK_USE_SENSOR, true)
        orientationMode = when (screenOrientationSetting) {
            99 -> PlayerOrientationMode(false)
            101 -> PlayerOrientationMode(true, if (sensor) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE)
            102 -> PlayerOrientationMode(true, if (sensor) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT)
            103 -> PlayerOrientationMode(true, ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE)
            98 -> PlayerOrientationMode(true, settings.getInt(LAST_LOCK_ORIENTATION, ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE))
            else -> PlayerOrientationMode(true, getOrientationForLock())
        }

        videoLayout = findViewById(R.id.video_layout)

        /* Loading view */
        loadingImageView = findViewById(R.id.player_overlay_loading)
        overlayDelegate.dimStatusBar(true)
        handler.sendEmptyMessageDelayed(LOADING_ANIMATION, LOADING_ANIMATION_DELAY.toLong())

        switchingView = false

        askResume = settings.getString(KEY_VIDEO_CONFIRM_RESUME, "0") == "2"
        sDisplayRemainingTime = settings.getBoolean(KEY_REMAINING_TIME_DISPLAY, false)
        // Clear the resume time, since it is only used for resumes in external
        // videos.
        settings.putSingle(VIDEO_RESUME_TIME, -1L)
        // Paused flag - per session too, like the subs list.
        this.volumeControlStream = AudioManager.STREAM_MUSIC

        // 100 is the value for screen_orientation_start_lock
        try {
            requestedOrientation = getScreenOrientation(orientationMode)
            //as there is no ActivityInfo.SCREEN_ORIENTATION_SENSOR_REVERSE_LANDSCAPE, now that we are in reverse landscape, enable the sensor if needed
            if (screenOrientationSetting == 103 && sensor){
                orientationMode = PlayerOrientationMode(true,ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE)
                requestedOrientation = getScreenOrientation(orientationMode)
            }

            if (orientationMode.locked) settings.putSingle(LAST_LOCK_ORIENTATION, requestedOrientation)
        } catch (ignored: IllegalStateException) {
            Log.w(TAG, "onCreate: failed to set orientation")
        }
        overlayDelegate.updateOrientationIcon()

        // Extra initialization when no secondary display is detected
        isTv = Settings.showTvUi
        if (displayManager.isPrimary) {
            // Orientation
            // Tips
            if (!BuildConfig.DEBUG && !isTv && !settings.getBoolean(PREF_TIPS_SHOWN, false)
                && !isBenchmark
            ) {
                tipsDelegate.init()
            }
        }


        medialibrary = Medialibrary.getInstance()
        val dm = DisplayMetrics()
        windowManager.defaultDisplay.getMetrics(dm)
        val yRange = dm.widthPixels.coerceAtMost(dm.heightPixels)
        val xRange = dm.widthPixels.coerceAtLeast(dm.heightPixels)
        val sc = ScreenConfig(dm, xRange, yRange, resources.configuration.orientation)
        touchDelegate = VideoTouchDelegate(this, generateTouchFlags(), sc, isTv)
        UiTools.setRotationAnimation(this)
        if (savedInstanceState != null) {
            savedTime = savedInstanceState.getLong(KEY_TIME)
            savedMediaList = savedInstanceState.parcelableList(KEY_MEDIA_LIST)
            savedMediaIndex = savedInstanceState.getInt(KEY_MEDIA_INDEX)
            val list = savedInstanceState.getBoolean(KEY_LIST, false)
            if (list) {
                intent.removeExtra(PLAY_EXTRA_ITEM_LOCATION)
            } else {
                videoUri = savedInstanceState.parcelable<Parcelable>(KEY_URI) as Uri?
            }
        }

        bookmarkModel = BookmarkModel.get(this)
        overlayDelegate.playToPause = AnimatedVectorDrawableCompat.create(this, R.drawable.anim_play_pause_video)!!
        overlayDelegate.pauseToPlay = AnimatedVectorDrawableCompat.create(this, R.drawable.anim_pause_play_video)!!

        ViewCompat.getWindowInsetsController(window.decorView)?.let { windowInsetsController ->
            windowInsetsController.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        lifecycleScope.launch(Dispatchers.Main) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                WindowInfoTracker.getOrCreate(this@VideoPlayerActivity)
                        .windowLayoutInfo(this@VideoPlayerActivity)
                        .collect { layoutInfo ->
                            overlayDelegate.foldingFeature = layoutInfo.displayFeatures
                                    .firstOrNull() as? FoldingFeature
                            windowLayoutInfo = layoutInfo
                        }
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (optionsDelegate?.isShowing() == true) {
                    optionsDelegate?.hide()
                } else if (resizeDelegate.isShowing()) {
                    resizeDelegate.hideResizeOverlay()
                } else if (orientationDelegate.isShowing()) {
                    orientationDelegate.hideOrientationOverlay()
                } else if (lockBackButton) {
                    lockBackButton = false
                    handler.sendEmptyMessageDelayed(RESET_BACK_LOCK, 2000)
                    Toast.makeText(applicationContext, getString(R.string.back_quit_lock), Toast.LENGTH_SHORT).show()
                } else if (isPlaylistVisible) {
                    overlayDelegate.togglePlaylist()
                } else if (isPlaybackSettingActive) {
                    delayDelegate.endPlaybackSetting()
                } else if (isShowing && service?.playlistManager?.videoStatsOn?.value == true) {
                    //hides video stats if they are displayed
                    service?.playlistManager?.videoStatsOn?.postValue(false)
                } else if (overlayDelegate.isBookmarkShown()) {
                    overlayDelegate.hideBookmarks()
                } else if ((AndroidDevices.isAndroidTv || isTalkbackIsEnabled()) && isShowing && !isLocked) {
                    overlayDelegate.hideOverlay(true)
                } else {
                    val switchAction = settings.getString(KEY_VIDEO_APP_SWITCH, "0")
                    // "Auto" ("5") nu declanseaza PIP la BACK global (Folder/History raman
                    // neafectate) - DAR cat timp sesiunea de playlist cu Auto e activa
                    // (autoPiPPlaylistSession, pornita doar din ecranul Playlist), BACK trebuie
                    // sa reintre in PIP - la fel ca PIP2 - pe ORICE track video din acea sesiune,
                    // nu doar pe cel care a intrat el insusi in PIP (isAutoPiPSession, ramane ca
                    // fallback pt. cazul rar cand sesiunea nu mai e activa dar track-ul curent tot
                    // mai poarta marcajul). Obiectiv 41. Garda de tip video e obligatorie: pe un
                    // track audio (fereastra video-terminat->audio-pornit) switchToPopup() nu are
                    // track video de unde sa ia raportul de aspect si iese silentios fara sa faca
                    // nimic - fara garda, BACK n-ar mai raspunde deloc in acea fereastra.
                    val mw = service?.currentMediaWrapper
                    val autoSessionActive = switchAction == "5" &&
                            ((mw != null && mw.type == MediaWrapper.TYPE_VIDEO && PlaylistManager.autoPiPPlaylistSession)
                                    || (mw != null && PlaylistManager.isAutoPiPSession(mw.id)))
                    // Motorul propriu (popup_force_legacy) e independent de PIP-ul de sistem -
                    // nu se mai gateaza pe AndroidDevices.pipAllowed cand e activ.
                    val forceLegacyBack = settings.getBoolean(POPUP_FORCE_LEGACY, true)
                    // Dan (2026-11-29): deschis DIN AFARA (DNO / alta aplicatie) -> BACK nu duce in PIP, inchide playerul.
                    // Comanda PIP data explicit din meniul playerului ramane valabila (e alt drum).
                    val danFromOutside = mw != null && (mw.hasFlag(MediaWrapper.MEDIA_DIRECT_NETWORK_OPEN)
                            || mw.hasFlag(MediaWrapper.MEDIA_EXTERNAL_FALLBACK_OPEN))
                    if (!danFromOutside && service?.isPlaying == true && (switchAction == "2" || switchAction == "4" || switchAction == "6" || autoSessionActive) && (AndroidDevices.pipAllowed || forceLegacyBack)) {
                        switchToPopup()
                    } else if (!danFromOutside && service?.isPlaying == true && switchAction == "1" && !PlaybackService.hasRenderer()) {
                        // Dan (2026-12-11): Fundal - BACK inchide playerul, filmul continua cu sunetul in fundal si ramane in
                        // "Acum se reda" (de acolo revine in playerul video, cu imaginea). Fara PIP.
                        danToBackground = service?.danFundalWithKeys() == true   // Dan (2026-12-31): bara de fundal, in afara
                        switchToAudioMode(false)
                    } else {
                        danReturnToCaller()
                        exitOK()
                    }
                }
            }
        })
        supportFragmentManager.setFragmentResultListener(CONFIRM_BOOKMARK_RENAME_DIALOG_RESULT, this) { requestKey, bundle ->
            val media = bundle.parcelable<MediaLibraryItem>(RENAME_DIALOG_MEDIA) ?: return@setFragmentResultListener
            val name = bundle.getString(RENAME_DIALOG_NEW_NAME) ?: return@setFragmentResultListener
            overlayDelegate.bookmarkListDelegate?.renameBookmark(media as Bookmark, name)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        hasPhysicalNotch = hasNotch()
        if (hasPhysicalNotch) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) window.attributes.layoutInDisplayCutoutMode = settings.getInt(DISPLAY_UNDER_NOTCH, WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES)
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_ENTER) {
            return super.dispatchKeyEvent(KeyEvent(event.downTime, event.eventTime, event.action, KeyEvent.KEYCODE_DPAD_CENTER, event.repeatCount, event.metaState, event.deviceId, event.scanCode, event.flags, event.source))
        }
        if (isPlaylistVisible && danPlaylistUpDown(event)) return true
        return super.dispatchKeyEvent(event)
    }

    /**
     * Dan (2026-12-24): lista de piese din player (dreapta sus) - sus / jos ca in file manager-ul de wallpaper
     * (FilePickerActivity.dispatchKeyEvent): focusul sta fix pe marginea listei, lista curge pe sub el cat lipseste,
     * instant (scrollBy); pe ultimul rand ramane pe loc; sus de pe primul rand -> navigarea normala (cautarea).
     * Inainte focusul sarea cand randul vecin nu era pregatit.
     */
    private fun danPlaylistUpDown(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (event.action != KeyEvent.ACTION_DOWN || (code != KeyEvent.KEYCODE_DPAD_DOWN && code != KeyEvent.KEYCODE_DPAD_UP)) return false
        val list = overlayDelegate.playlist
        val focused = currentFocus ?: return false
        val item = list.findContainingItemView(focused) ?: return false
        val count = list.adapter?.itemCount ?: 0
        if (count <= 0) return false
        val pos = list.getChildAdapterPosition(item)
        if (pos == androidx.recyclerview.widget.RecyclerView.NO_POSITION) return false
        val target = if (code == KeyEvent.KEYCODE_DPAD_DOWN) pos + 1 else pos - 1
        if (target < 0) return false            // sus de pe primul rand
        if (target >= count) return true        // ultimul rand: ramane
        val top = list.paddingTop
        val bottom = list.height - list.paddingBottom
        var next = list.findViewHolderForAdapterPosition(target)?.itemView
        val delta = when {
            next == null && code == KeyEvent.KEYCODE_DPAD_DOWN -> item.bottom + item.height - bottom
            next == null -> item.top - item.height - top
            next.bottom > bottom -> next.bottom - bottom
            next.top < top -> next.top - top
            else -> 0
        }
        if (delta != 0) list.scrollBy(0, delta)
        next = list.findViewHolderForAdapterPosition(target)?.itemView
        if (next != null) next.requestFocus()
        else {
            list.scrollToPosition(target)
            list.post { list.findViewHolderForAdapterPosition(target)?.itemView?.requestFocus() }
        }
        return true
    }

    /**
     * Generates the touch flags for the [overlayDelegate] based on the controls settings
     *
     * @return the flag corresponding to the gesture the user wants to use
     */
    private fun generateTouchFlags() = if (!isTv) {
        val audioTouch = (!VlcMigrationHelper.isLolliPopOrLater || !audiomanager.isVolumeFixed) && settings.getBoolean(ENABLE_VOLUME_GESTURE, true)
        val brightnessTouch = !AndroidDevices.isChromeBook && settings.getBoolean(ENABLE_BRIGHTNESS_GESTURE, true)
        ((if (audioTouch) TOUCH_FLAG_AUDIO_VOLUME else 0)
                + (if (brightnessTouch) TOUCH_FLAG_BRIGHTNESS else 0)
                + (if (settings.getBoolean(ENABLE_DOUBLE_TAP_SEEK, true)) TOUCH_FLAG_DOUBLE_TAP_SEEK else 0)
                + (if (settings.getBoolean(ENABLE_DOUBLE_TAP_PLAY, true)) TOUCH_FLAG_PLAY else 0)
                + (if (settings.getBoolean(ENABLE_SWIPE_SEEK, true)) TOUCH_FLAG_SWIPE_SEEK else 0)
                + (if (settings.getString(SCREENSHOT_MODE, "0") in arrayOf("2", "3")) TOUCH_FLAG_SCREENSHOT else 0)
                + (if (settings.getBoolean(ENABLE_SCALE_GESTURE, true)) TOUCH_FLAG_SCALE else 0)
                + (if (settings.getBoolean(ENABLE_FASTPLAY, false) && PlaybackService.renderer.value == null) TOUCH_FLAG_FASTPLAY else 0))
    } else 0

    override fun fireDialog(dialog: Dialog) {
        DialogActivity.dialog = dialog
        startActivity(Intent(DialogActivity.KEY_DIALOG, null, this, DialogActivity::class.java))
    }

    override fun dialogCanceled(dialog: Dialog?) {
        (dialog?.context as? DialogFragment)?.dismiss()
    }

    override fun afterTextChanged(s: Editable?) {
    }

    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
    }

    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {

        if (s == null) return
        val length = s.length
        if (length > 0) {
            playlistModel?.filter(s)
        } else {
            playlistModel?.filter(null)
        }
    }

    override fun onResume() {
        overridePendingTransition(0, 0)
        super.onResume()
        org.videolan.vlc.util.DanHdrUi.setVideoOnScreen(true) // Dan (2026-11-30): "HDR psihovizual dinamic"
        isShowingDialog = false
        waitingForPin = false
        tryConsumeAutoPiP()
        danSepReturn()

        /*
         * Set listeners here to avoid NPE when activity is closing
         */
        overlayDelegate.setListeners(true)

        @SuppressLint("WrongConstant")
        if (isLocked && !orientationMode.locked) requestedOrientation = orientationMode.orientation
        overlayDelegate.updateOrientationIcon()
        arrayOf(FADE_OUT_VOLUME_INFO, FADE_OUT_BRIGHTNESS_INFO, FADE_OUT, FADE_OUT_INFO, FADE_OUT_SCREENSHOT).forEach {
            handler.removeMessages(it)
            handler.sendEmptyMessage(it)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (playbackStarted) service?.run {
            if (overlayDelegate.isHudRightBindingInitialized()) {
                overlayDelegate.setTitle(org.videolan.vlc.util.DanDvdFolder.title(this, currentMediaWrapper?.uri) ?: currentMediaWrapper?.title)   // Dan (2026-12-19): film DVD -> numele folderului
                        ?: return@run
            }
            var uri: Uri? = if (intent.hasExtra(PLAY_EXTRA_ITEM_LOCATION)) {
                intent.extras?.parcelable<Parcelable>(PLAY_EXTRA_ITEM_LOCATION) as Uri?
            } else intent.data
            if (uri == null || uri == videoUri) return
            if ("file" == uri.scheme && uri.path?.startsWith("/sdcard") == true) {
                val convertedUri = FileUtils.convertLocalUri(uri)
                if (convertedUri == videoUri) return
                else uri = convertedUri
            }
            videoUri = uri
            if (isPlaylistVisible) {
                overlayDelegate.playlistAdapter.currentIndex = currentMediaPosition
                overlayDelegate.playlistContainer.setGone()
            }
            if (settings.getBoolean(VIDEO_TRANSITION_SHOW, true)) showTitle()
            initUI()
            lastTime = -1
            forcedTime = lastTime
            enableSubs()
            if (this.isPlaying) loadMedia(forceUsingNew = true)
        }
    }

    @TargetApi(Build.VERSION_CODES.LOLLIPOP)
    override fun onPause() {
        org.videolan.vlc.util.DanDiagClip.log("ecran intreg onPause")   // DANDIAG_CLIP (comutator DanDiag.CLIP)
        org.videolan.vlc.util.DanHdrUi.setVideoOnScreen(false) // Dan (2026-11-30): fara video pe ecran -> culori normale
        val finishing = isFinishing
        if (finishing)
            overridePendingTransition(0, 0)
        else
            overlayDelegate.hideOverlay(true)
        super.onPause()
        overlayDelegate.setListeners(false)

        /* Stop the earliest possible to avoid vout error */

        if (!isInPictureInPictureMode
                && (finishing || (AndroidUtil.isNougatOrLater && !AndroidUtil.isOOrLater //Video on background on Nougat Android TVs
                        && AndroidDevices.isAndroidTv && !requestVisibleBehind(true))))
            stopPlayback()
    }

    @TargetApi(Build.VERSION_CODES.O)
    override fun onUserLeaveHint() {
        val switchAction = settings.getString(KEY_VIDEO_APP_SWITCH, "0")
        // super.isInPictureInPictureMode() - starea reala de sistem, nu override-ul de mai jos
        // (care citeste flagul custom service.isInPiPMode). Cand un Activity singleTask aflat in
        // PIP e adus inapoi in prim-plan (expand din meniul PIP, sau orice startActivity() catre
        // el - ex. Regula 1 din Playlist), sistemul recreeaza task-ul; la acea recreare,
        // onUserLeaveHint() se poate declansa spuriu inainte ca flagul custom sa fie resincronizat,
        // facand switchToPopup() sa intre din nou in PIP imediat dupa ce a ajuns fullscreen.
        // "Auto" ("5") intra aici cat timp sesiunea de playlist e activa (autoPiPPlaylistSession,
        // vezi acelasi rationament ca la BACK/handleOnBackPressed mai sus, Obiectiv 41) - pe orice
        // track VIDEO din sesiune, nu doar cel marcat individual (isAutoPiPSession, fallback) -
        // altfel nu declanseaza PIP la HOME din Folder/History. Garda de tip video obligatorie
        // (vezi comentariul de la BACK) - fara ea, pe un track audio ar incerca inutil PIP.
        val mw = service?.currentMediaWrapper
        val autoSessionActive = switchAction == "5" &&
                ((mw != null && mw.type == MediaWrapper.TYPE_VIDEO && PlaylistManager.autoPiPPlaylistSession)
                        || (mw != null && PlaylistManager.isAutoPiPSession(mw.id)))
        // Dan (2026-12-02): deschis DIN AFARA (DNO / alta aplicatie) -> nici HOME nu duce in PIP (ca la BACK, 29.11);
        // PIP doar din meniul playerului.
        val danFromOutside = mw != null && (mw.hasFlag(MediaWrapper.MEDIA_DIRECT_NETWORK_OPEN)
                || mw.hasFlag(MediaWrapper.MEDIA_EXTERNAL_FALLBACK_OPEN))
        // Dan (2026-12-25): "PIP in afara playerului" debifat -> HOME nu mai duce filmul in PIP
        if (!danFromOutside && service?.danNoPipOutside() != true && !super.isInPictureInPictureMode() && displayManager.isPrimary && !isShowingDialog &&
                // Dan (2026-12-11): Fundal ("1") nu mai intra in PIP la HOME - continua doar sunetul (onStop)
                (switchAction == "2" || switchAction == "4" || switchAction == "6" || autoSessionActive) && isInteractive && service?.isPlaying == true && service?.hasRenderer() == false) {
            if (service?.danExitToBackground() == true) {   // Dan (2026-12-31)
                danLeaveInBackground()
                return
            }
            // Dan (2026-12-26): iesire din program din ecranul intreg - fereastra apare direct in colt, nu in locul ultimei pagini
            PlaybackService.rememberPopupAnchor(org.videolan.vlc.gui.view.PopupLayout.ANCHOR_BOTTOM_RIGHT, 0)
            switchToPopup()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (videoUri != null && "content" != videoUri?.scheme) {
            outState.putLong(KEY_TIME, savedTime)
            if (playlistModel == null) outState.putParcelable(KEY_URI, videoUri)
        }
        val mediaList = service?.playlistManager?.getMediaList() ?: savedMediaList
        val mediaIndex = service?.playlistManager?.currentIndex ?: savedMediaIndex
        // Dan: peste MAX_SAVED_MEDIA_LIST NU mai punem lista in Bundle - parcel-ul depaseste limita
        // Binder (TransactionTooLargeException => crash la inchidere, in playlisturi lungi). Serviciul
        // pastreaza coada la stop/resume normal; se pierde doar la moartea procesului (rar), caz in
        // care savedMediaList e oricum consultat doar cand service.currentMediaWrapper == null.
        if (mediaList != null && mediaList.size <= MAX_SAVED_MEDIA_LIST) {
            outState.putParcelableArrayList(KEY_MEDIA_LIST, ArrayList(mediaList))
            outState.putInt(KEY_MEDIA_INDEX, mediaIndex)
            savedMediaList = null
        }
        videoUri = null
        outState.putBoolean(KEY_LIST, overlayDelegate.hasPlaylist)
    }

    /** Dan (2026-12-31): "Iesire extern in fundal" - playerul se inchide, continua doar sunetul (PlaybackService.danFullToBackground). */
    private fun danLeaveInBackground() {
        optionsDelegate?.hide()
        switchingView = true
        danToBackground = true
        if (enteredWithAppInBackground) moveTaskToBack(true)
        exitOK()
    }

    @TargetApi(Build.VERSION_CODES.O)
    fun switchToPopup() {
        if (isBenchmark) return
        // Dan (2026-12-31): playerul deschis din afara programului -> iesirea duce tot in afara
        if (enteredWithAppInBackground && service?.isPlaying == true && isStarted() && service?.danExitToBackground() == true) {
            danLeaveInBackground()
            return
        }
        optionsDelegate?.hide()
        //look for dialogs and close them
        supportFragmentManager.fragments.forEach { (it as? DialogFragment)?.dismiss() }
        val mw = service?.currentMediaWrapper
        if (mw == null || !isStarted()) return

        // Dan: motorul propriu (popup_force_legacy) e independent de PIP-ul de sistem - NU se
        // mai gateaza pe AndroidDevices.pipAllowed (care cere suport nativ de PIP al device-ului),
        // altfel checkbox-ul nu facea nimic exact pe device-urile fara PIP nativ, adica exact
        // cele pentru care exista.
        val forceLegacy = Settings.getInstance(this).getBoolean(POPUP_FORCE_LEGACY, true)
        if (!forceLegacy && !AndroidDevices.pipAllowed) return
        if (AndroidDevices.hasPiP && !forceLegacy) {
            Permissions.checkPiPPermission(this)
            if (AndroidUtil.isOOrLater)
                try {
                    val track = service?.playlistManager?.player?.mediaplayer?.getSelectedVideoTrack()
                            ?: return
                    val width = track.getWidth()
                    val height = track.getHeight()
                    val paramBuilder = PictureInPictureParams.Builder()
                    if (width != 0 && height != 0 && (width.toFloat() / height.toFloat()) in 0.418410f..2.39f)
                        paramBuilder.setAspectRatio(Rational(width, height))
                    paramBuilder.setActions(listOf())
                    service?.updateWidgetState()
                    enterPictureInPictureMode(paramBuilder.build())
                } catch (e: IllegalArgumentException) { // Fallback with default parameters
                    Log.w(TAG, e.message, e)
                    enterPictureInPictureMode()
                }
            else enterPictureInPictureMode()
        } else {
            if (Permissions.canDrawOverlays(this)) {
                switchingView = true
                switchToPopup = true
                if (service?.isPlaying != true) mw.addFlags(MediaWrapper.MEDIA_PAUSED)
                // Dan (2026-12-06): PIP SDR 2 - film HDR: imaginea OPRITA complet (fara predarea stratului); doar pista audio
                // continua. Fereastra PIP porneste imaginea de la zero pe suprafata ei (vezi PlaybackService.switchToPopup).
                val danUriNow = service?.currentMediaWrapper?.uri?.toString()
                val danSdr2Fresh = org.videolan.vlc.gui.video.PopupManager.pipView(this) == org.videolan.vlc.gui.video.PopupManager.PV_PIP_SDR2
                        && (org.videolan.vlc.gui.video.PopupManager.danFilmHdrNow(this)
                            || (danUriNow != null && danUriNow == org.videolan.vlc.gui.video.PopupManager.danPipSdr2HdrUri))
                if (danSdr2Fresh && danUriNow != null) org.videolan.vlc.gui.video.PopupManager.danPipSdr2HdrUri = danUriNow
                org.videolan.vlc.gui.video.PopupManager.danSdr2FreshEntry = danSdr2Fresh
                // Dan (2026-11-20): "Suprafata (Surface)" - VLC ramane pe strat, il preia fereastra PIP
                if (!danSdr2Fresh && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && DanSurfaceLayer.isEnabled(this))
                    DanSurfaceLayer.beginHandoff()
                cleanUI()
                // Dan (2026-09-20): daca ai intrat in player cu aplicatia in fundal, iesirea in
                // PIP te duce inapoi DE UNDE AI INTRAT (lansator, Setari, alta aplicatie) - toata
                // activitatea noastra merge in spate. Altfel se inchide doar playerul si ramai
                // pe ecranul aplicatiei de dedesubt, exact ca pana acum.
                if (enteredWithAppInBackground) moveTaskToBack(true)
                exitOK()
            } else Permissions.checkDrawOverlaysPermission(this)
        }
    }

    override fun onVisibleBehindCanceled() {
        super.onVisibleBehindCanceled()
        stopPlayback()
        exitOK()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        this.resources.configuration.orientation = newConfig.orientation
        super.onConfigurationChanged(newConfig)

        if (::touchDelegate.isInitialized) {
            val dm = DisplayMetrics()
            windowManager.defaultDisplay.getMetrics(dm)
            val sc = ScreenConfig(dm,
                    dm.widthPixels.coerceAtLeast(dm.heightPixels),
                    dm.widthPixels.coerceAtMost(dm.heightPixels),
                    newConfig.orientation)
            touchDelegate.screenConfig = sc
        }
        overlayDelegate.resetHudLayout()
        overlayDelegate.showControls(isShowing)
        statsDelegate.onConfigurationChanged()
        overlayDelegate.updateHudMargins()
        overlayDelegate.updateTitleConstraints()
        overlayDelegate.rotateBookmarks()
        screenshotDelegate.hide()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        if (hasFocus)
            WindowCompat.getInsetsController(window, window.decorView).systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        super.onWindowFocusChanged(hasFocus)
    }

    private fun simulateKeyPress(context: Context, key: Int) {
        val a = context as Activity
        a.window.decorView.rootView
        val inputConnection = BaseInputConnection(
            a.window.decorView.rootView,
            true
        )
        val downEvent = KeyEvent(KeyEvent.ACTION_DOWN, key)
        val upEvent = KeyEvent(KeyEvent.ACTION_UP, key)
        inputConnection.sendKeyEvent(downEvent)
        inputConnection.sendKeyEvent(upEvent)
    }

    override fun onStart() {
        medialibrary.pauseBackgroundOperations()
        // Dan (2026-11-24): "Miniaturi la deschidere" trebuie sa stie ca fundalul e pe pauza.
        org.videolan.vlc.util.ThumbnailsProvider.danPlayerPausedBackground = true
        super.onStart()
        startedScope = MainScope()
        PlaybackService.start(this)
        PlaybackService.serviceFlow.onEach { onServiceChanged(it) }.launchIn(startedScope)
        videoRemoteJob = lifecycleScope.launch {
            videoRemoteFlow.collect { action ->
                when (action) {
                    "up" -> KeyEvent.KEYCODE_DPAD_UP
                    "down" -> KeyEvent.KEYCODE_DPAD_DOWN
                    "right" -> KeyEvent.KEYCODE_DPAD_RIGHT
                    "left" -> KeyEvent.KEYCODE_DPAD_LEFT
                    "center" -> KeyEvent.KEYCODE_DPAD_CENTER
                    "back" -> KeyEvent.KEYCODE_BACK
                    "skip-next" -> KeyEvent.KEYCODE_MEDIA_NEXT
                    "skip-previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
                    "pip" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
                    "play", "pause" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                    else -> null
                }?.let { keyCode ->
                    if (shouldInterceptRemote.value == true) return@let
                    simulateKeyPress(this@VideoPlayerActivity, keyCode)
                    videoRemoteFlow.emit(null)
                }


            }
        }
        restoreBrightness()
        val filter = IntentFilter(PLAY_FROM_SERVICE)
        filter.addAction(EXIT_PLAYER)
        LocalBroadcastManager.getInstance(this).registerReceiver(
                serviceReceiver, filter)
        val btFilter = IntentFilter(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
        btFilter.addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
        registerReceiver(btReceiver, btFilter)
        overlayDelegate.overlayInfo.setInvisible()
    }

    @TargetApi(Build.VERSION_CODES.JELLY_BEAN_MR1)
    override fun onStop() {
        org.videolan.vlc.util.DanDiagClip.log("ecran intreg onStop")   // DANDIAG_CLIP (comutator DanDiag.CLIP)
        super.onStop()
        service?.playlistManager?.let {
            savedMediaList = ArrayList(it.getMediaList())
            savedMediaIndex = it.currentIndex
        }
        startedScope.cancel()
        LocalBroadcastManager.getInstance(this).unregisterReceiver(serviceReceiver)

        unregisterReceiver(btReceiver)
        alertDialog?.dismiss()
        val isPlayingPopup = service?.isPlayingPopup == true
        val isSystemPip = (service?.isInPiPMode?.value == true) && !isPlayingPopup
        if (displayManager.isPrimary && !isFinishing && service?.isPlaying == true
                // Dan (2026-12-11): + Fundal ("1") - la HOME filmul continua cu sunetul, ca modul Audio ("3")
                && settings.getString(KEY_VIDEO_APP_SWITCH, "0").let { it == "3" || it == "1" } && !PlaybackService.hasRenderer()
                && (!isSystemPip || !isInteractive)) {
            danToBackground = settings.getString(KEY_VIDEO_APP_SWITCH, "0") == "1" && service?.danFundalWithKeys() == true   // Dan (2026-12-31)
            switchToAudioMode(false)
        }
        cleanUI()
        stopPlayback()
        service?.playlistManager?.videoStatsOn?.postValue(false)
        if (isInteractive && !isPlayingPopup)
            service?.isInPiPMode?.value = false

        if (savedTime != -1L) settings.putSingle(VIDEO_RESUME_TIME, savedTime)

        saveBrightness()
        service?.playlistManager?.resetResumeStatus()

        service?.removeCallback(this)
        service = null
        // Clear Intent to restore playlist on activity restart
        intent = Intent()
        handler.removeCallbacksAndMessages(null)
        removeDownloadedSubtitlesObserver()
        previousMediaPath = null
        addedExternalSubs.clear()
        org.videolan.vlc.util.ThumbnailsProvider.danPlayerPausedBackground = false
        medialibrary.resumeBackgroundOperations()
        videoRemoteJob?.cancel()
    }

    private fun saveBrightness() {
        // Save brightness if user wants to
        if (settings.getBoolean(SAVE_BRIGHTNESS, false)) {
            val brightness = window.attributes.screenBrightness
            if (brightness != -1f) settings.putSingle(BRIGHTNESS_VALUE, brightness)
        }
    }

    private fun restoreBrightness() {
        if (settings.getBoolean(SAVE_BRIGHTNESS, false)) {
            val brightness = settings.getFloat(BRIGHTNESS_VALUE, -1f)
            if (brightness != -1f) setWindowBrightness(brightness)
        }
    }

    override fun onDestroy() {
        org.videolan.vlc.util.DanDiagClip.log("ecran intreg onDestroy")   // DANDIAG_CLIP (comutator DanDiag.CLIP)
        super.onDestroy()
        hideIncognitoLabel()
        playlistModel?.run {
            dataset.removeObserver(playlistObserver)
            onCleared()
        }
        optionsDelegate = null
        overlayDelegate.onDestroy()

        // Dismiss the presentation when the activity is not visible.
        displayManager.release()

        if (pendingAudioHandoff) {
            // Sesiunea a fost preluata de un audio (vezi garda din stopPlayback()) - abia acum,
            // dupa ce fereastra/suprafata video chiar s-a inchis (onDestroy = ultimul callback din
            // ciclul de viata), pornim playerul audio, ca sa nu se suprapuna vizual cu teardown-ul.
            pendingAudioHandoff = false
            startActivity(Intent().apply { setClassName(applicationContext, TV_AUDIOPLAYER_ACTIVITY) })
        }
        if (pendingAudioPopup) {
            pendingAudioPopup = false
            PlaybackService.instance?.showAudioPopupOverCurrent()
        }
    }

    @TargetApi(Build.VERSION_CODES.JELLY_BEAN_MR1)
    private fun startPlayback() {
        /* start playback only when audio service and both surfaces are ready */
        if (playbackStarted) return

        service?.run {
            playbackStarted = true

            // Dan (2026-11-20): "Suprafata (Surface)" - revenire din PIP: VLC e deja pe stratul
            // video si reda; nu se dezleaga si nu se reincarca filmul.
            // Si cand playerul e deschis din Home/Istoric peste fereastra PIP (ex. "Redare in curs").
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && isPlayingPopup
                    && DanSurfaceLayer.isEnabled(this@VideoPlayerActivity) && DanSurfaceLayer.voutOnLayer) {
                DanSurfaceLayer.beginHandoff(videoTracksCount > 0)
                removePopup()
            }
            layerContinuePlayback = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && DanSurfaceLayer.handoff
            val vlcVout = vout
            if (!layerContinuePlayback && vlcVout != null && vlcVout.areViewsAttached()) {
                if (isPlayingPopup) {
                    stop(video = true)
                } else
                    vlcVout.detachViews()
            }
            val mediaPlayer = mediaplayer
            if (!displayManager.isOnRenderer) videoLayout?.let {
                attachVideoLayout(mediaPlayer, it)
                val size = if (isBenchmark) MediaPlayer.ScaleType.SURFACE_FILL else MediaPlayer.ScaleType.entries[settings.getInt(VIDEO_RATIO, MediaPlayer.ScaleType.SURFACE_BEST_FIT.ordinal)]
                mediaPlayer.videoScale = size
            }

            initUI()

            loadMedia()
        }
    }

    /**
     * Dan (2026-11-20) - "Suprafata (Surface)": cu bifa activa (Android 10+, ecranul principal),
     * VLC deseneaza in stratul video propriu (DanSurfaceLayer), mutat sub SurfaceView-ul din
     * VLCVideoLayout. Bifa oprita = exact apelul original attachViews(it, displayManager, true, false).
     */
    private fun attachVideoLayout(mediaPlayer: MediaPlayer, layout: VLCVideoLayout) {
        val useLayer = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && displayManager.isPrimary
                && DanSurfaceLayer.isEnabled(this)
        mediaPlayer.setExternalSurfaceProvider(if (useLayer) DanSurfaceLayer else null)
        if (!useLayer && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) DanSurfaceLayer.onVoutBound(false)
        mediaPlayer.attachViews(layout, displayManager, true, false)
    }

    private fun initUI() {

        /* Listen for changes to media routes. */
        if (!isBenchmark) displayManager.setMediaRouterCallback()

        rootView?.run { keepScreenOn = true }
    }

    private fun setPlaybackParameters() {
        service?.run {
            if (audioDelay != 0L && audioDelay != audioDelay) setAudioDelay(audioDelay)
            else if (audiomanager.isBluetoothA2dpOn || audiomanager.isBluetoothScoOn) toggleBtDelay(true)
            if (spuDelay != 0L && spuDelay != spuDelay) setSpuDelay(spuDelay)
        }
    }

    private fun stopPlayback() {
        if (!playbackStarted) return

        if (!displayManager.isPrimary && !isFinishing || service == null) {
            playbackStarted = false
            return
        }
        service?.run {
            val tv = Settings.showTvUi
            val interactive = isInteractive
            wasPaused = !isPlaying || (!tv && !interactive)
            if (wasPaused && !playQueueFinished) settings.putSingle(VIDEO_PAUSED, true)
            if (!isFinishing) {
                currentAudioTrack = audioTrack
                currentSpuTrack = spuTrack
                if (tv && !waitingForPin) finish() // Leave player on TV, restauration can be difficult
            }

            if (isMute) mute(false)

            playbackStarted = false

            handler.removeCallbacksAndMessages(null)
            if (hasMedia() && switchingView) {
                if (BuildConfig.DEBUG) Log.d(TAG, "mLocation = \"$videoUri\"")
                if (switchToPopup)
                    switchToPopup(currentMediaPosition)
                else if (danToBackground) danFullToBackground(danExitToBackground() && settings.getString(KEY_VIDEO_APP_SWITCH, "0") != "1")   // Dan (2026-12-31)
                else {
                    mediaplayer.detachViews()
                    currentMediaWrapper?.addFlags(MediaWrapper.MEDIA_FORCE_AUDIO)
                    showWithoutParse(currentMediaPosition)
                }
                return
            }

            // Sesiunea partajata a fost deja preluata de altcineva: PlaylistManager are acum
            // incarcata o alta piesa (non-video) decat cea redata de acest player video - cazul
            // tipic e "PIP activ + pornire piesa audio din Playlist/Folder", unde load() a inlocuit
            // deja lista inainte ca playIndex() sa trimita EXIT_PLAYER catre noi.
            // In acest caz NU avem voie sa oprim serviciul: stop() ar goli mediaList, ar pune
            // currentIndex = -1 si showAudioPlayer = false, iar evenimentul Playing al piesei audio
            // ar fi inghitit de "getCurrentMedia() ?: return" din PlaylistManager - audio-ul ar
            // ramane audibil dar complet invizibil in UI (fara highlight, fara notificare, fara stare).
            // Doar eliberam suprafetele video si iesim.
            val handedOverMedia = currentMediaWrapper
            if (handedOverMedia != null && previousMediaPath != null
                    && handedOverMedia.type != MediaWrapper.TYPE_VIDEO
                    && handedOverMedia.uri.path != previousMediaPath) {
                mediaplayer.detachViews()
                pendingAudioHandoff = true
                return
            }

            if (isSeekable) {
                savedTime = time
                val length = length
                //remove saved position if in the last 5 seconds
                if (length - savedTime < 5000)
                    savedTime = 0
                else
                    savedTime -= 2000 // go back 2 seconds, to compensate loading time
            }
            stop(video = true)
        }
    }

    /**
     * Takes a screenshot from the surface view and forwards it to the [screenshotDelegate]
     *
     */
    fun takeScreenshot() {
        if (AndroidUtil.isOOrLater && !Permissions.canWriteStorage(this)) {
            Permissions.askWriteStoragePermission(this, false){}
            return
        }
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                videoLayout?.findViewById<FrameLayout>(R.id.player_surface_frame)?.let {
                    val surfaceView = it.findViewById<SurfaceView>(R.id.surface_video)
                    surfaceView?.let { surface ->
                        var width = 0
                        var height = 0
                        service?.currentVideoTrack?.let {
                            width = it.getWidth()
                            height = it.getHeight()
                        }
                        if (width == 0) width = surface.width
                        if (height == 0) height = surface.height
                        try {
                            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                            val simpleDateFormat = SimpleDateFormat("yyyyMMdd_HHmmss")
                            AndroidDevices.MediaFolders.EXTERNAL_PUBLIC_SCREENSHOTS_URI_DIRECTORY.toFile().mkdirs()
                            val dst = File(AndroidDevices.MediaFolders.EXTERNAL_PUBLIC_SCREENSHOTS_URI_DIRECTORY.path + "/vlc_${simpleDateFormat.format(Date())}.jpg")

                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                                PixelCopy.request(surface, bitmap, { copyResult ->
                                    if (copyResult != 0) {
                                        UiTools.snacker(this@VideoPlayerActivity, R.string.screenshot_error)
                                        return@request
                                    }
                                    val coords = IntArray(2)
                                    surfaceView.getLocationOnScreen(coords)
                                    if (BitmapUtil.saveOnDisk(bitmap, dst.absolutePath, publish = true, context = this@VideoPlayerActivity))
                                        screenshotDelegate.takeScreenshot(dst, bitmap, coords, surface.width, surface.height)
                                    else
                                        UiTools.snacker(this@VideoPlayerActivity, R.string.screenshot_error)
                                }, Handler(Looper.getMainLooper()))
                            } else {
                                UiTools.snacker(this@VideoPlayerActivity, R.string.screenshot_error)
                            }
                        } catch (e: Exception) {
                            Log.e(TAG, e.message, e)
                            UiTools.snacker(this@VideoPlayerActivity, R.string.screenshot_error)
                        }
                    }
                }

            }
        }

    }

    private fun cleanUI() {

        rootView?.run { keepScreenOn = false }

        /* Stop listening for changes to media routes. */
        if (!isBenchmark) displayManager.removeMediaRouterCallback()

        if (!displayManager.isSecondary) service?.mediaplayer?.detachViews()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (data == null) return

        if (data.hasExtra(EXTRA_MRL)) {
            val subtitleUri = data.getStringExtra(EXTRA_MRL)!!.toUri()
            service?.addSubtitleTrack(getUri(subtitleUri) ?: subtitleUri, false)
            service?.currentMediaWrapper?.let {
                SlaveRepository.getInstance(this).saveSlave(it.location, IMedia.Slave.Type.Subtitle, 2, data.getStringExtra(EXTRA_MRL)!!)
            }
            addNextTrack = true
        } else if (BuildConfig.DEBUG) Log.d(TAG, "Subtitle selection dialog was cancelled")
    }

    open fun exit(resultCode: Int) {
        if (isFinishing) return
        val resultIntent = Intent(ACTION_RESULT)
        videoUri?.let { uri ->
            service?.run {
                if (AndroidUtil.isNougatOrLater)
                    resultIntent.putExtra(EXTRA_URI, uri.toString())
                else
                    resultIntent.data = videoUri
                resultIntent.putExtra(EXTRA_POSITION, time)
                resultIntent.putExtra(EXTRA_DURATION, length)
            }
        }
        setResult(resultCode, resultIntent)
        finish()
    }

    private fun exitOK() {
        exit(RESULT_OK)
    }

    override fun onTrackballEvent(event: MotionEvent): Boolean {
        if (isLoading) return false
        overlayDelegate.showOverlay()
        return true
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        val result = !isLoading && ::touchDelegate.isInitialized && touchDelegate.dispatchGenericMotionEvent(event)
        return if (result) true else super.dispatchGenericMotionEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (service == null || keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_BUTTON_B)
            return super.onKeyDown(keyCode, event)
        if (isOptionsListShowing) return false
        if (isPlaybackSettingActive && keyCode != KeyEvent.KEYCODE_J && keyCode != KeyEvent.KEYCODE_K
                && keyCode != KeyEvent.KEYCODE_G && keyCode != KeyEvent.KEYCODE_H) return false
        if (isLoading) {
            when (keyCode) {
                KeyEvent.KEYCODE_S, KeyEvent.KEYCODE_MEDIA_STOP -> {
                    danReturnToCaller()
                    exitOK()
                    return true
                }
            }
            return false
        }
        if (isShowing || fov == 0f && keyCode == KeyEvent.KEYCODE_DPAD_DOWN && !overlayDelegate.playlistContainer.isVisible())
            overlayDelegate.showOverlayTimeout(Settings.videoHudDelay * 1000)
        when (keyCode) {
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                touchDelegate.seekDelta(Settings.videoDoubleTapJumpDelay * 1000)
                return true
            }
            KeyEvent.KEYCODE_MEDIA_REWIND -> {
                touchDelegate.seekDelta(-Settings.videoDoubleTapJumpDelay * 1000)
                return true
            }
            KeyEvent.KEYCODE_BUTTON_A -> {
                if (overlayDelegate.isHudBindingInitialized() && overlayDelegate.hudBinding.progressOverlay.isVisible())
                    return false
                when {
                    isNavMenu -> return navigateDvdMenu(keyCode)
                    keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                        //prevent conflict with remote control
                    -> return super.onKeyDown(keyCode, event)
                    else -> doPlayPause()
                }
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_SPACE -> {
                when {
                    isNavMenu -> return navigateDvdMenu(keyCode)
                    keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> return super.onKeyDown(keyCode, event)
                    else -> doPlayPause()
                }
                return true
            }
            KeyEvent.KEYCODE_V, KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK, KeyEvent.KEYCODE_BUTTON_X -> {
                onAudioSubClick(if (overlayDelegate.isHudBindingInitialized()) overlayDelegate.hudBinding.playerOverlayTracks else null)
                return true
            }
            KeyEvent.KEYCODE_A -> {
                resizeVideo()
                return true
            }
            KeyEvent.KEYCODE_M, KeyEvent.KEYCODE_VOLUME_MUTE -> {
                updateMute()
                return true
            }
            KeyEvent.KEYCODE_S, KeyEvent.KEYCODE_MEDIA_STOP -> {
                danReturnToCaller()
                exitOK()
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_NUMPAD_4 -> {
                if (isNavMenu)
                    return navigateDvdMenu(keyCode)
                else if (isLocked) {
                    overlayDelegate.showOverlayTimeout(Settings.videoHudDelay * 1000)
                } else if (!isShowing && !overlayDelegate.playlistContainer.isVisible() && !resizeDelegate.isShowing()) {
                    if (event.isAltPressed && event.isCtrlPressed) {
                        touchDelegate.seekDelta(-300000)
                    } else if (event.isShiftPressed && event.isCtrlPressed) {
                        touchDelegate.seekDelta(-30000)
                    } else if (event.isShiftPressed) {
                        touchDelegate.seekDelta(-5000)
                    } else if (event.isCtrlPressed) {
                        touchDelegate.seekDelta(-60000)
                    } else if (fov == 0f)
                        touchDelegate.seekDelta(-Settings.videoDoubleTapJumpDelay * 1000)
                    else
                        service?.updateViewpoint(-5f, 0f, 0f, 0f, false)
                    return true
                }
            }
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_NUMPAD_6 -> {
                if (isNavMenu)
                    return navigateDvdMenu(keyCode)
                else if (isLocked) {
                    overlayDelegate.showOverlayTimeout(Settings.videoHudDelay * 1000)
                } else if (!isShowing && !overlayDelegate.playlistContainer.isVisible() && !resizeDelegate.isShowing()) {
                    if (event.isAltPressed && event.isCtrlPressed) {
                        touchDelegate.seekDelta(300000)
                    } else if (event.isShiftPressed && event.isCtrlPressed) {
                        touchDelegate.seekDelta(30000)
                    } else if (event.isShiftPressed) {
                        touchDelegate.seekDelta(5000)
                    } else if (event.isCtrlPressed) {
                        touchDelegate.seekDelta(60000)
                    } else if (fov == 0f)
                        touchDelegate.seekDelta(Settings.videoDoubleTapJumpDelay * 1000)
                    else
                        service?.updateViewpoint(5f, 0f, 0f, 0f, false)
                    return true
                }
            }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_NUMPAD_8 -> {
                if (isNavMenu)
                    return navigateDvdMenu(keyCode)
                else if (isLocked) {
                    overlayDelegate.showOverlayTimeout(Settings.videoHudDelay * 1000)
                } else if (event.isCtrlPressed) {
                    volumeUp()
                    return true
                } else if (!isShowing && !overlayDelegate.playlistContainer.isVisible()) {
                    if (fov == 0f)
                        showAdvancedOptions()
                    else
                        service?.updateViewpoint(0f, -5f, 0f, 0f, false)
                    return true
                }
            }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_NUMPAD_2 -> {
                if (isNavMenu)
                    return navigateDvdMenu(keyCode)
                else if (isLocked) {
                    overlayDelegate.showOverlayTimeout(Settings.videoHudDelay * 1000)
                } else if (event.isCtrlPressed) {
                    volumeDown()
                    return true
                } else if (!isShowing && fov != 0f) {
                    service?.updateViewpoint(0f, 5f, 0f, 0f, false)
                    return true
                }
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_NUMPAD_5, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_ENTER -> {
                if (event.repeatCount > 0) return true
                if (isNavMenu)
                    return navigateDvdMenu(keyCode)
                else if (isLocked) {
                    overlayDelegate.showOverlayTimeout(Settings.videoHudDelay * 1000)
                } else {
                    if (!isShowing) overlayDelegate.showOverlay()
                    else doPlayPause()
                    return true
                }
            }
            KeyEvent.KEYCODE_J -> {
                delayDelegate.delayAudioOrSpu(delta = -50000L, delayState = IPlaybackSettingsController.DelayState.AUDIO)
                handler.removeMessages(HIDE_SETTINGS)
                handler.sendEmptyMessageDelayed(HIDE_SETTINGS, 4000L)
                return true
            }
            KeyEvent.KEYCODE_K -> {
                delayDelegate.showDelayControls()
                delayDelegate.delayAudioOrSpu(delta = 50000L, delayState = IPlaybackSettingsController.DelayState.AUDIO)
                handler.removeMessages(HIDE_SETTINGS)
                handler.sendEmptyMessageDelayed(HIDE_SETTINGS, 4000L)
                return true
            }
            KeyEvent.KEYCODE_G -> {
                delayDelegate.delayAudioOrSpu(delta = -50000L, delayState = IPlaybackSettingsController.DelayState.SUBS)
                handler.removeMessages(HIDE_SETTINGS)
                handler.sendEmptyMessageDelayed(HIDE_SETTINGS, 4000L)
                return true
            }
            KeyEvent.KEYCODE_T -> {
                overlayDelegate.showOverlay()
            }
            KeyEvent.KEYCODE_H -> {
                if (event.isCtrlPressed) {
                    overlayDelegate.showOverlay()
                } else {
                    delayDelegate.delayAudioOrSpu(delta = 50000L, delayState = IPlaybackSettingsController.DelayState.SUBS)
                    handler.removeMessages(HIDE_SETTINGS)
                    handler.sendEmptyMessageDelayed(HIDE_SETTINGS, 4000L)
                }
                return true
            }
            KeyEvent.KEYCODE_Z -> {
                resizeVideo()
                return true
            }
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                volumeDown()
                return true
            }
            KeyEvent.KEYCODE_VOLUME_UP -> {
                volumeUp()
                return true
            }
            KeyEvent.KEYCODE_CAPTIONS -> {
                onAudioSubClick(if (overlayDelegate.isHudBindingInitialized()) overlayDelegate.hudBinding.playerOverlayTracks else null)
                return true
            }
            KeyEvent.KEYCODE_C -> {
                resizeVideo()
                return true
            }
        }
        if (playerKeyListenerDelegate.onKeyDown(keyCode, event)) return true
        return super.onKeyDown(keyCode, event)
    }

    override fun showEqualizer() {
        val newFragment = EqualizerFragmentDialog()
        newFragment.onDismissListener = DialogInterface.OnDismissListener { overlayDelegate.dimStatusBar(true) }
        newFragment.show(supportFragmentManager, "equalizer")
    }

    override fun next() {
        if (service?.hasNext() == true) {
            service?.next()
            overlayDelegate.showInfo(getString(R.string.next), 1000)
            overlayDelegate.showOverlay()
        }
    }

    override fun previous() {
        service?.let { service ->
            service.previous(false)
            overlayDelegate.showInfo(getString(R.string.previous), 1000)
            overlayDelegate.showOverlay()
        }
    }

    override fun stop() {
        service?.let { service ->
            service.stop()
            overlayDelegate.showInfo(getString(R.string.stop), 1000)
        }
    }

    override fun seek(delta: Int) {
        touchDelegate.seekDelta(delta)
    }


    override fun togglePlayPause() {
        doPlayPause()
    }

    override fun increaseRate() {
        service?.increaseRate()
    }

    override fun decreaseRate() {
        service?.decreaseRate()
    }

    override fun resetRate() {
        service?.resetRate()
    }

    override fun bookmark() {
        bookmarkModel.addBookmark(this)
        UiTools.snackerConfirm(this, getString(R.string.bookmark_added), confirmMessage = R.string.show) {
            overlayDelegate.showOverlay()
            overlayDelegate.showBookmarks()
        }
    }

    fun onRepeatClick(v: View) {
        service?.let {
            val repeatMode = it.repeatType
            it.repeatType = when (repeatMode) {
                PlaybackStateCompat.REPEAT_MODE_NONE -> PlaybackStateCompat.REPEAT_MODE_ALL
                PlaybackStateCompat.REPEAT_MODE_ALL -> PlaybackStateCompat.REPEAT_MODE_ONE
                PlaybackStateCompat.REPEAT_MODE_ONE -> PlaybackStateCompat.REPEAT_MODE_NONE
                else -> PlaybackStateCompat.REPEAT_MODE_NONE
            }
            updateRepeatIcon()
        }
    }

    fun updateRepeatIcon() {
        if (!overlayDelegate.isHudBindingInitialized()) return
        service?.let {
            val icon = when (it.repeatType) {
                PlaybackStateCompat.REPEAT_MODE_ALL -> R.drawable.ic_repeat_all
                PlaybackStateCompat.REPEAT_MODE_ONE -> R.drawable.ic_repeat_one
                else -> R.drawable.ic_repeat
            }
            overlayDelegate.hudBinding.playerOverlayRepeat.setImageResource(icon)
        }
    }

    fun onIncognitoClick(@Suppress("UNUSED_PARAMETER") v: View) {
        val pm = service?.playlistManager ?: return
        // Redare de playlist izolat: acelasi buton = "Adauga in istoric" (proces paralel, nu atinge
        // redarea). In rest = incognito.
        if (pm.addToHistoryButtonMode()) pm.snapshotCurrentToHistory()
        else pm.toggleIncognitoTrack()
        updateIncognitoIcon()
    }

    // Dan: eticheta mica ("Adauga in istoric") deasupra butonului dreptunghi-cu-punct, la focus D-pad
    // in modul izolat. PopupWindow simplu, fara layout nou; se ascunde la pierderea focusului / click /
    // iesire din izolare / onDestroy.
    private var incognitoLabelPopup: android.widget.PopupWindow? = null

    private fun showIncognitoLabel(anchor: View) {
        hideIncognitoLabel()
        val label = TextView(this).apply {
            text = getString(R.string.dan_add_to_history)
            setTextColor(android.graphics.Color.WHITE)
            setBackgroundColor(0xE6000000.toInt())
            textSize = 12f
            val ph = (resources.displayMetrics.density * 8).toInt()
            val pv = (resources.displayMetrics.density * 4).toInt()
            setPadding(ph, pv, ph, pv)
        }
        label.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val w = label.measuredWidth
        val h = label.measuredHeight
        incognitoLabelPopup = android.widget.PopupWindow(label, w, h, false).apply {
            isClippingEnabled = false
            try { showAsDropDown(anchor, (anchor.width - w) / 2, -(anchor.height + h)) } catch (_: Exception) {}
        }
    }

    private fun hideIncognitoLabel() {
        incognitoLabelPopup?.dismiss()
        incognitoLabelPopup = null
    }

    fun updateIncognitoIcon() {
        if (!overlayDelegate.isHudBindingInitialized()) return
        val pm = service?.playlistManager
        val iv = overlayDelegate.hudBinding.playerOverlayIncognito
        val isolated = pm?.addToHistoryButtonMode() == true
        if (isolated) {
            iv.setImageResource(R.drawable.ic_dan_decouple)
            iv.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.white))
            iv.contentDescription = getString(R.string.dan_add_to_history)
            iv.setOnFocusChangeListener { v, hasFocus ->
                if (hasFocus && service?.playlistManager?.addToHistoryButtonMode() == true) showIncognitoLabel(v)
                else hideIncognitoLabel()
            }
            if (iv.isFocused) showIncognitoLabel(iv)
        } else {
            iv.setImageResource(R.drawable.ic_incognito_glasses)
            iv.contentDescription = getString(R.string.incognito_mode)
            iv.onFocusChangeListener = null
            hideIncognitoLabel()
            val active = pm?.isIncognitoTrack() == true
            iv.imageTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(this, if (active) R.color.grey500 else R.color.white))
        }
    }

    override fun isReady() = true

    // Directly managed here
    override fun isReadyForDirectional() = false

    override fun showAdvancedOptions() {
        if (optionsDelegate == null) service?.let {
            optionsDelegate = PlayerOptionsDelegate(this, it)
            optionsDelegate!!.setBookmarkClickedListener {
                lifecycleScope.launch { if (!showPinIfNeeded()) overlayDelegate.showBookmarks() else overlayDelegate.showOverlay() }
            }
        }
        optionsDelegate?.show()
        overlayDelegate.hideOverlay(fromUser = false, forceTalkback = true)
    }

    private fun volumeUp() {
        if (isMute) {
            updateMute()
        } else service?.let { service ->
            var volume = if (audiomanager.getStreamVolume(AudioManager.STREAM_MUSIC) < audioMax)
                audiomanager.getStreamVolume(AudioManager.STREAM_MUSIC) + 1
            else
                (service.volume.toFloat() * audioMax / 100 + 1).roundToInt()
            volume = volume.coerceAtLeast(0).coerceAtMost(audioMax * if (isAudioBoostEnabled) 2 else 1)
            setAudioVolume(volume)
        }
    }

    private fun volumeDown() {
        service?.let { service ->
            var vol = if (service.volume > 100)
                (((service.volume * audioMax).div(100)) - 1)
            else
                audiomanager.getStreamVolume(AudioManager.STREAM_MUSIC) - 1
            vol = vol.coerceAtLeast(0).coerceAtMost(audioMax * if (isAudioBoostEnabled) 2 else 1)
            originalVol = vol.toFloat()
            setAudioVolume(vol)
        }
    }

    internal fun navigateDvdMenu(keyCode: Int): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> {
                service?.navigate(MediaPlayer.Navigate.Up)
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                service?.navigate(MediaPlayer.Navigate.Down)
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                service?.navigate(MediaPlayer.Navigate.Left)
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                service?.navigate(MediaPlayer.Navigate.Right)
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_A -> {
                service?.navigate(MediaPlayer.Navigate.Activate)
                return true
            }
            else -> return false
        }
    }

    override fun update() {
        if (service == null || !overlayDelegate.isPlaylistAdapterInitialized()) return
        playlistModel?.update()
    }

    override fun onMediaEvent(event: IMedia.Event) {
        when (event.type) {
            IMedia.Event.ParsedChanged -> updateNavStatus()
            IMedia.Event.MetaChanged -> {
            }
        }
    }

    private var isSwitchingHW = false
    /**
     * Dan (2026-11-21): continutul cazului MediaPlayer.Event.Vout, mutat NESCHIMBAT intr-o functie
     * (inclusiv verificarea pe criterii de pixeli HW/SW - zona protejata, pragurile neatinse), ca sa
     * poata rula si la preluarea fara repornire din fereastra PIP ("Suprafata"), unde evenimentul
     * Vout nu mai vine - filmul pornit direct in PIP altfel n-ar mai trece niciodata prin verificare.
     */
    private fun onVoutEvent(service: PlaybackService, voutCount: Int) {
        updateNavStatus()
        updateHWButton()
        
        // Dan (2026-11-22): "Vout TRAP" (verificarea pe pixeli dupa vout + restart pe SW) SCOS.
        // Criteriile de redare pe pixeli se aplica acum in motor (mediacodec.c DanCriteriaWantsSW), la
        // deschiderea decodorului, cu codecul si dimensiunile reale - filmul porneste direct pe
        // decodorul corect. TRAP-ul folosea alta potrivire a numelui de codec (normalizeCodec pe
        // descrierea lunga VLC: VC-1 / WMV3 / VP8 ajungeau in Lista 3) si putea reporni gresit un film
        // pe care motorul il pusese corect pe HW. forceSW() ramane nefolosit.

        if (voutCount > 0) {
            try {
                service?.playlistManager?.player?.updateVideoAspectRatio()
            } catch (ignored: Exception) {}
            service.mediaplayer.updateVideoSurfaces()
            applyImageSettings()
            applyHwImageSettings()   // calea HW (modul dan_adjust); no-op daca motorul HW e OFF
        }
        if (menuIdx == -1)
            handleVout(voutCount)
        // Decoderul real poate fi cunoscut abia dupa primele cadre, sau se poate
        // schimba (MediaCodec esueaza -> avcodec) la scurt timp dupa Vout -> re-check.
        handler.postDelayed({ updateHWButton() }, 2500)
    }

    override fun onMediaPlayerEvent(event: MediaPlayer.Event) {
        service?.let { service ->
            when (event.type) {
                MediaPlayer.Event.Playing -> onPlaying()
                MediaPlayer.Event.Paused -> overlayDelegate.updateOverlayPausePlay()
                MediaPlayer.Event.Opening -> {
                    forcedTime = -1
                    updateIncognitoIcon()   // piesa/sesiune noua -> reevalueaza butonul incognito / adauga-in-istoric
                    lastVideoFilterStructure = null   // vout nou -> lantul de filtre trebuie re-aplicat
                    lastSharpenSigmaTenths = -1
                    imageCodecRetryCount = 0
                    lastDeinterlace = null
                    if (!subtitlesExtraPath.isNullOrEmpty()) {
                        service.addSubtitleTrack(subtitlesExtraPath!!, true)
                        subtitlesExtraPath = null
                    }
                    onOpening()
                }
                MediaPlayer.Event.Vout -> {
                    onVoutEvent(service, event.voutCount)
                }
                MediaPlayer.Event.ESAdded -> {
                    updateHWButton()
                    if (menuIdx == -1) {
                        val mw = service.currentMediaWrapper ?: return
                        if (event.esChangedType == IMedia.Track.Type.Audio) {
                            lifecycleScope.launch(Dispatchers.IO) {
                                val media = medialibrary.findMedia(mw)
                                var preferredTrack = "0"
                                val preferredAudioLang = settings.getString(KEY_AUDIO_PREFERRED_LANGUAGE, "")
                                if (!preferredAudioLang.isNullOrEmpty()) {
                                    /** ⚠️limitation: See [LocaleUtil] header comment */
                                    val allTracks = getCurrentMediaTracks()
                                    service.audioTracks?.iterator()?.let { audioTracks ->
                                        while (audioTracks.hasNext()) {
                                            val next = audioTracks.next()
                                            val realTrack = allTracks.find { it.id.toString() == next.getId() }
                                            if (LocaleUtil.getLocaleFromVLC(realTrack?.language
                                                            ?: "") == preferredAudioLang) {
                                                preferredTrack = next.getId()
                                                break
                                            }
                                        }
                                    }
                                }
                                val audioTrack = when (val savedTrack = media.getMetaString(MediaWrapper.META_AUDIOTRACK) ?: "0") {
                                    "0" -> preferredTrack
                                    else -> savedTrack
                                }
                                if (audioTrack != "0" || currentAudioTrack != "-2")
                                    service.setAudioTrack(audioTrack.toString())
                            }
                        } else if (event.esChangedType == IMedia.Track.Type.Text) {
                            // Dan (2026-11-23): alegerea AUTOMATA a subtitrarii (salvata -> limba
                            // preferata -> ultima pista / externa) s-a mutat in
                            // PlaylistManager.autoSelectSubtitle(), care asculta mereu (ecran
                            // intreg, PIP, pornire din Home) - aici ar fi rulat doar cu playerul
                            // deschis si ar fi ales de doua ori. Ramane doar subtitrarea adaugata
                            // MANUAL din meniu (addNextTrack): se selecteaza ultima pista.
                            if (addNextTrack) {
                                val allTracks = service.spuTracks
                                if (allTracks != null && allTracks.isNotEmpty()) service.setSpuTrack(allTracks[allTracks.size - 1].getId())
                                addNextTrack = false
                            }
                        }
                    }
                    if (menuIdx == -1 && event.esChangedType == IMedia.Track.Type.Video) {
                        handler.removeMessages(CHECK_VIDEO_TRACKS)
                        handler.sendEmptyMessageDelayed(CHECK_VIDEO_TRACKS, 1000)
                        lifecycleScope.launch(Dispatchers.IO) {
                            service.currentMediaWrapper?.let { mw ->
                                val media = medialibrary.findMedia(mw)
                                val videoTrack = media.getMetaString(MediaWrapper.META_VIDEOTRACK) ?: "0"
                                if (videoTrack != "0" && media.id != 0L) service.setVideoTrack(videoTrack)
                            }
                        }
                    }
                }
                MediaPlayer.Event.ESDeleted -> {
                    if (menuIdx == -1 && event.esChangedType == IMedia.Track.Type.Video) {
                        handler.removeMessages(CHECK_VIDEO_TRACKS)
                        handler.sendEmptyMessageDelayed(CHECK_VIDEO_TRACKS, 1000)
                    }
                }
                MediaPlayer.Event.ESSelected -> if (event.esChangedType == IMedia.Track.Type.Video) {
                    val vt = service.currentVideoTrack
                    if (vt != null)
                        fov = if (vt.getProjection() == IMedia.VideoTrack.Projection.Rectangular) 0f else DEFAULT_FOV
                    // codecul devine cunoscut aici -> re-rezolva deinterlace + sharpen per-codec.
                    // Daca .codec inca nu e populat, applyImageSettings() isi programeaza singur
                    // o re-incercare scurta (scheduleImageRetryUntilCodecKnown) - nu cade pe Generic.
                    applyImageSettings()
                    applyHwImageSettings()
                    updateHWButton()
                }
                MediaPlayer.Event.SeekableChanged -> overlayDelegate.updateSeekable(event.seekable)
                MediaPlayer.Event.PausableChanged -> overlayDelegate.updatePausable(event.pausable)
                MediaPlayer.Event.Buffering -> {
                    if (isPlaying) {
                        if (event.buffering == 100f)
                            stopLoading()
                        else if (!handler.hasMessages(LOADING_ANIMATION) && !isLoading
                                && (!::touchDelegate.isInitialized || !touchDelegate.isSeeking()) && !isDragging)
                            handler.sendEmptyMessageDelayed(LOADING_ANIMATION, LOADING_ANIMATION_DELAY.toLong())
                    }
                }
            }
        }
    }

    private var currentTracks: Pair<String, List<IMedia.Track>>? = null

    /**
     * Extract all the tracks from the current media
     * The tracks are also cached in [currentTracks] to avoid some native calls
     *
     * @return a list of [IMedia.Track]
     */
    private fun getCurrentMediaTracks():List<IMedia.Track> {

        service?.let { service ->
            val allTracks= ArrayList<IMedia.Track>()
            service.mediaplayer.media?.let { media ->
                if (currentTracks?.first == media.uri.toString()) return currentTracks!!.second
                allTracks.addAll(media.getAllTracks())
                currentTracks = Pair(media.uri.toString(), allTracks)
            }
            return allTracks
        }
        return listOf()
    }

    private fun onOpening() {
        isLoading = true
        updateHWButton()
        // Retine starea INAINTE de tryEarlyAutoPiP() - care sterge flagul la succes - ca sa
        // suprim overlay-ul corect indiferent daca intrarea rapida reuseste acum sau ramane
        // pentru o ancora mai tarzie (handleVout/onPlaying).
        val mw = service?.currentMediaWrapper
        val autoPiPWasArmed = mw != null && PlaylistManager.isAutoPiPArmed(mw.id)
        tryEarlyAutoPiP()
        // Nu arata overlay-ul (titlu/comenzi) de "se incarca" daca urmeaza sa intram automat in
        // PIP2 pentru media asta - altfel apare o clipa fereastra completa a playerului inainte
        // de tranzitia in PIP. Restul deschiderilor (fullscreen normal) raman neschimbate.
        if (!isSwitchingHW && !autoPiPWasArmed) overlayDelegate.showOverlay()
    }

    /**
     * PIP2, varianta rapida: incearca sa intre in PIP la MediaPlayer.Event.Opening (mult mai
     * devreme decat Vout/track rezolvat), fara aspect ratio - corectat automat mai tarziu de
     * codul deja existent din onPlaying() (linia ~1868, "if (isInPictureInPictureMode ...)
     * setPictureInPictureParams(...)"). Spre deosebire de incercarea buggy de azi (onResume,
     * inainte ca service sa fie garantat atasat), aici service e garantat non-null (suntem
     * in interiorul unui callback onMediaPlayerEvent). Daca esueaza vreo garda, cererea ramane
     * armata pentru ancorele mai tarzii (handleVout/onPlaying/onResume, cu switchToPopup()).
     */
    private fun tryEarlyAutoPiP() {
        val mw = service?.currentMediaWrapper ?: return
        if (!PlaylistManager.isAutoPiPArmed(mw.id)) return
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        // Motorul propriu (popup_force_legacy) nu foloseste aceasta ancora rapida (exista doar
        // ca sa intre in PIP REAL cat mai devreme, la Opening) - tryConsumeAutoPiP() (ancorele
        // de mai tarziu: Vout/onPlaying/onResume) il gestioneaza prin switchToPopup(), care e
        // deja independent de AndroidDevices.pipAllowed/hasPiP cand checkbox-ul e activ.
        if (Settings.getInstance(this).getBoolean(POPUP_FORCE_LEGACY, true)) return
        if (isBenchmark || isInPictureInPictureMode || !displayManager.isPrimary || isShowingDialog
                || !AndroidDevices.pipAllowed || !AndroidDevices.hasPiP || !AndroidUtil.isOOrLater
                || service?.hasRenderer() == true)
            return
        PlaylistManager.clearAutoPiP()
        PlaylistManager.markAutoPiPSession(mw.id)
        try {
            enterPictureInPictureMode(PictureInPictureParams.Builder().build())
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, e.message, e)
        }
    }

    private fun onPlaying() {
        val mw = service?.currentMediaWrapper ?: return
        danOpenedFromOutside = mw.hasFlag(MediaWrapper.MEDIA_DIRECT_NETWORK_OPEN) || mw.hasFlag(MediaWrapper.MEDIA_EXTERNAL_FALLBACK_OPEN)
        tryConsumeAutoPiP()
        if (danStreamInSystemPip()) danRecheckAudio()
        isPlaying = true
        overlayDelegate.hasPlaylist = service?.hasPlaylist() == true
        setPlaybackParameters()
        stopLoading()
        overlayDelegate.updateOverlayPausePlay()
        updateRepeatIcon()
        updateIncognitoIcon()
        updateNavStatus()
        updateHWButton()
        if (!mw.hasFlag(MediaWrapper.MEDIA_PAUSED) && Settings.videoHudDelay != -1)
            handler.sendEmptyMessageDelayed(FADE_OUT, Settings.videoHudDelay.toLong() * 1000)
        else {
            mw.removeFlags(MediaWrapper.MEDIA_PAUSED)
            wasPaused = false
        }
        setESTracks()
        if (overlayDelegate.isHudRightBindingInitialized() && (overlayDelegate.hudRightBinding.playerOverlayTitle.length() == 0 || PlaybackService.hasRenderer()))
            overlayDelegate.setTitle(mw.title)
        // Get possible subtitles
        observeDownloadedSubtitles()
        optionsDelegate?.setup()
        settings.edit { remove(VIDEO_PAUSED) }
        if (isInPictureInPictureMode && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val track = service?.playlistManager?.player?.mediaplayer?.getSelectedVideoTrack() ?: return
            val ar =
                Rational(track.getWidth().coerceAtMost((track.getHeight() * 2.39f).toInt()), track.getHeight())
            if (ar.isFinite && !ar.isZero) {
                setPictureInPictureParams(
                    PictureInPictureParams.Builder().setAspectRatio(ar).build()
                )
            }
        }
        if (tipsDelegate.currentTip != null) pause()

        //if possible, match display with content frame rate
        val preferMatchFrameRate =
            settings.getBoolean(KEY_VIDEO_MATCH_FRAME_RATE, false)
        if (preferMatchFrameRate) {
            val surfaceView = rootView?.findViewById<View>(R.id.surface_video) as SurfaceView
            FrameRateManager(this, service!!).matchFrameRate(surfaceView, window)
        }
        overlayDelegate.updatePlaybackSpeedChip()
    }

    private fun danStreamInSystemPip(): Boolean = AndroidUtil.isOOrLater && super.isInPictureInPictureMode()
            && service?.isPlayingPopup != true && service?.currentMediaWrapper?.let { PlaylistManager.danIsStream(it) } == true

    /** Dan (2026-12-25): radio pornit cu PIP-ul de sistem deschis - fara imagine -> fereastra se inchide, sunetul continua. */
    private fun danRecheckAudio() {
        handler.removeCallbacks(switchAudioRunnable)
        handler.postDelayed(switchAudioRunnable, 4000)
    }

    private fun handleVout(voutCount: Int) {
        handler.removeCallbacks(switchAudioRunnable)

        val vlcVout = service?.vout ?: return
        if (displayManager.isPrimary && vlcVout.areViewsAttached() && voutCount == 0) {
            handler.postDelayed(switchAudioRunnable, 4000)
        }

        if (voutCount > 0) {
            try {
                service?.playlistManager?.player?.updateVideoAspectRatio()
            } catch (ignored: Exception) {}
            tryConsumeAutoPiP()
            danStreamPipRatio()
        }
    }

    /** Dan (2026-12-25): stream intrat in PIP-ul de sistem inainte de imagine -> proportia reala (filmele o pun in onPlaying). */
    private fun danStreamPipRatio() {
        val mw = service?.currentMediaWrapper ?: return
        if (mw.type == MediaWrapper.TYPE_VIDEO || !danStreamInSystemPip()) return
        val track = service?.playlistManager?.player?.mediaplayer?.getSelectedVideoTrack() ?: return
        val w = track.getWidth()
        val h = track.getHeight()
        if (w <= 0 || h <= 0 || w.toFloat() / h !in 0.42f..2.39f) return
        setPictureInPictureParams(PictureInPictureParams.Builder().setAspectRatio(Rational(w, h)).build())
    }

    /**
     * PIP2 (video_action_switch == "4"): consuma cererea armata de MediaListActivity la
     * deschiderea unui video din Playlist, ca sa intre automat in PIP - reutilizeaza
     * switchToPopup() (aceeasi cale deja dovedita, folosita si de BACK/onUserLeaveHint), doar
     * declansata mai devreme. Idempotent si sigur de apelat din mai multe ancore (handleVout,
     * onPlaying, onResume) - cererea RAMANE armata (nu se sterge) pana cand switchToPopup() chiar
     * se apeleaza; daca precondiile esueaza la o ancora, urmatoarea ancora mai poate incerca.
     */
    /**
     * Dan (2026-12-01): motoarele "separat" (Setari -> PIP View): PIP-ul a fost inchis la trecerea SDR<->HDR si filmul adus
     * pe ecran intreg (afisajul se reface: HDR sau SDR, cum e filmul). Dupa 1,5 s (iesirea HDR/SDR anuntata) fereastra
     * PIP se redeschide pe drumul obisnuit (switchToPopup) - exact ce facea Dan manual cu telecomanda.
     */
    private fun danSepReturn() {
        if (!org.videolan.vlc.gui.video.PopupManager.danSepReturnToPip) return
        org.videolan.vlc.gui.video.PopupManager.danSepReturnToPip = false
        handler.postDelayed({
            org.videolan.vlc.gui.video.PopupManager.danSepCycling = false
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && service?.isPlaying == true) switchToPopup()
        }, 1500)
    }

    private fun tryConsumeAutoPiP() {
        val mw = service?.currentMediaWrapper ?: return
        if (!PlaylistManager.isAutoPiPArmed(mw.id)) return
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        // Motorul propriu (popup_force_legacy) e independent de AndroidDevices.pipAllowed.
        val forceLegacyAuto = Settings.getInstance(this).getBoolean(POPUP_FORCE_LEGACY, true)
        if (isInPictureInPictureMode || !displayManager.isPrimary || isShowingDialog
                || (!AndroidDevices.pipAllowed && !forceLegacyAuto) || service?.isPlaying != true || service?.hasRenderer() == true)
            return
        // Dan (2026-12-25): stream in PIP-ul de sistem - imaginea vine abia dupa cateva secunde, iar switchToPopup() cere
        // dimensiunea ei (altfel iese fara PIP). Se intra imediat, ca filmele; proportia se pune la primul Vout.
        if (!forceLegacyAuto && PlaylistManager.danStreamAutoPiPArmed(mw)
                && service?.playlistManager?.player?.mediaplayer?.getSelectedVideoTrack() == null) {
            tryEarlyAutoPiP()
            return
        }
        PlaylistManager.clearAutoPiP()
        PlaylistManager.markAutoPiPSession(mw.id)
        switchToPopup()
    }

    override fun recreate() {
        handler.removeCallbacks(switchAudioRunnable)
        super.recreate()
    }

    fun switchToAudioMode(showUI: Boolean) {
        if (service == null) return
        switchingView = true
        PlaylistManager.playingAsAudio = showUI
        // Show the MainActivity if it is not in background.
        if (showUI && intent.getBooleanExtra(FROM_EXTERNAL, false)) {
            val i = Intent().apply {
                setClassName(applicationContext, TV_AUDIOPLAYER_ACTIVITY)
            }
            startActivity(i)
        } else if (PlaylistManager.autoPiPPlaylistSession && settings.getBoolean(POPUP_FORCE_LEGACY, true)
                && Permissions.canDrawOverlays(this)) {
            pendingAudioPopup = true
        }
        exitOK()
    }

    override fun isInPictureInPictureMode(): Boolean {
        return service?.isInPiPMode?.value == true
    }

    override fun setPictureInPictureParams(params: PictureInPictureParams) {
        try {
            super.setPictureInPictureParams(params)
        } catch (e: IllegalArgumentException) {
            if (BuildConfig.DEBUG) throw e
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode)
        if (isInPictureInPictureMode) overlayDelegate.hideOverlay(true)
        service?.isInPiPMode?.value = isInPictureInPictureMode
        service?.mediaplayer?.updateVideoSurfaces()
    }

    internal fun sendMouseEvent(action: Int, x: Int, y: Int) {
        service?.vout?.sendMouseEvent(action, 0, x, y)
    }

    /**
     * show/hide the overlay
     */

    override fun onTouchEvent(event: MotionEvent): Boolean {
        return service != null && touchDelegate.onTouchEvent(event)
    }

    internal fun updateViewpoint(yaw: Float, pitch: Float, fov: Float): Boolean {
        return service?.updateViewpoint(yaw, pitch, 0f, fov, false) == true
    }

    internal fun initAudioVolume() = service?.let { service ->
        if (service.volume <= 100) {
            volume = audiomanager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat()
            originalVol = audiomanager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat()
        } else {
            volume = service.volume.toFloat() * audioMax / 100
        }
    }

    //Toast that appears only once
    fun displayWarningToast() {
        warningToast?.cancel()
        warningToast = Toast.makeText(application, R.string.audio_boost_warning, Toast.LENGTH_SHORT).apply {
            setGravity(Gravity.LEFT or Gravity.BOTTOM, 16.dp, 0)
            show()
        }
    }

    internal fun setAudioVolume(volume: Int) {
        var vol = volume
        if (AndroidUtil.isNougatOrLater && (vol <= 0) xor isMute) {
            mute(!isMute)
            return  //Android N+ throws "SecurityException: Not allowed to change Do Not Disturb state"
        }

        /* Since android 4.3, the safe volume warning dialog is displayed only with the FLAG_SHOW_UI flag.
         * We don't want to always show the default UI volume, so show it only when volume is not set. */
        service?.let { service ->
            if (vol <= audioMax) {
                service.setVolume(100)
                if (vol != audiomanager.getStreamVolume(AudioManager.STREAM_MUSIC)) {
                    try {
                        audiomanager.setStreamVolume(AudioManager.STREAM_MUSIC, vol, 0)
                        // High Volume warning can block volume setting
                        if (audiomanager.getStreamVolume(AudioManager.STREAM_MUSIC) != vol)
                            audiomanager.setStreamVolume(AudioManager.STREAM_MUSIC, vol, AudioManager.FLAG_SHOW_UI)
                    } catch (ignored: RuntimeException) {
                    }
                    //Some device won't allow us to change volume
                }
                vol = (vol * 100 / audioMax.toFloat()).roundToInt()
            } else {
                vol = (vol * 100 / audioMax.toFloat()).roundToInt()
                service.setVolume(vol.toFloat().roundToInt())
            }
            overlayDelegate.showVolumeBar(vol)
            volSave = service.volume
        }
    }

    private fun mute(mute: Boolean) {
        service?.let { service ->
            isMute = mute
            if (isMute) volSave = service.volume
            service.setVolume(if (isMute) 0 else volSave)
        }
    }

    private fun updateMute() {
        mute(!isMute)
        overlayDelegate.showInfo(if (isMute) R.string.sound_off else R.string.sound_on, 1000)
    }

    internal fun changeBrightness(delta: Float) {
        // Estimate and adjust Brightness
        val lp = window.attributes
        var brightness = (lp.screenBrightness + delta).coerceIn(0.01f, 1f)
        setWindowBrightness(brightness)
        brightness = (brightness * 100).roundToInt().toFloat()
        overlayDelegate.showBrightnessBar(brightness.toInt())
    }

    private fun setWindowBrightness(brightness: Float) {
        val lp = window.attributes
        lp.screenBrightness = brightness
        // Set Brightness
        window.attributes = lp
    }

    open fun onAudioSubClick(anchor: View?) {
        overlayDelegate.showTracks()
        overlayDelegate.hideOverlay(false)
    }

    private val ctxReceiver: CtxActionReceiver = object : CtxActionReceiver {
        override fun onCtxAction(position: Int, option: ContextOption) {
            if (position in 0 until overlayDelegate.playlistAdapter.itemCount) when (option) {
                CTX_ADD_TO_PLAYLIST -> {
                    val mw = overlayDelegate.playlistAdapter.getItem(position)
                    addToPlaylist(listOf(mw))
                }
                CTX_REMOVE_FROM_PLAYLIST -> service?.run {
                    remove(position)
                }
                CTX_STOP_AFTER_THIS -> {
                    val pos = if (playlistModel?.service?.playlistManager?.stopAfter != position) position else -1
                    playlistModel?.stopAfter(pos)
                    overlayDelegate.playlistAdapter.stopAfter = pos
                }
                CTX_GO_TO_ALBUM -> {
                    val i = Intent(this@VideoPlayerActivity, HeaderMediaListActivity::class.java)
                    i.putExtra(AudioBrowserFragment.TAG_ITEM, overlayDelegate.playlistAdapter.getItem(position).album)
                    startActivity(i)
                }
                CTX_GO_TO_ARTIST -> lifecycleScope.launch(Dispatchers.IO) {
                    val artist = overlayDelegate.playlistAdapter.getItem(position).artist
                    val i = Intent(this@VideoPlayerActivity, SecondaryActivity::class.java)
                    i.putExtra(SecondaryActivity.KEY_FRAGMENT, SecondaryActivity.ALBUMS_SONGS)
                    i.putExtra(AudioBrowserFragment.TAG_ITEM, artist)
                    i.putExtra(ARTIST_FROM_ALBUM, true)
                    i.flags = i.flags or Intent.FLAG_ACTIVITY_NO_HISTORY
                    startActivity(i)
                }
                CTX_FAV_ADD, CTX_FAV_REMOVE -> lifecycleScope.launch {
                    overlayDelegate.playlistAdapter.getItem(position).isFavorite = option == CTX_FAV_ADD
                    overlayDelegate.playlistAdapter.notifyItemChanged(position)
                }
                CTX_SHARE -> lifecycleScope.launch { share(overlayDelegate.playlistAdapter.getItem(position)) }
                else -> {}
            }
        }
    }

    override fun onPopupMenu(view: View, position: Int, item: MediaWrapper?) {
        val flags = FlagSet(ContextOption::class.java).apply {
            addAll(CTX_REMOVE_FROM_PLAYLIST, CTX_STOP_AFTER_THIS)
            if (item?.uri?.scheme != "content") addAll(CTX_ADD_TO_PLAYLIST,  CTX_SHARE)
            if (item?.album != null) add(CTX_GO_TO_ALBUM)
            if (item?.artist != null) add(CTX_GO_TO_ARTIST)
            if (item?.isFavorite == true) add(CTX_FAV_REMOVE) else add(CTX_FAV_ADD)
        }
        showContext(this, ctxReceiver, position, item, flags)
    }

    override fun getLifeCycle() = this.lifecycle

    override fun onSelectionSet(position: Int) = overlayDelegate.playlist.scrollToPosition(position)

    override fun playItem(position: Int, item: MediaWrapper) {
        service?.saveMediaMeta()
        service?.playlistManager?.getMedia(position)
        service?.playlistManager?.getMediaList()?.let {
            if (it[position] == item)  service?.playIndex(position)
            else {
                for ((index, media) in it.withIndex()) if (item == media) {
                    service?.playIndex(index)
                }
            }
        }
        overlayDelegate.togglePlaylist()
    }

    fun jump (forward:Boolean, long: Boolean) {
        val jumpDelay = if (long) Settings.videoLongJumpDelay else Settings.videoJumpDelay
        val delay = if (forward) jumpDelay * 1000 else -(jumpDelay * 1000)
        touchDelegate.seekDelta(if (LocaleUtil.isRtl()) -delay  else delay)
    }

    override fun onClick(v: View) {
        when (v.id) {
            R.id.orientation_toggle -> toggleOrientationLock()
            R.id.playlist_toggle -> overlayDelegate.togglePlaylist()
            R.id.player_overlay_forward -> {
                jump(forward = true, long = false)
                overlayDelegate.showOverlay()
            }
            R.id.player_overlay_rewind -> {
                jump(forward = false, long = false)
                overlayDelegate.showOverlay()
            }
            R.id.ab_repeat_add_marker -> service?.playlistManager?.setABRepeatValue(
                service?.playlistManager?.getCurrentMedia(), overlayDelegate.hudBinding.playerOverlaySeekbar.progress.toLong())
            R.id.ab_repeat_reset -> service?.playlistManager?.resetABRepeatValues(service?.playlistManager?.getCurrentMedia())
            R.id.ab_repeat_stop -> {
                service?.playlistManager?.resetABRepeatValues(service?.playlistManager?.getCurrentMedia())
                service?.playlistManager?.clearABRepeat()
            }
            R.id.player_overlay_navmenu -> showNavMenu()
            R.id.player_overlay_length, R.id.player_overlay_time -> toggleTimeDisplay()
            R.id.video_renderer -> if (supportFragmentManager.findFragmentByTag("renderers") == null)
                RenderersDialog().show(supportFragmentManager, "renderers")
            R.id.video_secondary_display -> {
                clone = displayManager.isSecondary
                recreate()
            }
            R.id.playback_speed_quick_action -> {
                val newFragment = PlaybackSpeedDialog.newInstance()
                newFragment.onDismissListener = DialogInterface.OnDismissListener { overlayDelegate.dimStatusBar(true) }
                newFragment.show(supportFragmentManager, "playback_speed")
                overlayDelegate.hideOverlay(false)
            }
            R.id.sleep_quick_action -> {
                val newFragment = SleepTimerDialog.newInstance()
                newFragment.onDismissListener = DialogInterface.OnDismissListener { overlayDelegate.dimStatusBar(true) }
                newFragment.show(supportFragmentManager, "time")
                overlayDelegate.hideOverlay(false)
            }
            R.id.audio_delay_quick_action -> {
                delayDelegate.showAudioDelaySetting()
                overlayDelegate.hideOverlay(false)
            }
            R.id.spu_delay_quick_action -> {
                delayDelegate.showSubsDelaySetting()
                overlayDelegate.hideOverlay(false)
            }
            R.id.player_screenshot -> {
                overlayDelegate.hideOverlay(false)
                takeScreenshot()
            }
            R.id.player_hw_sw_toggle -> toggleHW()
            R.id.orientation_quick_action -> {
                overlayDelegate.nextOrientation()
            }
            R.id.player_overlay_title_warning -> {
                val snackbar = UiTools.snackerMessageInfinite(this, getString(R.string.player_title_fd_warning))
                snackbar?.setAction(R.string.ok) {
                    snackbar.dismiss()
                }
                snackbar?.show()
            }
        }
    }

    override fun onLongClick(v: View): Boolean {
        when (v.id) {
            R.id.orientation_toggle -> {
                orientationDelegate.displayOrientation()
                return true
            }
            R.id.player_overlay_forward -> {
                jump(forward = true, long = true)
                return true
            }
            R.id.player_overlay_rewind -> {
                jump(forward = false, long = true)
                return true
            }
        }
        return false
    }

    fun toggleTimeDisplay() {
        sDisplayRemainingTime = !sDisplayRemainingTime
        overlayDelegate.showOverlay()
        settings.putSingle(KEY_REMAINING_TIME_DISPLAY, sDisplayRemainingTime)
    }

    fun toggleLock() {
        if (isLocked)
            overlayDelegate.unlockScreen()
        else
            overlayDelegate.lockScreen()
        overlayDelegate.updateRendererVisibility()
    }

    override fun onStorageAccessGranted() {
        handler.sendEmptyMessage(START_PLAYBACK)
    }

    private fun showNavMenu() {
        if (menuIdx >= 0) service?.titleIdx = menuIdx
    }

    fun doPlayPause() {
        if (service?.isPausable != true) return
        if (service?.isPlaying == true) {
            overlayDelegate.showOverlayTimeout(OVERLAY_INFINITE)
            pause()
        } else {
            if (Settings.videoHudDelay != -1) handler.sendEmptyMessageDelayed(FADE_OUT, 5000L)
            play()
        }
    }

    fun seek(position: Long, fromUser: Boolean = false) {
        service?.let { seek(position, it.length, fromUser) }
    }

    fun seek(position: Long, fromUser: Boolean = false, fast:Boolean = false) {
        service?.let { seek(position, it.length, fromUser, fast) }
    }

    internal fun seek(position: Long, length: Long, fromUser: Boolean = false, fast:Boolean = false) {
        service?.let { service ->
            forcedTime = position
            lastTime = service.getTime()
            service.seek(position, length.toDouble(), fromUser, fast)
            service.playlistManager.player.updateProgress(position)
        }
    }

    fun resizeVideo() = resizeDelegate.resizeVideo()

    fun forceSW() {
        val service = service ?: return
        val mw = service.currentMediaWrapper ?: return
        isSwitchingHW = true

        // Force SW state
        mw.addFlags(MediaWrapper.MEDIA_NO_HWACCEL)
        mw.removeFlags(0x800)
        // Dan (2026-11-22): NU se mai salveaza META_FORCE_SW aici - forceSW() e apelat doar de
        // "Vout TRAP" (decizie AUTOMATA a criteriilor, acum plasa de siguranta; decizia normala e in
        // motor), iar o decizie automata nu e o alegere a utilizatorului. Butonul (toggleHW) salveaza.
        // overlayDelegate.showInfo("Software Decoding (Enforced)", 1000)
        if (overlayDelegate.isHudBindingInitialized()) overlayDelegate.hudBinding.playerHwSwToggle.text = "SW"

        // Restart playback
        val currentTime = this.time
        isPlaying = false
        stopLoading()

        lifecycleScope.launch {
            handler.removeMessages(FADE_OUT)
            service.mediaplayer.stop()
            // Dan (2026-11-24): oprire reala -> "Suprafata" face strat nou la reatasare
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) DanSurfaceLayer.onPlaybackStopped()
            service.mediaplayer.detachViews()
            mw.time = currentTime
            // Reload the full playlist (not just this single item) so next()/prev()
            // keep working after an HW->SW switch mid-playlist - mw already carries
            // MEDIA_NO_HWACCEL and is the same instance living in this list.
            PlaylistManager.danSkipStreamAutoPiPOnce = true   // Dan (2026-12-25): stream pe ecran intreg - ramane acolo
            service.load(service.playlistManager.getMediaList(), service.playlistManager.currentIndex)
            videoLayout?.let {
                attachVideoLayout(service.mediaplayer, it)
            }
            delay(800)
            updateHWButton()
            isSwitchingHW = false
            overlayDelegate.showOverlay()
        }
    }

    fun toggleHW() {
        isSwitchingHW = true
        val service = service ?: return
        val mw = service.currentMediaWrapper ?: return
        
        // Starea CURENTA = decoderul REAL (ce ruleaza efectiv acum), nu flag-ul de intentie.
        var isHW = realDecoderIsHW() ?: !mw.hasFlag(MediaWrapper.MEDIA_NO_HWACCEL)
        val prefs = Settings.getInstance(this)
        val hwPref = try {
            Integer.parseInt(prefs.getString(KEY_HARDWARE_ACCELERATION, "-1")!!)
        } catch (e: NumberFormatException) { -1 }

        if (hwPref == 0) isHW = false
        // Force HW flag check
        if (mw.hasFlag(0x800)) isHW = true

        // Toggle logic
        if (isHW) {
            // Switch to SW
            mw.addFlags(MediaWrapper.MEDIA_NO_HWACCEL)
            mw.removeFlags(0x800)
            // overlayDelegate.showInfo("Software Decoding", 1000)
            overlayDelegate.hudBinding.playerHwSwToggle.text = "SW"
        } else {
            // Switch to HW
            mw.removeFlags(MediaWrapper.MEDIA_NO_HWACCEL)
            mw.addFlags(0x800)
            // overlayDelegate.showInfo("Hardware Decoding", 1000)
            overlayDelegate.hudBinding.playerHwSwToggle.text = "HW"
        }
        // Dan: memoreaza alegerea pentru data viitoare cand se deschide acest media (vezi
        // PlaylistManager.playIndex()). isHW de mai sus e starea DINAINTE de comutare - daca era
        // HW, tocmai am comutat pe SW (si invers), deci noua stare "SW fortat" = isHW (vechi).
        service.playlistManager.setForceSW(isHW)

        // Save state before restart
        val currentTime = this.time
        
        // Reset playback states to avoid UI deadlock (e.g. isLoading blocking touch)
        isPlaying = false
        stopLoading()
        
        // Brute force restart: close and reopen to avoid frame freeze
        lifecycleScope.launch {
            // Cancel any pending fade out immediately
            handler.removeMessages(FADE_OUT)

            service.mediaplayer.stop()
            // Dan (2026-11-24): oprire reala -> "Suprafata" face strat nou la reatasare
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) DanSurfaceLayer.onPlaybackStopped()
            service.mediaplayer.detachViews()
            mw.time = currentTime

            // Restart COMPLET: instanta LibVLC + MediaPlayer. Doar asa se elibereaza
            // AWindowHandler / conexiunea ANativeWindow a Surface-ului partajat SI se aplica
            // libOptions noi (--vout). Fara asta, cand gles2 e fortat ("Setari imagine HW" /
            // meniul SDR), comutarea SW->HW esueaza: gles2 nu poate prelua Surface-ul conectat
            // "CPU" de vout-ul android_display anterior (EGL_BAD_ALLOC -> cascada -> MediaCodec
            // inchis -> fallback SW, deci butonul "refuza HW").
            VLCInstance.restart()
            service.playlistManager.player.restart()   // MediaPlayer nou pe instanta noua
            PlaylistManager.danSkipStreamAutoPiPOnce = true   // Dan (2026-12-25): stream pe ecran intreg - ramane acolo

            // Reincarca la pozitia salvata (playIndex -> getStartTime -> mw.time). Reincarca TOATA
            // lista (nu doar mw) - ca forceSW() - altfel comutarea HW/SW la mijlocul unui playlist
            // (izolat sau normal) trunchiaza lista la 1 element: prev/next mor si piesa iese din
            // izolare -> intra in istoric ca redare independenta. mw e deja list[currentIndex].
            service.load(service.playlistManager.getMediaList(), service.playlistManager.currentIndex)

            // Re-attach views (pe noul MediaPlayer).
            videoLayout?.let {
                attachVideoLayout(service.mediaplayer, it)
            }

            // Wait a bit for the engine to start and events to fire
            delay(800)
            updateHWButton()
            isSwitchingHW = false
            overlayDelegate.showOverlay()
        }
    }

    /**
     * AXIOMA 6 (Tema/CITESTE BUILD.md): butonul HW/SW arata MEREU decoderul REAL folosit in
     * acel moment, nu decizia/intentia din VLCOptions. Sursa de adevar = modulul de decodare
     * efectiv raportat de libVLC (reflecta si fallback-urile MediaCodec -> avcodec).
     * NU inlocui asta cu flag-ul MEDIA_NO_HWACCEL / effectiveHW. Vezi feedback-ul din memorie.
     */
    // Dan (2026-12-13): decodorul real aflat pe un fir separat (DanDecoderState) - intrebarea directa bloca interfata
    // la derulare pe SW (ANR). Cand vine raspunsul nou, butonul se reimprospateaza singur.
    // Cheia = playerul CONCRET + filmul: la comutarea HW/SW playerul se recreeaza -> cheie noua -> starea veche nu se mai
    // citeste (pana vine raspunsul nou se foloseste ce a cerut butonul).
    fun realDecoderIsHW(): Boolean? = when (org.videolan.vlc.util.DanDecoderState.get(service?.mediaplayer,
            "${System.identityHashCode(service?.mediaplayer)}|${service?.currentMediaWrapper?.uri}") {
                updateHWButton()
                // Dan (2026-12-13, regresie Nr.131): la comutarea HW<->SW a ACELUIASI film memoria arata cateva clipe decodorul
                // vechi -> setarile de imagine golisera lantul SW (claritatea pierduta). Cand se afla decodorul real, se reaplica.
                applyImageSettings()
                applyHwImageSettings()
            }?.lowercase()) {
        null -> null                                  // video inca neinitializat
        // Dan (2026-12-09): + dan_pip_sdr (copia hardware a mediacodec: PIP SDR 2 / SDR 3 / garda PIP SDR) - altfel butonul
        // il credea software si "nu comuta" (incerca HW pe un film deja pe HW)
        "mediacodec", "omxil", "mediacodec_ndk", "iomx", "dan_pip_sdr" -> true
        else -> false                                 // avcodec / dav1d / etc = software
    }

    fun updateHWButton() {
        if (!overlayDelegate.isHudBindingInitialized()) return
        val service = service ?: return
        val mw = service.currentMediaWrapper ?: return

        // Decoderul REAL. Fallback pe flag DOAR cat timp decoderul nu e inca pornit.
        val isHW = realDecoderIsHW() ?: !mw.hasFlag(MediaWrapper.MEDIA_NO_HWACCEL)

        overlayDelegate.hudBinding.playerHwSwToggle.text = if (isHW) "HW" else "SW"
        overlayDelegate.hudBinding.playerHwSwToggle.visibility = View.VISIBLE
    }

    fun displayResize() = resizeDelegate.displayResize()

    private fun showTitle() {
        if (isNavMenu) return

        var visibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        var navbar = View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        navbar = navbar or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION

        if (AndroidDevices.hasNavBar) visibility = visibility or navbar
        window.decorView.systemUiVisibility = visibility
    }

    private fun setESTracks() {
        if (lastAudioTrack >= "-1") {
            service?.setAudioTrack(lastAudioTrack)
            lastAudioTrack = "-2"
        }
        if (lastSpuTrack >=" -1") {
            service?.setSpuTrack(lastSpuTrack)
            lastSpuTrack = "-2"
        }
    }

    /**
     *
     */
    fun play() {
        service?.play()
        rootView?.run { keepScreenOn = true }
    }

    /**
     *
     */
    private fun pause() {
        service?.pause()
        rootView?.run { keepScreenOn = false }
    }


    /**
     * External extras:
     * - position (long) - position of the video to start with (in ms)
     * - subtitles_location (String) - location of a subtitles file to load
     * - from_start (boolean) - Whether playback should start from start or from resume point
     * - title (String) - video title, will be guessed from file if not set.
     */
    @SuppressLint("SdCardPath")
    @TargetApi(12)
    protected open fun loadMedia(fromStart: Boolean = false, forceUsingNew:Boolean = false) {
        if (fromStart) {
            askResume = false
            intent.putExtra(PLAY_EXTRA_FROM_START, fromStart)
        }
        service?.let { service ->
            isPlaying = false
            var title: String? = null
            var fromStart = settings.getString(KEY_VIDEO_CONFIRM_RESUME, "0") == "1"
            var itemTitle: String? = null
            var positionInPlaylist = -1
            var directNetworkOpen = false
            var externalFallbackOpen = false
            val intent = intent
            val extras = intent.extras
            var startTime = 0L
            val currentMedia = service.currentMediaWrapper
            val hasMedia = currentMedia != null
            val isPlaying = service.isPlaying
            /*
         * If the activity has been paused by pressing the power button, then
         * pressing it again will show the lock screen.
         * But onResume will also be called, even if vlc-android is still in
         * the background.
         * To workaround this, pause playback if the lockscreen is displayed.
         */
            val km = applicationContext.getSystemService<KeyguardManager>()!!
            if (km.inKeyguardRestrictedInputMode())
                wasPaused = true
            if (wasPaused && BuildConfig.DEBUG)
                Log.d(TAG, "Video was previously paused, resuming in paused mode")
            intent.data?.let {
                val translatedPath = try {
                    FileUtils.getPathFromURI(it)
                } catch (e: IllegalStateException) {
                    ""
                }
                videoUri = if (translatedPath.isNotEmpty()) translatedPath.toUri() else it
            }
            if (extras != null) {
                if (intent.hasExtra(PLAY_EXTRA_ITEM_LOCATION)) {
                    videoUri = extras.parcelable(PLAY_EXTRA_ITEM_LOCATION)
                    intent.removeExtra(PLAY_EXTRA_ITEM_LOCATION)
                }
                fromStart = fromStart or extras.getBoolean(PLAY_EXTRA_FROM_START, false)
                // Consume fromStart option after first use to prevent
                // restarting again when playback is paused.
                intent.putExtra(PLAY_EXTRA_FROM_START, false)
                askResume = askResume and !fromStart
                startTime = if (fromStart) 0L else extras.getLong(PLAY_EXTRA_START_TIME) // position passed in by intent (ms)
                if (!fromStart && startTime == 0L) {
                    startTime = extras.getInt(PLAY_EXTRA_START_TIME).toLong()
                }
                positionInPlaylist = extras.getInt(PLAY_EXTRA_OPENED_POSITION, -1)
                directNetworkOpen = directNetworkOpen or extras.getBoolean(FROM_DIRECT_NETWORK_OPEN, false)
                // Same false-positive isVideoPlaying self-relaunch (see PlaylistManager.playIndex)
                // affects ANY fresh external open, not just the DNO-fallback case this flag was
                // originally introduced for - a plain FROM_EXTERNAL open also has its video
                // surface attached by this same bootstrap before playIndex()'s first call.
                externalFallbackOpen = externalFallbackOpen or extras.getBoolean(FROM_EXTERNAL_FALLBACK_OPEN, false) or extras.getBoolean(FROM_EXTERNAL, false)

                subtitlesExtraPath = extras.getString(PLAY_EXTRA_SUBTITLES_LOCATION)
                if (!subtitlesExtraPath.isNullOrEmpty()) service.addSubtitleTrack(subtitlesExtraPath!!, true)
                if (intent.hasExtra(PLAY_EXTRA_ITEM_TITLE))
                    itemTitle = extras.getString(PLAY_EXTRA_ITEM_TITLE)
            }
            val restorePlayback = hasMedia && currentMedia?.uri == videoUri
            if (startTime == 0L && savedTime > 0L && restorePlayback) startTime = savedTime

            var openedMedia: MediaWrapper? = null
            val resumePlaylist = service.isValidIndex(positionInPlaylist)
            val continueplayback = isPlaying && (restorePlayback || positionInPlaylist == service.currentMediaPosition)
            if (resumePlaylist) {
                // Provided externally from AudioService
                if (BuildConfig.DEBUG) Log.v(TAG, "Continuing playback from PlaybackService at index $positionInPlaylist")
                // Dan (ANALIZA PLAYLIST, punctul 1, 2026-09-24): accesor punctual, nu mai indexeaza
                // in lista intreaga expusa (`service.media`) - vezi PlaybackService.getMediaAt().
                openedMedia = service.getMediaAt(positionInPlaylist) ?: return
                itemTitle = openedMedia.title
                overlayDelegate.updateSeekable(service.isSeekable)
                overlayDelegate.updatePausable(service.isPausable)
            }
            if (videoUri != null) {
                var uri = videoUri ?: return
                var media: MediaWrapper? = null
                if (!continueplayback) {
                    if (!resumePlaylist) {
                        // restore last position
                        media = medialibrary.getMedia(uri)
                        if (media == null && uri.scheme == "file" &&
                                uri.path?.startsWith("/sdcard") == true) {
                            uri = FileUtils.convertLocalUri(uri)
                            videoUri = uri
                            media = medialibrary.getMedia(uri)
                        }
                    } else media = openedMedia
                    if (media != null) {
                        // in media library

                        lastAudioTrack = media.audioTrack.toString()
                        lastSpuTrack = media.spuTrack.toString()
                    } else if (!fromStart) {
                        // not in media library
                            val rTime = settings.getLong(VIDEO_RESUME_TIME, -1L)
                            val lastUri = settings.getString(VIDEO_RESUME_URI, "")
                            if (rTime > 0 && service.currentMediaLocation == lastUri) {
                                    settings.putSingle(VIDEO_RESUME_TIME, -1L)
                                    startTime = rTime
                            }
                    }
                }

                // Start playback & seek
                /* prepare playback */
                val medialoaded = media != null
                if (!medialoaded) media = if (hasMedia && !forceUsingNew) currentMedia else MLServiceLocator.getAbstractMediaWrapper(uri)
                itemTitle?.let { media?.title = Uri.decode(it) }
                if (wasPaused) media?.addFlags(MediaWrapper.MEDIA_PAUSED)
                if (intent.hasExtra(PLAY_DISABLE_HARDWARE)) media?.addFlags(MediaWrapper.MEDIA_NO_HWACCEL)
                media!!.removeFlags(MediaWrapper.MEDIA_FORCE_AUDIO)
                media.addFlags(MediaWrapper.MEDIA_VIDEO)
                if (fromStart) media.addFlags(MediaWrapper.MEDIA_FROM_START)
                if (directNetworkOpen) media.addFlags(MediaWrapper.MEDIA_DIRECT_NETWORK_OPEN)
                if (externalFallbackOpen) media.addFlags(MediaWrapper.MEDIA_EXTERNAL_FALLBACK_OPEN)

                // Set resume point
                if (!continueplayback && !fromStart) {
                    if (startTime <= 0L && media.time > 0L) startTime = media.time
                    if (startTime > 0L) service.saveStartTime(startTime)
                }

                // Handle playback
                if (org.videolan.tools.DanDiag.ENABLED) Log.i(TAG, "DIAG loadMedia: resumePlaylist=$resumePlaylist continueplayback=$continueplayback positionInPlaylist=$positionInPlaylist service.currentMediaPosition=${service.currentMediaPosition} service.isPlaying=${service.isPlaying} restorePlayback=$restorePlayback videoUri=$videoUri action=${intent.action}")
                if (resumePlaylist) {
                    if (continueplayback || layerContinuePlayback) {
                        if (org.videolan.tools.DanDiag.ENABLED) Log.i(TAG, "DIAG loadMedia: branch=continueplayback(flush+onPlaying)")
                        // Dan (2026-11-20): pe strat (revenire din PIP) fara flush() - fara salt pe loc
                        // Dan (2026-12-12): PIP SDR cu "Fara tranzitie" -> salt la cadrul-cheie si la revenire (imaginea vine
                        // repede); fara bifa pe PIP SDR -> fara salt (sunetul continuu). Celelalte moduri - ca inainte.
                        val danJump = PopupManager.danPipSdrJump(this@VideoPlayerActivity)
                        if (displayManager.isPrimary && danJump == null && !layerContinuePlayback && !service.danFundalKept) service.flush()
                        val viaLayer = layerContinuePlayback
                        layerContinuePlayback = false
                        onPlaying()
                        // Dan (2026-11-21): preluat de pe strat - Vout nu mai vine, ruleaza o data ce face el
                        if (viaLayer && service.videoTracksCount > 0) onVoutEvent(service, 1)
                    } else {
                        if (org.videolan.tools.DanDiag.ENABLED) Log.i(TAG, "DIAG loadMedia: branch=service.playIndex($positionInPlaylist)")
                        service.playIndex(positionInPlaylist)
                    }
                } else {
                    if (org.videolan.tools.DanDiag.ENABLED) Log.w(TAG, "DIAG loadMedia: branch=service.load(media) - SINGLE ITEM, uri=${media.uri} - this replaces the current playlist!")
                    service.load(media)
                }

                // Get the title
                if (itemTitle == null && "content" != uri.scheme) title = uri.lastPathSegment
            } else if (service.hasMedia() && (!displayManager.isPrimary || layerContinuePlayback)) {
                val viaLayer = layerContinuePlayback
                layerContinuePlayback = false
                onPlaying()
                // Dan (2026-11-21): preluat de pe strat - Vout nu mai vine, ruleaza o data ce face el
                if (viaLayer && service.videoTracksCount > 0) onVoutEvent(service, 1)
            } else if (service.hasMedia()) {
                // Dan (2026-11-24): Intent gol ("Acum se reda" - ex. OK apasat a doua oara cat filmul
                // inca se deschide) cu un film DEJA in serviciu: se continua filmul curent. Inainte
                // se ajungea la loadLastPlaylist(), care inlocuia lista curenta cu ultimul playlist
                // salvat - se deschidea alt film decat cel ales (dovedit pe Mi box, 24.11 03:02).
                // Daca filmul inca se deschide, evenimentul normal de pornire face restul.
                // Dan (2026-12-27): film pe pauza (din PIP sau oprit de "Protectie blocare interfata") - pornirea nu mai vine,
                // deci meniurile se fac acum; altfel ecranul ramanea in "se incarca" si ignora tastele
                if (service.isPlaying || service.isPaused || service.mediaplayer.danIsFilmBlocked()) onPlaying()
            } else {
                service.loadLastPlaylist(PLAYLIST_TYPE_ALL)
            }
            if (itemTitle != null) title = itemTitle
            if (overlayDelegate.isHudRightBindingInitialized()) {
                overlayDelegate.setTitle(title)
            }

            if (wasPaused) {
                // XXX: Workaround to update the seekbar position
                forcedTime = startTime
                forcedTime = -1
                overlayDelegate.showOverlay(true)
            }
            enableSubs()
        }
    }

    private fun enableSubs() {
        videoUri?.let {
            val lastPath = it.lastPathSegment ?: return
            overlayDelegate.enableSubs = (lastPath.isNotEmpty() && !lastPath.endsWith(".ts") && !lastPath.endsWith(".m2ts")
                    && !lastPath.endsWith(".TS") && !lastPath.endsWith(".M2TS"))
        }
    }

    private fun removeDownloadedSubtitlesObserver() {
        downloadedSubtitleLiveData?.removeObserver(downloadedSubtitleObserver)
        downloadedSubtitleLiveData = null
    }

    private fun observeDownloadedSubtitles() {
        service?.let { service ->
            val uri = service.currentMediaWrapper?.uri ?: return
            val path = uri.path ?: return
            if (previousMediaPath == null || path != previousMediaPath) {
                previousMediaPath = path
                removeDownloadedSubtitlesObserver()
                downloadedSubtitleLiveData = ExternalSubRepository.getInstance(this).getDownloadedSubtitles(uri).apply {
                    observe(this@VideoPlayerActivity, downloadedSubtitleObserver)
                }
            }
        }
    }

    @TargetApi(Build.VERSION_CODES.JELLY_BEAN_MR2)
    fun getScreenOrientation(mode: PlayerOrientationMode): Int {
        return if (!mode.locked) {
            if (VlcMigrationHelper.isJellyBeanMR2OrLater)
                ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
            else
                ActivityInfo.SCREEN_ORIENTATION_SENSOR
        } else {
            mode.orientation
        }
    }

    private fun getOrientationForLock(): Int {
        val wm = applicationContext.getSystemService<WindowManager>()!!
        val display = wm.defaultDisplay
        val rot = screenRotation
        /*
         * Since getRotation() returns the screen's "natural" orientation,
         * which is not guaranteed to be SCREEN_ORIENTATION_PORTRAIT,
         * we have to invert the SCREEN_ORIENTATION value if it is "naturally"
         * landscape.
         */
        var defaultWide = display.width > display.height
        if (rot == Surface.ROTATION_90 || rot == Surface.ROTATION_270)
            defaultWide = !defaultWide
        return if (defaultWide) {
            when (rot) {
                Surface.ROTATION_0 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                Surface.ROTATION_90 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                Surface.ROTATION_180 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                Surface.ROTATION_270 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                else -> 0
            }
        } else {
            when (rot) {
                Surface.ROTATION_0 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                Surface.ROTATION_90 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                Surface.ROTATION_180 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                Surface.ROTATION_270 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                else -> 0
            }
        }
    }

    private fun showConfirmResumeDialog(confirmation: WaitConfirmation) {
        if (isFinishing) return
        if (isInPictureInPictureMode) {
            lifecycleScope.launch { service?.playlistManager?.playIndex(confirmation.index, confirmation.flags, forceResume = true) }
            return
        }
        service?.pause()
        PlaybackService.waitConfirmation.postValue(confirmation.title)
        val inflater = this.layoutInflater
        val dialogView = inflater.inflate(R.layout.dialog_video_resume, null)
        val resumeAllCheck = dialogView.findViewById<CheckBox>(R.id.video_resume_checkbox)
        alertDialog = AlertDialog.Builder(this@VideoPlayerActivity)
                .setTitle(confirmation.title)
                .setView(dialogView)
                .setPositiveButton(R.string.resume) { _, _ ->
                    if (resumeAllCheck.isChecked) service?.playlistManager?.videoResumeStatus = ResumeStatus.ALWAYS
                    lifecycleScope.launch { service?.playlistManager?.playIndex(confirmation.index, confirmation.flags, forceResume = true) }
                }
                .setNegativeButton(R.string.no) { _, _ ->
                    if (resumeAllCheck.isChecked) service?.playlistManager?.videoResumeStatus = ResumeStatus.NEVER
                    lifecycleScope.launch { service?.playlistManager?.playIndex(confirmation.index, confirmation.flags, forceRestart = true) }
                }
                .setOnDismissListener {
                    currentConfirmationDialog = null
                    PlaybackService.waitConfirmation.postValue(null)
                }
                .create().apply {
                    setCancelable(false)
                    setOnKeyListener { dialog, keyCode, _ ->
                        if (keyCode == KeyEvent.KEYCODE_BACK) {
                            dialog.dismiss()
                            finish()
                            true
                        } else false
                    }
                currentConfirmationDialog = this
                    show()
                }
    }

    fun toggleOrientationLock() {
        orientationMode.locked = !orientationMode.locked
        orientationMode.orientation = getOrientationForLock()

        requestedOrientation = getScreenOrientation(orientationMode)
        if (orientationMode.locked) settings.putSingle(LAST_LOCK_ORIENTATION, requestedOrientation)
        overlayDelegate.updateOrientationIcon()
    }

    private fun toggleBtDelay(connected: Boolean) {
        service?.setAudioDelay(if (connected) settings.getLong(KEY_BLUETOOTH_DELAY, 0) else 0L)
    }

    fun setOrientation(value: Int) {
        if (BuildConfig.DEBUG) Log.d(this::class.java.simpleName, "setOrientation: $value")
        if (value == -1) {
            if (orientationMode.locked) toggleOrientationLock()
            return
        }
        orientationMode.locked = true
        orientationMode.orientation = value
        requestedOrientation = value
        if (BuildConfig.DEBUG) Log.d(this::class.java.simpleName, "setOrientation requestedOrientation: $requestedOrientation")
        overlayDelegate.updateOrientationIcon()
    }

    /**
     * Start the video loading animation.
     */
    private fun startLoading() {
        // Dan (2026-09-27): garda NU se mai pune pe isLoading. Steagul acela e pus deja de
        // onOpening() (linia 2022), care il foloseste doar ca sa blocheze atingerile cat timp se
        // deschide - fara sa arate nimic. Deci, la orice deschidere, startLoading() gasea steagul
        // pus si iesea din prima linie: indicatorul nu pornea NICIODATA, si aveai impresia ca
        // programul s-a blocat. Dovedit pe aparat: "startLoading isLoading=true view=true".
        // Garda adevarata e daca vederea e deja pe ecran.
        if (loadingImageView?.visibility == View.VISIBLE) return
        isLoading = true
        val anim = AnimationSet(true)
        // Dan (2026-11-21): sens orar (arc fara varf de sageata)
        val rotate = RotateAnimation(0f, 360f, Animation.RELATIVE_TO_SELF, 0.5f, Animation.RELATIVE_TO_SELF, 0.5f)
        rotate.duration = 800
        rotate.interpolator = DecelerateInterpolator()
        rotate.repeatCount = RotateAnimation.INFINITE
        anim.addAnimation(rotate)
        loadingImageView.setVisible()
        loadingImageView?.startAnimation(anim)
    }

    /**
     * Stop the video loading animation.
     */
    private fun stopLoading() {
        handler.removeMessages(LOADING_ANIMATION)
        if (!isLoading) return
        isLoading = false
        loadingImageView.setInvisible()
        loadingImageView?.clearAnimation()
    }

    fun onClickDismissTips(@Suppress("UNUSED_PARAMETER") v: View) {
        tipsDelegate.close()
    }

    fun onClickNextTips(@Suppress("UNUSED_PARAMETER") v: View?) {
        tipsDelegate.next()
    }

    fun updateNavStatus() {
        if (service == null) return
        menuIdx = -1
        lifecycleScope.launchWhenStarted {
            val titles = withContext(Dispatchers.IO) { service?.titles }
            if (isFinishing) return@launchWhenStarted
            isNavMenu = false
            if (titles != null) {
                val currentIdx = service?.titleIdx ?: return@launchWhenStarted
                for (i in titles.indices) {
                    val title = titles[i]
                    if (title.isMenu) {
                        menuIdx = i
                        break
                    }
                }
                val interactive = service?.mediaplayer?.let {
                    try {
                        (it.titles[it.title])?.isInteractive == true
                    } catch (e: NullPointerException) {
                        false
                    }
                } == true
                isNavMenu = menuIdx == currentIdx || interactive
            }

            if (isNavMenu) {
                /*
                         * Keep the overlay hidden in order to have touch events directly
                         * transmitted to navigation handling.
                         */
                overlayDelegate.hideOverlay(false)
            } else if (menuIdx != -1) setESTracks()

            if (overlayDelegate.isHudRightBindingInitialized()) overlayDelegate.hudRightBinding.playerOverlayNavmenu.setVisibility(if (menuIdx >= 0) View.VISIBLE else View.GONE)
            supportInvalidateOptionsMenu()
        }
    }

    open fun onServiceChanged(service: PlaybackService?) {
        if (service != null) {
            // Dan (2026-12-30): TV, "Deschide" din panou cu adresa ramasa de la un film, dar acum merge o melodie -> playerul audio.
            // INAINTE de legarea serviciului: playerul video se inchide fara sa atinga redarea sau fereastra PIP
            if (intent.getBooleanExtra(FROM_EXTERNAL, false) && !intent.hasExtra(PLAY_EXTRA_ITEM_LOCATION) && intent.data == null
                    && this.service == null && service.danTvSong() && service.danOpenFullScreen(enteredWithAppInBackground)) {
                finish()
                return
            }
            this.service = service
            // Dan: stabilizare Bug 1 / Obiectiv 41 - service.isInPiPMode (LiveData custom) poate
            // ramane agatat pe true daca Activity-ul anterior a fost distrus fara sa apuce sa-l
            // reseteze in onStop() (vezi garda isInteractive de-a colo). O instanta noua, chiar
            // conectata la service, nu poate fi INCA in PIP real decat daca super.isInPictureInPictureMode()
            // (starea reala de sistem, nu override-ul din aceasta clasa) confirma asta - deci corectam
            // DOAR spre false, niciodata spre true, ca sa nu inventam o stare noua.
            // Dan (2026-11-20): "Suprafata (Surface)" - linia de mai jos inchide fereastra PIP
            // (observatorul din PopupManager). Daca VLC e pe strat, mutarea se armeaza INAINTE, ca
            // fereastra sa se inchida fara sa dezlege VLC (deschidere din "Redare in curs"/playlist).
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && service.isPlayingPopup
                    && DanSurfaceLayer.isEnabled(this) && DanSurfaceLayer.voutOnLayer)
                DanSurfaceLayer.beginHandoff(service.videoTracksCount > 0)
            if (!super.isInPictureInPictureMode()) service.isInPiPMode.value = false
            // Dan (2026-12-30): TV, filmul din "fundal" (meniul PIP) a ajuns pe ecran intreg, oricum ar fi fost deschis (panoul
            // sistemului porneste direct playerul) -> "doar sunet" se termina; altfel la reluare pornea fara imagine (rama goala)
            if (AndroidDevices.isTv && service.playlistManager.danPipMinimized) service.playlistManager.danEndMinimized()
            if (savedMediaList != null && service.currentMediaWrapper == null) {
                service.append(savedMediaList!!, savedMediaIndex)
                savedMediaList = null
            }
            //We may not have the permission to access files
            if (!switchingView)
                handler.sendEmptyMessage(START_PLAYBACK)
            switchingView = false
            handler.post {
                // delay mediaplayer loading, prevent ANR
                if (service.volume > 100 && !isAudioBoostEnabled) service.setVolume(100)
                if (volSave > 100 && service.volume != volSave) service.setVolume(volSave)
            }
            service.addCallback(this)
            service.playlistManager.waitForConfirmation.observe(this, resumeDialogObserver)
            //if (isTalkbackIsEnabled()) overlayDelegate.showOverlayTimeout(OVERLAY_INFINITE)
        } else if (this.service != null) {
            this.service?.removeCallback(this)
            this.service?.playlistManager?.waitForConfirmation?.removeObserver(resumeDialogObserver)
            this.service = null
            handler.sendEmptyMessage(AUDIO_SERVICE_CONNECTION_FAILED)
            removeDownloadedSubtitlesObserver()
            previousMediaPath = null
        }
    }

    /**
     * Callback called when a Control setting has been changed in the advanced options
     */
    /** Called when a single "Setări imagine" filter preference changes while the player is visible. */
    fun applyImageSetting(@Suppress("UNUSED_PARAMETER") key: String) = applyImageSettings()

    /**
     * Push the current "Setări imagine" filter state (adjust: brightness/contrast/saturation/
     * gamma/hue; plus gradfun, postproc and sharpen) to the running video output, live, through
     * libvlc's adjust API and the generic video-filter enable/param API. This never restarts playback and never
     * touches decoder / hardware-acceleration / vout selection — it only manages the vout filter
     * chain. No-op when there is no player yet.
     *
     * On hardware-decoded frames rendered directly to the surface (opaque), these CPU filters
     * cannot run and this has no visible effect. That is an accepted limitation: we do NOT force
     * a decode-path change (e.g. disabling direct rendering) to make them work.
     */
    // Semnatura STRUCTURALA a lantului de filtre interactive (doar numele filtrelor, fara
    // parametri). O schimbare aici => reconstructie de lant; un simplu update de sigma NU.
    private var lastVideoFilterStructure: String? = null
    // Ultima valoare sharpen-sigma impinsa, in zecimi (0..20). -1 = niciuna inca.
    private var lastSharpenSigmaTenths: Int = -1
    // Cate re-incercari s-au facut asteptand ca .codec sa devina disponibil (dupa Opening).
    private var imageCodecRetryCount: Int = 0

    /** Dan (2026-12-13): playerul pe care s-a pus ultima data lantul de filtre SW. */
    private var lastFilterMp: MediaPlayer? = null

    fun applyImageSettings() {
        val mp = service?.mediaplayer ?: return
        // Dan (2026-12-13, ZONA PROTEJATA - regresie "claritatea SW se pierde la comutarea HW/SW"): comutarea face un player
        // NOU (VLCInstance.restart + player.restart). Lantul (claritate etc.) e pe player; memoria "lant deja pus" era a
        // celui vechi -> pe cel nou nu se mai punea. Player schimbat = memoria se sterge, lantul se pune din nou.
        if (mp !== lastFilterMp) {
            lastFilterMp = mp
            lastVideoFilterStructure = null
            lastSharpenSigmaTenths = -1
        }
        // Deinterlace-ul se stabileste PRIMUL (lant static, ruleaza inaintea filtrelor
        // interactive gen sharpen). No-op daca nu e (SW && MPEG-2).
        applyDeinterlaceSetting()

        // Dan (2026-12-27): peste 1080p functiile de imagine nu se aplica (lantul ramas de la filmul anterior se goleste)
        val danOver = service?.currentVideoTrack?.let { org.videolan.vlc.util.DanImagePush.overImageLimit(settings, it.getWidth(), it.getHeight()) } ?: false
        val adjustOn = !danOver && settings.getBoolean(KEY_VIDEO_FILTER_ADJUST, false)
        val gradfunOn = !danOver && settings.getBoolean(KEY_VIDEO_FILTER_GRADFUN, false)
        val postprocOn = !danOver && settings.getBoolean(KEY_VIDEO_FILTER_POSTPROC, false)

        val rawCodec = service?.mediaplayer?.currentVideoTrack?.codec
        val sharpen = if (danOver) false to 0 else resolveSharpen(rawCodec)   // null => codecul NU e cunoscut inca
        // Algoritm claritate SW: "sigma" (Laplacian VLC, implicit) sau "unsharp" (LumaSharpen -
        // unsharp mask uniform pe luma, linear aproximat). Comutatorul e in "Setari imagine SW -> Claritate".
        val unsharp = (settings.getString(KEY_SHARPEN_ALGO, "sigma") ?: "sigma") == "unsharp"

        // Sharpen: valoarea reala daca stim codecul; altfel PASTRAM starea curenta din lant
        // (nu modificam setarea) si programam o re-incercare pana devine disponibil codecul.
        val sharpenOn: Boolean
        val sharpenTenths: Int
        if (sharpen != null) {
            sharpenOn = sharpen.first
            sharpenTenths = sharpen.second
            imageCodecRetryCount = 0
        } else {
            sharpenOn = lastVideoFilterStructure?.split(":")?.contains("sharpen") == true
            sharpenTenths = if (lastSharpenSigmaTenths >= 0) lastSharpenSigmaTenths else 10
            scheduleImageRetryUntilCodecKnown()
        }

        // Semnatura structurala (nume de filtre, fara parametri).
        val structure = buildList {
            if (adjustOn) add("adjust")
            if (gradfunOn) add("gradfun")
            if (postprocOn) add("postproc")
            // Algoritmul e in semnatura: schimbarea sigma<->unsharp => reconstructie de lant
            // (mode-ul se trimite doar prin string-ul lantului, nu e o variabila live).
            if (sharpenOn) add(if (unsharp) "sharpen-unsharp" else "sharpen")
        }.joinToString(":")

        // Filtrele video CPU (adjust/gradfun/postproc/sharpen) NU se pot atasa pe calea HW
        // opaque (ANDROID_OPAQUE) - incercarea produce spam "Failed to create video filter 'adjust'".
        // Pe HW claritatea/reglajele merg prin motorul separat "dan_adjust" (setVideoFilterFloat),
        // nu prin lantul de filtre. Decoderul REAL (nu intentia) e sursa de adevar - vezi AXIOMA 6.
        val hwDecoder = realDecoderIsHW()
        if (hwDecoder == true) {
            if (lastVideoFilterStructure != null && lastVideoFilterStructure != "") {
                mp.setVideoFilters("")   // goleste un lant ramas de la un fisier SW anterior
                org.videolan.vlc.util.DanSwChainState.note("${System.identityHashCode(mp)}|${service?.currentMediaWrapper?.uri}", "")   // Dan (2026-12-23): vazut si de PIP
            }
            lastVideoFilterStructure = ""
        } else if (hwDecoder == false && structure != lastVideoFilterStructure) {
            lastVideoFilterStructure = structure
            // Lantul REAL, cu sigma inclus direct in string -> filtrul sharpen se naste cu
            // valoarea corecta, niciodata pe default-ul modulului (0.05). Fara race intre
            // setVideoFilters() si setVideoFilterFloat().
            // Sigma: slider 0..20 -> sigma 0.00..0.60 (pas 0.03), param "sigma". Unsharp: slider
            // 0..20 -> amount 0.0..4.0 (pas 0.20), param nativ SEPARAT "ls" (nu atinge "sigma").
            // Ambele string-uri locale-safe (fara Locale in format).
            val chainWithParams = buildList {
                if (adjustOn) add("adjust")
                if (gradfunOn) add("gradfun")
                if (postprocOn) add("postproc")
                if (sharpenOn) {
                    if (unsharp) {
                        val milli = sharpenTenths * UNSHARP_STEP_MILLI   // 0..4000
                        add("sharpen{ls=${milli / 1000}.${(milli % 1000).toString().padStart(3, '0')},mode=1}")
                    } else {
                        val swSigmaMilli = sharpenTenths * SW_SHARPEN_STEP_MILLI   // 0..600
                        add("sharpen{sigma=0.${swSigmaMilli.toString().padStart(3, '0')}}")
                    }
                }
            }.joinToString(":")
            mp.setVideoFilters(chainWithParams)
            org.videolan.vlc.util.DanSwChainState.note("${System.identityHashCode(mp)}|${service?.currentMediaWrapper?.uri}", chainWithParams)   // Dan (2026-12-23): vazut si de PIP
            if (sharpenOn) lastSharpenSigmaTenths = sharpenTenths
        } else if (hwDecoder == false && sharpenOn && sharpenTenths != lastSharpenSigmaTenths) {
            // Structura neschimbata (filtrul exista deja) -> update LIVE, fara reconstructie de
            // lant (folosit si de glisarea sliderului). Sigma -> "sharpen-sigma"; LumaSharpen ->
            // optiunea nativa separata "sharpen-ls".
            if (unsharp)
                mp.setVideoFilterFloat("sharpen-ls", sharpenTenths * UNSHARP_STEP)
            else
                mp.setVideoFilterFloat("sharpen-sigma", sharpenTenths * SW_SHARPEN_STEP)
            lastSharpenSigmaTenths = sharpenTenths
        }

        // hwDecoder == null -> decoderul inca nu e pornit; nu atingem lantul, retry-ul existent reincearca

        // Adjust: variabile ISCOMMAND -> live pe vout-ul care ruleaza, nu depind de codec.
        // Doar pe SW (filtrul CPU "adjust" nu exista pe calea HW opaque).
        if (adjustOn && hwDecoder == false) {
            mp.setVideoAdjustFloat(MediaPlayer.VideoAdjust.Contrast, settings.getInt(KEY_IMAGE_ADJUST_CONTRAST, 100) / 100f)
            mp.setVideoAdjustFloat(MediaPlayer.VideoAdjust.Brightness, settings.getInt(KEY_IMAGE_ADJUST_BRIGHTNESS, 100) / 100f)
            mp.setVideoAdjustFloat(MediaPlayer.VideoAdjust.Saturation, settings.getInt(KEY_IMAGE_ADJUST_SATURATION, 100) / 100f)
            mp.setVideoAdjustFloat(MediaPlayer.VideoAdjust.Gamma, (settings.getInt(KEY_IMAGE_ADJUST_GAMMA, 100) / 100f).coerceAtLeast(0.01f))
            // Preference stores hue as 0..360 (0 = neutral); libvlc's adjust filter wants -180..+180.
            val hueRaw = settings.getInt(KEY_IMAGE_ADJUST_HUE, 0)
            mp.setVideoAdjustFloat(MediaPlayer.VideoAdjust.Hue, if (hueRaw > 180) (hueRaw - 360).toFloat() else hueRaw.toFloat())
        }
    }

    /**
     * Codecul pistei video poate sa nu fie inca disponibil in prima fractiune de secunda
     * (ESSelected/Vout pot sosi cu i_codec inca 0). Re-incearca scurt, pana devine cunoscut;
     * NU trateaza "necunoscut" ca "Generic". Plafonat, ca sa nu ruleze la nesfarsit.
     */
    private fun scheduleImageRetryUntilCodecKnown() {
        if (imageCodecRetryCount >= 12) return   // ~3.6s; dupa asta codecul chiar nu vine
        imageCodecRetryCount++
        handler.removeMessages(RE_APPLY_IMAGE)
        handler.sendEmptyMessageDelayed(RE_APPLY_IMAGE, 300)
    }

    /**
     * "Setari imagine HW": impinge parametrii catre modulul glconv "dan_adjust" (calea HW
     * opaca / gles2), prin variabilele --dan-hw-* (ISCOMMAND). Modulul le citeste per cadru
     * (var_InheritFloat) -> aplicare live. Complet SEPARAT de applyImageSettings() (calea SW).
     * Conventie preferinte: 0..200 (100 = neutru); hue 0..360.
     *
     * Cei 5 parametri de reglaj imagine se aplica DOAR cand motorul HW ("hw_image_engine")
     * e pornit. Claritatea HW are propria bifa ("hw_video_filter_sharpen") si merge INDEPENDENT
     * de motorul imagine (VLCOptions incarca dan_adjust si pentru masterul de claritate).
     */
    fun applyHwImageSettings() {
        val mp = service?.mediaplayer ?: return
        val engineOn = settings.getBoolean(KEY_HW_IMAGE_ENGINE, false)
        if (engineOn) {
            mp.setVideoFilterFloat("dan-hw-brightness", settings.getInt(KEY_HW_IMAGE_BRIGHTNESS, 100) / 100f)
            mp.setVideoFilterFloat("dan-hw-contrast",   settings.getInt(KEY_HW_IMAGE_CONTRAST, 100) / 100f)
            mp.setVideoFilterFloat("dan-hw-saturation", settings.getInt(KEY_HW_IMAGE_SATURATION, 100) / 100f)
            mp.setVideoFilterFloat("dan-hw-gamma", (settings.getInt(KEY_HW_IMAGE_GAMMA, 100) / 100f).coerceAtLeast(0.01f))
            // Preference: hue 0..360 (0 = neutru); modulul vrea grade -180..+180.
            val hueRaw = settings.getInt(KEY_HW_IMAGE_HUE, 0)
            mp.setVideoFilterFloat("dan-hw-hue", (if (hueRaw > 180) hueRaw - 360 else hueRaw).toFloat())
        }
        // Claritate HW per-codec: rezolvata in Kotlin (unde se stie codecul), modulul primeste
        // un singur numar. Aceeasi detectie + logica ca "Setari imagine SW".
        // Algoritm: "sigma" (5-tap Laplacian in shader) sau "unsharp" (LumaSharpen - unsharp
        // uniform pe luma, linear aproximat). uSharpenMode in shader; comutatorul e in
        // "Setari imagine HW -> Claritate".
        // Scara Sigma: slider 0..20 -> 0.0..6.0 (pas 0.3), var "dan-hw-sharpen-sigma".
        // LumaSharpen: 0..20 -> 0.0..4.0 (pas 0.20), var nativa SEPARATA "dan-hw-sharpen-ls".
        val hwUnsharp = (settings.getString(KEY_HW_SHARPEN_ALGO, "sigma") ?: "sigma") == "unsharp"
        mp.setVideoFilterFloat("dan-hw-sharpen-mode", if (hwUnsharp) 1f else 0f)
        val hwSharpenTenths = resolveHwSharpen(service?.mediaplayer?.currentVideoTrack?.codec)
        if (hwSharpenTenths != null) {
            if (hwUnsharp) {
                mp.setVideoFilterFloat("dan-hw-sharpen-ls", hwSharpenTenths * UNSHARP_STEP)
                mp.setVideoFilterFloat("dan-hw-sharpen-sigma", 0f)
            } else {
                mp.setVideoFilterFloat("dan-hw-sharpen-sigma", hwSharpenTenths * HW_SHARPEN_STEP)
                mp.setVideoFilterFloat("dan-hw-sharpen-ls", 0f)
            }
        }
    }

    /**
     * Claritate HW pentru codecul curent (paralel cu [resolveSharpen] de la SW):
     *  - master `hw_video_filter_sharpen` debifat -> 0 (oprit pentru ORICE codec)
     *  - MPEG-1/2 -> `hw_sharpen_mpeg2_sigma`; MPEG-4 -> `hw_sharpen_mpeg4_sigma`
     *  - alt codec cunoscut -> generic `hw_image_sharpen`
     *  - 0 = oprit pentru codecul respectiv
     * @return sigma in zecimi 0..20, sau `null` daca codecul NU e inca cunoscut (apelantul
     *   asteapta; `RE_APPLY_IMAGE` deja programat de applyImageSettings re-apeleaza).
     */
    private fun resolveHwSharpen(codec: String?): Int? {
        if (codec.isNullOrBlank()) return null
        if (!settings.getBoolean(KEY_HW_VIDEO_FILTER_SHARPEN, false)) return 0
        val group = danSharpenGroup(codec)
        val generic = settings.getInt(KEY_HW_IMAGE_SHARPEN, 10).coerceIn(0, 20)
        // Dan (2026-12-13): pragul "Maxim <rezolutie>" al codecului - peste el, claritate 0 (shader-ul sare blocul).
        if (!danSharpenUnderMax("hw_sharpen_${group ?: "generic"}_max")) return 0
        return when (group) {
            null -> generic
            "mpeg2", "mpeg4" -> settings.getInt("hw_sharpen_${group}_sigma", 5).coerceIn(0, 20)
            else -> settings.getInt("hw_sharpen_${group}_sigma", generic).coerceIn(0, 20)   // nesetat = ca inainte (generic)
        }
    }

    /** Dan (2026-12-13): grupul de claritate al codecului (slider propriu); null = generic. */
    private fun danSharpenGroup(codec: String): String? =
        when (org.videolan.resources.util.CodecHardwareManager.normalizeCodec(codec)) {
            "mpeg2video" -> "mpeg2"
            "mpeg4" -> "mpeg4"
            "h264" -> "h264"
            "hevc" -> "hevc"
            "av1" -> "av1"
            "vp9" -> "vp9"
            else -> null
        }

    /** Dan (2026-12-13): "Maxim <rezolutie>" - filmul are cel mult atatia pixeli (latime x inaltime vizibile)?
     *  Dan (2026-12-27): cel mult 1080p - aceeasi regula ca in PIP (DanImagePush.sharpenUnderMax). */
    private fun danSharpenUnderMax(key: String): Boolean =
        org.videolan.vlc.util.DanImagePush.sharpenUnderMax(settings, key,
                service?.currentVideoTrack?.let { it.getWidth().toLong() * it.getHeight().toLong() })

    /**
     * Rezolva sharpen pentru codecul curent:
     *  - MPEG-1/2 -> `sharpen_mpeg2_sigma` (zecimi 0..20); 0 = oprit pt MPEG-1/2
     *  - MPEG-4   -> `sharpen_mpeg4_sigma` (zecimi 0..20); 0 = oprit pt MPEG-4
     *  - alt codec cunoscut -> setarea generica (video_filter_sharpen / image_sharpen_sigma)
     * @return (activat, sigma in zecimi 0..20) sau `null` daca codecul NU e inca cunoscut
     *   (apelantul trebuie sa astepte, NU sa aplice Generic).
     */
    private fun resolveSharpen(codec: String?): Pair<Boolean, Int>? {
        if (codec.isNullOrBlank()) return null   // codec necunoscut inca -> amana
        // Comutatorul generic "video_filter_sharpen" e MASTER: debifat => sharpen oprit
        // pentru ORICE codec (generic + MPEG-4 + MPEG-1/2).
        if (!settings.getBoolean(KEY_VIDEO_FILTER_SHARPEN, false)) return false to 0
        val group = danSharpenGroup(codec)
        val generic = settings.getInt(KEY_IMAGE_SHARPEN_SIGMA, 10).coerceIn(0, 20)
        // Dan (2026-12-13): pragul "Maxim <rezolutie>" al codecului. Peste el: fara claritate. Daca filtrul e deja in lant
        // (filmul a trecut peste prag in timpul redarii) ramane, cu tarie 0 - fara refacerea lantului (fara sacadare).
        if (!danSharpenUnderMax("sharpen_${group ?: "generic"}_max")) {
            val inChain = lastVideoFilterStructure?.split(":")?.any { it.startsWith("sharpen") } == true
            return inChain to 0
        }
        val t = when (group) {
            null -> generic
            "mpeg2", "mpeg4" -> settings.getInt("sharpen_${group}_sigma", 5).coerceIn(0, 20)   // valoare proprie; 0 = oprit doar pt codecul asta
            else -> settings.getInt("sharpen_${group}_sigma", generic).coerceIn(0, 20)   // nesetat = ca inainte (generic)
        }
        return (t > 0) to t
    }

    /**
     * "Deîntrețesere (Software)" din Criterii Accelerare Hardware. Se aplică LIVE prin
     * libvlc_video_set_deinterlace (deinterlace=1 + mod, forțat, ignoră auto-detecția), gated pe
     * (decodare SW && codec MPEG-1/2) — restul conținutului rămâne pe auto-deinterlace-ul VLC.
     * Fallback-uri identice cu VLCOptions (false / "bob") -> fără schimbare de comportament în
     * afară de "MPEG-2 SW + toggle ON -> acum chiar deîntrețese".
     */
    private var lastDeinterlace: String? = null

    fun applyDeinterlaceSetting() {
        val svc = service ?: return
        val vt = svc.mediaplayer.currentVideoTrack ?: return
        val mw = svc.currentMediaWrapper ?: return
        // Dan (2026-11-22): decodorul REAL (SW-ul poate fi ales de motor - criterii pe pixeli native -
        // fara flag pe media); flag-ul doar cat timp decodorul nu e inca pornit.
        val isSW = realDecoderIsHW()?.not() ?: mw.hasFlag(MediaWrapper.MEDIA_NO_HWACCEL)
        val isMpeg2 = org.videolan.resources.util.CodecHardwareManager.normalizeCodec(vt.codec ?: "") == "mpeg2video"
        if (!isSW || !isMpeg2) return
        val mode = if (settings.getBoolean(org.videolan.resources.util.CodecHardwareManager.PREF_DEINTERLACE_MPEG2, false))
            settings.getString(org.videolan.resources.util.CodecHardwareManager.PREF_DEINTERLACE_MODE_MPEG2, "bob") ?: "bob"
        else ""
        if (mode == lastDeinterlace) return
        lastDeinterlace = mode
        svc.mediaplayer.setDeinterlace(mode)
    }

    fun onChangedControlSetting(key: String) = when(key) {
        KEY_AUDIO_BOOST -> isAudioBoostEnabled = settings.getBoolean(KEY_AUDIO_BOOST, true)
        ENABLE_VOLUME_GESTURE, ENABLE_BRIGHTNESS_GESTURE, ENABLE_DOUBLE_TAP_SEEK, ENABLE_DOUBLE_TAP_PLAY, ENABLE_SWIPE_SEEK, ENABLE_SCALE_GESTURE, ENABLE_FASTPLAY -> touchDelegate.touchControls = generateTouchFlags()
        SCREENSHOT_MODE -> {
            touchDelegate.touchControls = generateTouchFlags()
            overlayDelegate.updateScreenshotButton()
        }
        ENABLE_SEEK_BUTTONS -> overlayDelegate.seekButtons = settings.getBoolean(ENABLE_SEEK_BUTTONS, false)
        KEY_VIDEO_FILTER_ADJUST, KEY_IMAGE_ADJUST_BRIGHTNESS, KEY_IMAGE_ADJUST_CONTRAST,
        KEY_IMAGE_ADJUST_SATURATION, KEY_IMAGE_ADJUST_GAMMA, KEY_IMAGE_ADJUST_HUE,
        KEY_VIDEO_FILTER_SHARPEN, KEY_IMAGE_SHARPEN_SIGMA, KEY_VIDEO_FILTER_GRADFUN,
        KEY_VIDEO_FILTER_POSTPROC, KEY_DEBLOCKING, KEY_SWSCALE_MODE, KEY_CHROMA -> {
            // Handled by fragment to avoid double restart
        }
        else -> {}
    }

    companion object {

        private const val TAG = "VLC/VideoPlayerActivity"

        private val ACTION_RESULT = "player.result".buildPkgString()
        private const val EXTRA_POSITION = "extra_position"
        private const val EXTRA_DURATION = "extra_duration"
        private const val EXTRA_URI = "extra_uri"
        const val FROM_EXTERNAL = "from_external"
        const val FROM_DIRECT_NETWORK_OPEN = "from_direct_network_open"
        const val FROM_EXTERNAL_FALLBACK_OPEN = "from_external_fallback_open"
        private const val RESULT_CONNECTION_FAILED = RESULT_FIRST_USER + 1
        private const val RESULT_PLAYBACK_ERROR = RESULT_FIRST_USER + 2
        private const val RESULT_VIDEO_TRACK_LOST = RESULT_FIRST_USER + 3
        internal const val DEFAULT_FOV = 80f
        private const val KEY_TIME = "saved_time"
        private const val KEY_LIST = "saved_list"
        private const val KEY_MEDIA_LIST = "media_list"
        private const val KEY_MEDIA_INDEX = "media_index"
        // Dan: vezi onSaveInstanceState() - peste atat, coada de redare nu mai incape in Bundle
        // fara sa depaseasca limita Binder (TransactionTooLargeException).
        private const val MAX_SAVED_MEDIA_LIST = 300
        private const val KEY_URI = "saved_uri"
        const val OVERLAY_INFINITE = -1
        const val FADE_OUT = 1
        const val FADE_OUT_INFO = 2
        private const val START_PLAYBACK = 3
        private const val AUDIO_SERVICE_CONNECTION_FAILED = 4
        private const val RESET_BACK_LOCK = 5
        private const val CHECK_VIDEO_TRACKS = 6
        private const val LOADING_ANIMATION = 7
        internal const val SHOW_INFO = 8
        internal const val HIDE_INFO = 9
        internal const val HIDE_SEEK = 10
        internal const val HIDE_SETTINGS = 11
        const val FADE_OUT_BRIGHTNESS_INFO = 12
        const val FADE_OUT_VOLUME_INFO = 13
        const val FADE_OUT_SCREENSHOT = 14
        // Tick de re-incercare pentru "Setari imagine": rulat cand .codec inca nu e disponibil,
        // ca sharpen-ul per-codec sa se rezolve pe codecul REAL, nu pe Generic (vezi
        // scheduleImageRetryUntilCodecKnown). Nu e un timer orb - se opreste cand codecul apare.
        private const val RE_APPLY_IMAGE = 15
        // Scara sliderelor de claritate SIGMA (slider 0..20). SW: sigma pas 0.03 -> max 0.60.
        // HW: sigma pas 0.3 -> max 6.0. Sliderele raman 0..20 (20 intervale egale de la 0).
        private const val SW_SHARPEN_STEP = 0.03f
        private const val SW_SHARPEN_STEP_MILLI = 30   // = SW_SHARPEN_STEP * 1000, pt string locale-safe
        private const val HW_SHARPEN_STEP = 0.3f
        // LumaSharpen (algoritm alternativ la Sigma, SW + HW). Aceeasi scara pe ambele
        // cai - aceeasi matematica. slider 0..20 -> amount 0.0..4.0 (pas dublat fata de Sigma).
        // Foloseste optiuni native SEPARATE ("sharpen-ls" / "dan-hw-sharpen-ls") ca sa nu
        // atinga range-ul lui Sigma ("sharpen-sigma" ramane 0..2.0).
        private const val UNSHARP_STEP = 0.20f
        private const val UNSHARP_STEP_MILLI = 200     // = UNSHARP_STEP * 1000, pt string locale-safe
        private const val KEY_REMAINING_TIME_DISPLAY = "remaining_time_display"
        const val KEY_BLUETOOTH_DELAY = "key_bluetooth_delay"
        val videoRemoteFlow = MutableStateFlow<String?>(null)

        private const val LOADING_ANIMATION_DELAY = 1000

        @Volatile
        internal var sDisplayRemainingTime: Boolean = false

        private var clone: Boolean? = null

        fun start(context: Context, uri: Uri) {
            start(context, uri, null, false, -1)
        }

        fun start(context: Context, uri: Uri, fromStart: Boolean) {
            start(context, uri, null, fromStart, -1)
        }

        fun start(context: Context, uri: Uri, title: String) {
            start(context, uri, title, false, -1)
        }

        fun startOpened(context: Context, uri: Uri, openedPosition: Int) {
            start(context, uri, null, false, openedPosition)
        }

        private fun start(context: Context, uri: Uri, title: String?, fromStart: Boolean, openedPosition: Int) {
            val intent = getIntent(context, uri, title, fromStart, openedPosition)
            PlaybackService.danOwnLaunchAt = android.os.SystemClock.uptimeMillis()   // Dan (2026-12-29): nu e iesire din program
            context.startActivity(intent, Util.getFullScreenBundle())
        }

        fun getIntent(action: String, mw: MediaWrapper, fromStart: Boolean, openedPosition: Int): Intent {
            return getIntent(action, AppContextProvider.appContext, mw.uri, mw.title, fromStart, openedPosition)
        }

        fun getIntent(context: Context, uri: Uri, title: String?, fromStart: Boolean, openedPosition: Int): Intent {
            return getIntent(PLAY_FROM_VIDEOGRID, context, uri, title, fromStart, openedPosition)
        }

        fun getIntent(action: String, context: Context, uri: Uri, title: String?, fromStart: Boolean, openedPosition: Int): Intent {
            val intent = Intent(context, VideoPlayerActivity::class.java)
            intent.action = action
            intent.putExtra(PLAY_EXTRA_ITEM_LOCATION, uri)
            intent.putExtra(PLAY_EXTRA_ITEM_TITLE, title)
            intent.putExtra(PLAY_EXTRA_FROM_START, fromStart)

            if (openedPosition != -1 || context !is Activity) {
                if (openedPosition != -1)
                    intent.putExtra(PLAY_EXTRA_OPENED_POSITION, openedPosition)
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return intent
        }
    }
}

data class PlayerOrientationMode(
        var locked: Boolean = false,
        var orientation: Int = -1
)

@BindingAdapter("length", "time")
fun setPlaybackTime(view: TextView, length: Long, time: Long) {
    view.text = if (VideoPlayerActivity.sDisplayRemainingTime && length > 0)
        "-" + '\u00A0'.toString() + Tools.millisToString(length - time)
    else
        Tools.millisToString(length)
}

@BindingAdapter("constraintPercent")
fun setConstraintPercent(view: Guideline, percent: Float) {
    val constraintLayout = view.parent as ConstraintLayout
    val constraintSet = ConstraintSet()
    constraintSet.clone(constraintLayout)
    constraintSet.setGuidelinePercent(view.id, percent)
    constraintSet.applyTo(constraintLayout)
}

@BindingAdapter("mediamax")
fun setProgressMax(view: SeekBar, length: Long) {
    view.max =  if (length == 0L) NO_LENGTH_PROGRESS_MAX else length.toInt()
}
