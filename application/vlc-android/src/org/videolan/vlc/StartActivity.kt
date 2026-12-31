/*
 * *************************************************************************
 *  StartActivity.java
 * **************************************************************************
 *  Copyright © 2015 VLC authors and VideoLAN
 *  Author: Geoffrey Métais
 *
 *  This program is free software; you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation; either version 2 of the License, or
 *  (at your option) any later version.
 *
 *  This program is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with this program; if not, write to the Free Software
 *  Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston MA 02110-1301, USA.
 *  ***************************************************************************
 */

package org.videolan.vlc

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.videolan.libvlc.util.AndroidUtil
import org.videolan.medialibrary.MLServiceLocator
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.resources.ACTION_PLAY_FROM_SEARCH
import org.videolan.resources.ACTION_SEARCH_GMS
import org.videolan.resources.ACTION_VIEW_ARC
import org.videolan.resources.AndroidDevices
import org.videolan.resources.AppContextProvider
import org.videolan.resources.EXTRA_FIRST_RUN
import org.videolan.resources.EXTRA_PATH
import org.videolan.resources.EXTRA_SEARCH_BUNDLE
import org.videolan.resources.EXTRA_TARGET
import org.videolan.resources.EXTRA_UPGRADE
import org.videolan.resources.PREF_FIRST_RUN
import org.videolan.resources.TV_MAIN_ACTIVITY
import org.videolan.resources.TV_ONBOARDING_ACTIVITY
import org.videolan.resources.TV_SEARCH_ACTIVITY
import org.videolan.resources.util.getFromMl
import org.videolan.resources.util.launchForeground
import org.videolan.resources.util.parcelable
import org.videolan.resources.util.startMedialibrary
import org.videolan.tools.AppScope
import org.videolan.tools.KEY_CURRENT_SETTINGS_VERSION
import org.videolan.tools.KEY_FRAGMENT_ID
import org.videolan.tools.KEY_NAVIGATOR_SCREEN_UNSTABLE
import org.videolan.tools.KEY_TV_ONBOARDING_DONE
import org.videolan.tools.PREF_SHOW_VIDEO_SETTINGS_DISCLAIMER
import org.videolan.tools.PREF_TV_UI
import org.videolan.tools.KEY_DIRECT_NETWORK_OPEN
import org.videolan.tools.Settings
import org.videolan.tools.awaitAppIsForegroung
import org.videolan.tools.getContextWithLocale
import org.videolan.tools.putSingle
import org.videolan.vlc.gui.helpers.hf.StoragePermissionsDelegate.Companion.getStoragePermission
import org.videolan.vlc.gui.video.VideoPlayerActivity
import org.videolan.vlc.media.MediaUtils
import org.videolan.vlc.util.FileUtils
import org.videolan.vlc.util.directopen.BackgroundNetworkScanner
import org.videolan.vlc.util.directopen.DirectNetworkOpenResolver
import org.videolan.vlc.util.Permissions
import org.videolan.vlc.util.Util
import org.videolan.vlc.util.checkWatchNextId
import videolan.org.commontools.TV_CHANNEL_PATH_APP
import videolan.org.commontools.TV_CHANNEL_PATH_VIDEO
import videolan.org.commontools.TV_CHANNEL_QUERY_VIDEO_ID
import videolan.org.commontools.TV_CHANNEL_SCHEME

private const val SEND_CRASH_RESULT = 0
private const val PROPAGATE_RESULT = 1
private const val TAG = "VLC/StartActivity"
class StartActivity : FragmentActivity() {

    /**
     * Outcome of a direct-network-open attempt for an incoming URI, distinguishing
     * "feature disabled" (existing indirect behaviour must proceed completely
     * unchanged) from "feature enabled but resolution failed" - per explicit
     * requirement, when the feature is on, indirect fallback is no longer allowed
     * at all: it's direct-only, or an error, never a silent downgrade.
     */
    private sealed class DirectOpenAttempt {
        object Disabled : DirectOpenAttempt()
        data class Resolved(val media: MediaWrapper) : DirectOpenAttempt()
        object Failed : DirectOpenAttempt()
    }

    private suspend fun attemptDirectOpen(uri: Uri?, extras: Bundle? = null): DirectOpenAttempt {
        val flagValue = Settings.getInstance(this).getBoolean(KEY_DIRECT_NETWORK_OPEN, false)
        Log.i(TAG, "DanDiagDNO attemptDirectOpen: flag=$flagValue uri=$uri")
        if (!flagValue) {
            Log.i(TAG, "DanDiagDNO attemptDirectOpen: -> Disabled")
            return DirectOpenAttempt.Disabled
        }
        val resolved = DirectNetworkOpenResolver.tryResolve(this, uri, extras)
        Log.i(TAG, "DanDiagDNO attemptDirectOpen: -> ${if (resolved != null) "Resolved(${resolved.uri})" else "Failed"}")
        return if (resolved != null) DirectOpenAttempt.Resolved(resolved) else DirectOpenAttempt.Failed
    }

    private val idFromShortcut: Int
        get() {
            if (!AndroidUtil.isNougatMR1OrLater) return 0
            val intent = intent
            val action = intent?.action
            if (!action.isNullOrEmpty()) {
                return when (action) {
                    "vlc.shortcut.video" -> R.id.nav_video
                    "vlc.shortcut.audio" -> R.id.nav_audio
                    "vlc.shortcut.browser" -> R.id.nav_directories
                    "vlc.shortcut.resume" -> R.id.ml_menu_last_playlist
                    else -> 0
                }
            }
            return 0
        }

    override fun attachBaseContext(newBase: Context?) {
        super.attachBaseContext(newBase?.getContextWithLocale(AppContextProvider.locale))
    }

    override fun getApplicationContext(): Context {
        return super.getApplicationContext().getContextWithLocale(AppContextProvider.locale)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // BrowserFavRepository's singleton constructs a NetworkMonitor
        // internally on first access, which requires main-thread
        // first-construction (LifecycleRegistry.addObserver throws
        // otherwise). Force that first construction here, unconditionally,
        // on the main thread - regardless of which branch below eventually
        // runs (normal launch or an external "Open with" that never reaches
        // startApplication()) - before DirectNetworkOpenResolver or
        // BackgroundNetworkScanner ever touch it from a background thread.
        org.videolan.vlc.repository.BrowserFavRepository.getInstance(this)
        resume()
    }

    private fun resume() {
        // if browse screen is unstable, revert back to the video screen

        val preferences = Settings.getInstance(this)
        if (preferences.getBoolean(KEY_NAVIGATOR_SCREEN_UNSTABLE, false)) {
            Log.w(TAG, "Crash found in the browser!!!")
            if (!BuildConfig.DEBUG) {
                Log.w(TAG, "Reverting to the default screen")
                preferences.edit(true) {
                    remove(KEY_FRAGMENT_ID)
                    remove(KEY_NAVIGATOR_SCREEN_UNSTABLE)
                }
            }
        }

        val intent = intent
        val action = intent?.action

        // Dan (2026-12-30): TV, "Deschide" din panoul sistemului -> mereu ecran intreg
        if (action == PlaybackService.DAN_ACTION_RESUME_FILM && PlaybackService.instance?.danOpenFullScreen() == true) {
            finish()
            return
        }
        // Dan (2026-12-29): telefon/tableta - atingerea notificarii de redare readuce filmul cu imagine; daca nu mai e film,
        // se deschide programul ca de obicei
        if (action == PlaybackService.DAN_ACTION_RESUME_FILM && PlaybackService.instance?.danResumeVideoFromBackground() == true) {
            finish()
            return
        }

        // Dan (2026-11-29): orice deschis DIN AFARA (DNO / alta aplicatie: film, audio, poza, document) nu intra in
        // fereastra PIP existenta - fereastra se inchide, iar ce s-a deschis porneste normal. Din interfata sistemului
        // fereastra PIP poate sa nu fie controlabila.
        if ((Intent.ACTION_VIEW == action || ACTION_VIEW_ARC == action || Intent.ACTION_SEND == action)
                && TV_CHANNEL_SCHEME != intent.data?.scheme)
            // ca butonul "Inchide" al ferestrei: redarea din ea se opreste (altfel sunetul ar continua fara fereastra)
            org.videolan.vlc.PlaybackService.instance?.takeIf { it.isPlayingPopup }?.closePopup()

        if ((Intent.ACTION_VIEW == action || ACTION_VIEW_ARC == action)
                && TV_CHANNEL_SCHEME != intent.data?.scheme) {
            startPlaybackFromApp(intent)
            return
        } else if (Intent.ACTION_SEND == action) {
            val cd = intent.clipData
            val item = if (cd != null && cd.itemCount > 0) cd.getItemAt(0) else null
            val rawUri: Uri? = item?.uri ?: intent.parcelable<Uri>(Intent.EXTRA_STREAM)
            if (rawUri != null) {
                // try to get a mime type, amaze doesn't seem to share a video with it
                val mimeType: String? = intent.type
                    ?.takeIf { it.startsWith("video") || it.startsWith("audio") }
                    ?: runCatching { contentResolver.getType(rawUri) }.getOrNull()
                // If we have a video mime, we can force the video player
                if (mimeType?.startsWith("video") == true) {
                    startPlaybackFromApp(Intent(Intent.ACTION_VIEW, rawUri).apply {
                        setDataAndType(rawUri, mimeType)
                    })
                } else {
                    lifecycleScope.launch {
                        when (val attempt = withContext(Dispatchers.IO) { attemptDirectOpen(rawUri) }) {
                            // Same entry point normal network browsing uses once a file is
                            // clicked (see MediaUtils.openMedia doc / TvUtil.playMedia) - the
                            // MediaWrapper already carries whatever slaves libVLC's own
                            // directory-listing paired with it.
                            is DirectOpenAttempt.Resolved -> MediaUtils.openMedia(this@StartActivity, attempt.media)
                            // Direct resolution unavailable or disabled - fall back to the
                            // standard indirect open, same as before this feature existed.
                            DirectOpenAttempt.Disabled, DirectOpenAttempt.Failed -> {
                                val uri = withContext(Dispatchers.IO) { FileUtils.getUri(rawUri) } ?: rawUri
                                var media = getFromMl { getMedia(uri) }
                                if (media == null)
                                    media = MLServiceLocator.getAbstractMediaWrapper(uri)
                                MediaUtils.openMediaNoUi(this@StartActivity, media)
                            }
                        }
                        finish()
                    }
                }
                return
            } else if (item?.text != null) {
                val textUri = item.text.toString().toUri()
                lifecycleScope.launch {
                    var media = getFromMl { getMedia(textUri) }
                    if (media == null)
                        media = MLServiceLocator.getAbstractMediaWrapper(textUri)
                    MediaUtils.openMediaNoUi(this@StartActivity, media)
                    finish()
                }
                return
            }
            finish()
            return
        }

        // Setting test mode with stubbed media library if required
        if (intent.hasExtra(MLServiceLocator.EXTRA_TEST_STUBS)
                && intent.getBooleanExtra(MLServiceLocator.EXTRA_TEST_STUBS, false)) {
            MLServiceLocator.setLocatorMode(MLServiceLocator.LocatorMode.TESTS)
            Log.i(TAG, "onCreate: Setting test mode`")
        }

        // Start application
        /* Get the current version from package */
        val settings = Settings.getInstance(this)
        val currentVersionNumber = BuildConfig.VLC_VERSION_CODE
        val savedVersionNumber = settings.getInt(PREF_FIRST_RUN, -1)
        /* Check if it's the first run */
        val firstRun = savedVersionNumber == -1
        Settings.firstRun = firstRun
        if (firstRun && AndroidDevices.hasToForceTV()) {
            settings.putSingle(PREF_TV_UI, true)
        }
        val upgrade = firstRun || savedVersionNumber != currentVersionNumber
        val tv = showTvUi()
        if (upgrade && (tv || !firstRun)) settings.putSingle(PREF_FIRST_RUN, currentVersionNumber)
        val removeOldDevices = savedVersionNumber in 3028201..3028399
        settings.putSingle(PREF_SHOW_VIDEO_SETTINGS_DISCLAIMER, savedVersionNumber < 3060330 && !firstRun)
        // Route search query
        if (Intent.ACTION_SEARCH == action || ACTION_SEARCH_GMS == action) {
            intent.setClassName(applicationContext, TV_SEARCH_ACTIVITY)
            startActivity(intent)
            finish()
            return
        } else if (MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH == action) {
            val serviceInent = Intent(ACTION_PLAY_FROM_SEARCH, null, this, PlaybackService::class.java)
                    .putExtra(EXTRA_SEARCH_BUNDLE, intent.extras)
            launchForeground(serviceInent)
        } else if (Intent.ACTION_VIEW == action && intent.data != null) { //launch from TV Channel
            val data = intent.data
            val path = data!!.path
            if (path == "/$TV_CHANNEL_PATH_APP")
                startApplication(tv, firstRun, upgrade, 0, removeOldDevices)
            else if (path == "/$TV_CHANNEL_PATH_VIDEO") {
                var id = java.lang.Long.valueOf(data.getQueryParameter(TV_CHANNEL_QUERY_VIDEO_ID)!!)
                val ctx = this@StartActivity
                lifecycleScope.launch(Dispatchers.IO) {
                    id = checkWatchNextId(ctx, id)
                    withContext(Dispatchers.Main) {
                        MediaUtils.openMediaNoUi(ctx, id)
                    }
                }
            }
        } else {
            if (action != null && action.startsWith("vlc.mediashortcut:")) {
                val split = action.split(":")
                val type = split[split.size - 2]
                val id = split.last()
                lifecycleScope.launch {
                    getFromMl {
                        val album = when(type) {
                         "album" ->   getAlbum(id.toLong())
                         "artist" ->   getArtist(id.toLong())
                         "genre" ->   getGenre(id.toLong())
                         "playlist" ->   getPlaylist(id.toLong(), false, false)
                         else ->   getMedia(id.toLong())
                        }
                        MediaUtils.playTracks(this@StartActivity, album, 0)
                    }
                }
            } else if(action != null && action== "vlc.remoteaccess.share") {
                startActivity(Intent().apply { component = ComponentName(this@StartActivity, "org.videolan.vlc.remoteaccessserver.gui.remoteaccess.RemoteAccessShareActivity") })
            } else {
                val target = idFromShortcut
                val service = PlaybackService.instance
                if (target == R.id.ml_menu_last_playlist) {
                    PlaybackService.loadLastAudio(this, true)
                    startApplication(tv, firstRun, upgrade, R.id.nav_audio, removeOldDevices)
                } else if (service != null && service.isPlayingPopup && danFromMediaPanel()) {
                    // Dan (2026-12-12): "Deschide" din panoul media al sistemului (Google TV / leanback) porneste aplicatia ca
                    // iconita din launcher (dovedit pe Nokia), dar de la ALTA aplicatie decat launcher-ul -> filmul din PIP pe
                    // ecran intreg, ca la extinderea ferestrei. Iconita din launcher ramane ca mai jos (interfata + PIP).
                    service.danExpandPopup()
                    finish()
                    return
                } else if (service != null && service.isPlayingPopup) {
                    // Dan - Obiectiv PIP nativ VLC, bug confirmat pe cod: isInPiPMode e stare
                    // PARTAJATA intre PIP-ul de sistem si motorul propriu (PopupManager.showPopup()
                    // o pune tot pe true) - ramura de mai jos (gandita pt. PIP real) o citea fara
                    // discriminator, inchidea fereastra proprie si deschidea VideoPlayerActivity in
                    // full screen in loc de interfata principala. isPlayingPopup (popupManager !=
                    // null) e adevarat STRICT pt. motorul propriu, niciodata pt. PIP-ul de sistem -
                    // aici nu facem nimic special, fereastra proprie ramane deschisa peste interfata
                    // principala, exact cum e gandit motorul.
                    startApplication(tv, firstRun, upgrade, target, removeOldDevices)
                } else if (service != null && service.isInPiPMode.value == true) {
                    service.isInPiPMode.value = false
                    val startIntent = Intent(this, VideoPlayerActivity::class.java)
                    startIntent.flags = Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    startActivity(startIntent)
                } else if (service != null && danFromMediaPanel() && service.danOpenFullScreen()) {
                    // Dan (2026-12-30): "Deschide" din panou fara fereastra PIP ("fundal", muzica) - tot pe ecran intreg
                    finish()
                    return
                }
                else
                    startApplication(tv, firstRun, upgrade, target, removeOldDevices)
            }
        }
        FileUtils.copyLua(applicationContext, upgrade)
        FileUtils.copyHrtfs(applicationContext, upgrade)
        if (AndroidDevices.watchDevices) this.enableStorageMonitoring()
        finish()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == SEND_CRASH_RESULT) {
            resume()
        }
        if (requestCode == PROPAGATE_RESULT) {
            setResult(resultCode, data)
            finish()
        }
    }

    /** Dan (2026-12-12): pornit "ca de la iconita" dar de la o aplicatie care NU e launcher-ul (aplicatia Home, aflata de
     *  la sistem) si nici playerul - adica panoul media al sistemului ("Deschide"). Fara nume de aplicatii in cod. */
    private fun danFromMediaPanel(): Boolean {
        if (!AndroidDevices.isTv) return false
        // Dan (2026-12-30): iconita de pe ecranul TV = LEANBACK_LAUNCHER; panoul porneste cu LAUNCHER
        if (intent?.hasCategory(Intent.CATEGORY_LEANBACK_LAUNCHER) == true) return false
        // Android ascunde numele aplicatiilor nedeclarate in <queries>. Lansatoarele sunt declarate (HOME), deci pornirea cu
        // LAUNCHER de la cineva ascuns nu e iconita, ci panoul (dovedit pe Nokia: com.google.android.tvrecommendations)
        val from = try { referrer?.host } catch (e: Exception) { null }
                ?: return intent?.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER)
        if (from == packageName) return false
        val homes = try {
            packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
                    .map { it.activityInfo.packageName }.toSet()
        } catch (e: Exception) { return false }
        return from !in homes
    }

    private fun startApplication(tv: Boolean, firstRun: Boolean, upgrade: Boolean, target: Int, removeDevices:Boolean = false) {
        // Normal app entry (not an external "Open with" flow) - safe place to
        // kick off the low-priority background network scan that feeds
        // DirectNetworkOpenResolver's cache. Throttled internally; complete
        // no-op if the feature is disabled.
        BackgroundNetworkScanner.scanIfNeeded(this@StartActivity)
        val settings = Settings.getInstance(this@StartActivity)
        // Dan (2026-12-17): pasii de permisiuni se arata cat timp nu sunt terminati SAU lipseste o permisiune a lor (iesit din
        // Setari inainte de a o da -> la redeschidere pasii revin, nu se intra in player). Inainte: doar la prima pornire.
        val onboarding = !settings.getBoolean(KEY_TV_ONBOARDING_DONE, false) || !Permissions.danOnboardingPermsOk(this@StartActivity)
        // Start Medialibrary from background to workaround Dispatchers.Main causing ANR
        // cf https://github.com/Kotlin/kotlinx.coroutines/issues/878
        if (!onboarding) {
            Thread {
                AppScope.launch {
                    // workaround for a Android 9 bug
                    // https://issuetracker.google.com/issues/113122354
                    if (Build.VERSION.SDK_INT == Build.VERSION_CODES.P && !awaitAppIsForegroung()) {
                        return@launch
                    }
                    this@StartActivity.startMedialibrary(firstRun, upgrade, true, removeDevices)
                    if (onboarding) settings.putSingle(KEY_TV_ONBOARDING_DONE, true)
                }
            }.start()
            val mainIntent = Intent(Intent.ACTION_VIEW)
                    .setClassName(applicationContext, TV_MAIN_ACTIVITY)
                    .putExtra(EXTRA_FIRST_RUN, firstRun)
                    .putExtra(EXTRA_UPGRADE, upgrade)
            if (intent.hasExtra(EXTRA_PATH)) mainIntent.putExtra(EXTRA_PATH, intent.getStringExtra(EXTRA_PATH))
            if (target != 0) mainIntent.putExtra(EXTRA_TARGET, target)
            startActivity(mainIntent)
        } else {
            startActivity(Intent(Intent.ACTION_VIEW).apply { setClassName(applicationContext, TV_ONBOARDING_ACTIVITY) })
        }
    }

    private fun startPlaybackFromApp(intent: Intent) = lifecycleScope.launch(start = CoroutineStart.UNDISPATCHED) {
        // DIAG temporary read-only dump of the exact Intent received - action/data/type/
        // categories/extras plus Activity-level source-identifying fields
        // (getCallingPackage/getReferrer/flags/clipData/component), nothing hidden or
        // truncated. Read-only - no behavior depends on any of this yet.
        if (org.videolan.tools.DanDiag.ENABLED) run {
            val extrasDump = intent.extras?.keySet()?.joinToString(", ") { k -> "$k=${intent.extras?.get(k)}" } ?: "(none)"
            val clipDump = intent.clipData?.let { cd ->
                (0 until cd.itemCount).joinToString(", ") { i -> cd.getItemAt(i).uri?.toString() ?: cd.getItemAt(i).text?.toString() ?: "?" }
            } ?: "(none)"
            Log.i(TAG, "DIAG startPlaybackFromApp: action=${intent.action} data=${intent.data} type=${intent.type} categories=${intent.categories} extras=[$extrasDump] callingPackage=$callingPackage referrer=$referrer flags=0x${Integer.toHexString(intent.flags)} clipData=[$clipDump] component=${intent.component}")
        }
        // workaround for a Android 9 bug
        // https://issuetracker.google.com/issues/113122354
        if (Build.VERSION.SDK_INT == Build.VERSION_CODES.P && !awaitAppIsForegroung()) {
            finish()
            return@launch
        }
        // Remove FLAG_ACTIVITY_FORWARD_RESULT that is incompatible with startActivityForResult
        intent.flags = Intent.FLAG_ACTIVITY_FORWARD_RESULT.inv() and intent.flags

        // If data shared with content scheme then it should be from a provider and might
        // be read without permissions.
        // If not should check for permission, and ask them if we don't have them
        Log.i(TAG, "DanDiagDNO storage-gate: scheme=${intent.data?.scheme} canReadStorage=${Permissions.canReadStorage(applicationContext)}")
        if ((intent.data != null && intent.data!!.scheme == "content" && FileUtils.getUri(intent.data) != null)
            || (Permissions.canReadStorage(applicationContext) || getStoragePermission())) when {
            intent.type?.startsWith("video") == true -> try {
                when (val attempt = withContext(Dispatchers.IO) { attemptDirectOpen(intent.data, intent.extras) }) {
                    // Joins the exact same flow normal network browsing uses once a file
                    // is clicked (MediaUtils.openMedia -> service.load -> PlaylistManager's
                    // own bootstrap launches VideoPlayerActivity, full-screen bundle and
                    // all - see VideoPlayerActivity.start()). No Intent built here at all;
                    // no result to propagate back, same as normal browsing never does.
                    is DirectOpenAttempt.Resolved -> {
                        MediaUtils.openMedia(this@StartActivity, attempt.media)
                        finish()
                        return@launch
                    }
                    // Feature disabled - unchanged, exact pre-existing behavior.
                    DirectOpenAttempt.Disabled -> {
                        val target = intent.setClass(this@StartActivity, VideoPlayerActivity::class.java).apply { putExtra(VideoPlayerActivity.FROM_EXTERNAL, true) }
                        startActivityForResult(target, PROPAGATE_RESULT, Util.getFullScreenBundle())
                        return@launch
                    }
                    // Direct resolution attempted and failed - fall back to the standard
                    // indirect open, marked so PlaylistManager's PiP-relaunch guard also
                    // applies here (see MediaWrapper.MEDIA_EXTERNAL_FALLBACK_OPEN) - this is
                    // still a fresh external open, same false-positive isVideoPlaying timing
                    // as a resolved Direct Network Open.
                    DirectOpenAttempt.Failed -> {
                        val target = intent.setClass(this@StartActivity, VideoPlayerActivity::class.java).apply {
                            putExtra(VideoPlayerActivity.FROM_EXTERNAL, true)
                            putExtra(VideoPlayerActivity.FROM_EXTERNAL_FALLBACK_OPEN, true)
                        }
                        startActivityForResult(target, PROPAGATE_RESULT, Util.getFullScreenBundle())
                        return@launch
                    }
                }
            } catch (ex: SecurityException) {
                intent.data?.let { MediaUtils.openMediaNoUi(this@StartActivity, it) }
            }
            intent.data?.authority == getString(R.string.tv_provider_authority) -> MediaUtils.openMediaNoUiFromTvContent(this@StartActivity, intent.data)
            intent.data?.authority == "skip_to" -> PlaybackService.instance?.playIndex(intent.getIntExtra("index", 0))
            else -> {
                when (val attempt = withContext(Dispatchers.IO) { attemptDirectOpen(intent.data, intent.extras) }) {
                    is DirectOpenAttempt.Resolved -> {
                        if (PlaybackService.instance?.isPlaying == true)
                            PlaybackService.instance?.playlistManager?.player?.stop()
                        MediaUtils.openMedia(this@StartActivity, attempt.media)
                        danShowAudioPlayer(intent.type, attempt.media)
                    }
                    // Feature disabled - unchanged, exact pre-existing behavior.
                    DirectOpenAttempt.Disabled -> {
                        val uri = withContext(Dispatchers.IO) { FileUtils.getUri(intent.data) }
                        uri?.let {
                            // Some media might not be properly labeled
                            // As the last option, it is safer to reset the player before playing any media
                            if (PlaybackService.instance?.isPlaying == true)
                                PlaybackService.instance?.playlistManager?.player?.stop()
                            MediaUtils.openMediaNoUi(this@StartActivity, it)
                            danShowAudioPlayer(intent.type, null)
                        }
                    }
                    // Direct resolution attempted and failed - fall back to the standard
                    // indirect open, marked so PlaylistManager's PiP-relaunch guard also
                    // applies here (see MediaWrapper.MEDIA_EXTERNAL_FALLBACK_OPEN).
                    DirectOpenAttempt.Failed -> {
                        val uri = withContext(Dispatchers.IO) { FileUtils.getUri(intent.data) }
                        uri?.let {
                            if (PlaybackService.instance?.isPlaying == true)
                                PlaybackService.instance?.playlistManager?.player?.stop()
                            var media = getFromMl { getMedia(it) }
                            if (media == null) media = MLServiceLocator.getAbstractMediaWrapper(it)
                            media.addFlags(MediaWrapper.MEDIA_EXTERNAL_FALLBACK_OPEN)
                            MediaUtils.openMediaNoUi(this@StartActivity, media)
                            danShowAudioPlayer(intent.type, media)
                        }
                    }
                }
            }
        }
        finish()
    }

    /* Dan (2026-11-30): piesa audio deschisa DIN AFARA (manager extern, DNO sau nu) - playerul audio pe tot ecranul, ca la
     * deschiderea din Dan player (TvUtil.playMedia: intai incarcarea, apoi ecranul). Inainte pornea doar redarea, in fundal.
     * Marcajul EXTRA_DAN_FROM_OUTSIDE face ca iesirea din player sa revina in aplicatia de unde ai venit. */
    private fun danShowAudioPlayer(intentType: String?, media: MediaWrapper?) {
        if (intentType?.startsWith("audio") != true && media?.type != MediaWrapper.TYPE_AUDIO) return
        startActivity(Intent().setClassName(applicationContext, org.videolan.resources.TV_AUDIOPLAYER_ACTIVITY)
                .putExtra(org.videolan.resources.EXTRA_DAN_FROM_OUTSIDE, true))
    }

    private fun showTvUi(): Boolean = true
}
