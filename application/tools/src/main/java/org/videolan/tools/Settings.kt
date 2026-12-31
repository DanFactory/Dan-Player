package org.videolan.tools

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.core.content.edit
import androidx.lifecycle.MutableLiveData
import androidx.preference.PreferenceManager
import org.videolan.tools.Settings.audioControlsChangeListener
import org.videolan.tools.Settings.init
import org.videolan.tools.Settings.initPostMigration
import java.io.File

object Settings : SingletonHolder<SharedPreferences, Context>({ init(it.applicationContext) }) {

    var firstRun: Boolean = false
    var showVideoThumbs = true
    var tvUI = false
    var listTitleEllipsize = 0
    var overrideTvUI = false
    var videoHudDelay = 5
    var includeMissing = true
    var showHeaders = true
    var showAudioTrackInfo = false
    var videoJumpDelay = 10
    var videoLongJumpDelay = 20
    var videoDoubleTapJumpDelay = 10
    var audioJumpDelay = 10
    var audioLongJumpDelay = 20
    var audioShowTrackNumbers = MutableLiveData(false)
    var showHiddenFiles = false
    var showTrackNumber = true
    var tvFoldersFirst = true
    var incognitoMode = false
    var safeMode = false
    var remoteAccessEnabled = MutableLiveData(false)
    var fastplaySpeed = 2f
    private var audioControlsChangeListener: (() -> Unit)? = null
    lateinit var device : DeviceInfo
        private set

    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { sharedPreferences, key ->
        when (key) {
            SHOW_VIDEO_THUMBNAILS -> showVideoThumbs = sharedPreferences.getBoolean(SHOW_VIDEO_THUMBNAILS, true)
            PREF_TV_UI -> tvUI = sharedPreferences.getBoolean(PREF_TV_UI, false)
            LIST_TITLE_ELLIPSIZE -> listTitleEllipsize = sharedPreferences.getString(LIST_TITLE_ELLIPSIZE, "0")?.toInt() ?: 0
            VIDEO_HUD_TIMEOUT -> videoHudDelay = 5
            KEY_INCLUDE_MISSING -> includeMissing = sharedPreferences.getBoolean(KEY_INCLUDE_MISSING, true)
            KEY_SHOW_HEADERS -> showHeaders = sharedPreferences.getBoolean(KEY_SHOW_HEADERS, true)
            KEY_SHOW_TRACK_INFO -> showAudioTrackInfo = sharedPreferences.getBoolean(KEY_SHOW_TRACK_INFO, false)
            KEY_VIDEO_JUMP_DELAY -> videoJumpDelay = sharedPreferences.getInt(KEY_VIDEO_JUMP_DELAY, 10)
            KEY_VIDEO_LONG_JUMP_DELAY -> videoLongJumpDelay = sharedPreferences.getInt(KEY_VIDEO_LONG_JUMP_DELAY, 20)
            KEY_VIDEO_DOUBLE_TAP_JUMP_DELAY -> videoDoubleTapJumpDelay = sharedPreferences.getInt(KEY_VIDEO_DOUBLE_TAP_JUMP_DELAY, 10)
            KEY_AUDIO_JUMP_DELAY -> audioJumpDelay = sharedPreferences.getInt(KEY_AUDIO_JUMP_DELAY, 10)
            KEY_AUDIO_LONG_JUMP_DELAY -> audioLongJumpDelay = sharedPreferences.getInt(KEY_AUDIO_LONG_JUMP_DELAY, 20)
            KEY_AUDIO_SHOW_TRACK_NUMBERS -> audioShowTrackNumbers.postValue(sharedPreferences.getBoolean(KEY_AUDIO_SHOW_TRACK_NUMBERS, false))
            BROWSER_SHOW_HIDDEN_FILES -> showHiddenFiles = sharedPreferences.getBoolean(BROWSER_SHOW_HIDDEN_FILES, !tvUI)
            ALBUMS_SHOW_TRACK_NUMBER -> showTrackNumber = sharedPreferences.getBoolean(ALBUMS_SHOW_TRACK_NUMBER, true)
            TV_FOLDERS_FIRST -> tvFoldersFirst = sharedPreferences.getBoolean(TV_FOLDERS_FIRST, true)
            KEY_INCOGNITO -> incognitoMode = sharedPreferences.getBoolean(KEY_INCOGNITO, false)
            KEY_SAFE_MODE, KEY_SAFE_MODE_PIN -> safeMode = sharedPreferences.getBoolean(KEY_SAFE_MODE, false) && sharedPreferences.getString(KEY_SAFE_MODE_PIN, "")?.isNotBlank() == true
            KEY_ENABLE_REMOTE_ACCESS -> remoteAccessEnabled.postValue(sharedPreferences.getBoolean(KEY_ENABLE_REMOTE_ACCESS, false))
        }
    }

    fun init(context: Context) : SharedPreferences{
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.registerOnSharedPreferenceChangeListener(preferenceListener)
        showVideoThumbs = prefs.getBoolean(SHOW_VIDEO_THUMBNAILS, true)
        tvUI = prefs.getBoolean(PREF_TV_UI, false)
        listTitleEllipsize = prefs.getString(LIST_TITLE_ELLIPSIZE, "0")?.toInt() ?: 0
        videoHudDelay = 5
        device = DeviceInfo(context)
        includeMissing = prefs.getBoolean(KEY_INCLUDE_MISSING, true)
        showHeaders = prefs.getBoolean(KEY_SHOW_HEADERS, true)
        showAudioTrackInfo = prefs.getBoolean(KEY_SHOW_TRACK_INFO, false)
        videoJumpDelay = prefs.getInt(KEY_VIDEO_JUMP_DELAY, 10)
        videoLongJumpDelay = prefs.getInt(KEY_VIDEO_LONG_JUMP_DELAY, 20)
        videoDoubleTapJumpDelay = prefs.getInt(KEY_VIDEO_DOUBLE_TAP_JUMP_DELAY, 10)
        audioJumpDelay = prefs.getInt(KEY_AUDIO_JUMP_DELAY, 10)
        audioLongJumpDelay = prefs.getInt(KEY_AUDIO_LONG_JUMP_DELAY, 20)
        audioShowTrackNumbers.postValue(prefs.getBoolean(KEY_AUDIO_SHOW_TRACK_NUMBERS, false))
        showHiddenFiles = prefs.getBoolean(BROWSER_SHOW_HIDDEN_FILES, !tvUI)
        showTrackNumber = prefs.getBoolean(ALBUMS_SHOW_TRACK_NUMBER, true)
        tvFoldersFirst = prefs.getBoolean(TV_FOLDERS_FIRST, true)
        incognitoMode = prefs.getBoolean(KEY_INCOGNITO, false)
        safeMode = prefs.getBoolean(KEY_SAFE_MODE, false) && prefs.getString(KEY_SAFE_MODE_PIN, "")?.isNotBlank() == true
        remoteAccessEnabled.postValue(prefs.getBoolean(KEY_ENABLE_REMOTE_ACCESS, false))
        return prefs
    }

    /**
     * Init post migration: it can be useful when we migrate a preference by changing its type in [VersionMigration].
     * When doing so, [init] will be called before the migration is done, resulting in a [ClassCastException].
     * This method is called after the migration is done.
     * Once a preference has been moved from [init] to [initPostMigration], it should never be put back in [init].
     *
     * @param context the context
     */
    fun initPostMigration(context: Context) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        fastplaySpeed = prefs.getInt(FASTPLAY_SPEED, 20) / 10f
    }

    fun Context.isPinCodeSet() = getInstance(this).getString(KEY_SAFE_MODE_PIN, "")?.isNotBlank() == true


    /**
     * Trigger the [audioControlsChangeListener] to update the UI
     */
    fun onAudioControlsChanged() {
        audioControlsChangeListener?.invoke()
    }

    fun setAudioControlsChangeListener(listener:() -> Unit) {
        audioControlsChangeListener = listener
    }

    fun removeAudioControlsChangeListener() {
        audioControlsChangeListener = null
    }

    /**
     * Get the list of keys to blacklist for the backup/restore process
     *
     */
    fun getRestoreBlacklist() = arrayOf(
        //last playlist
        KEY_CURRENT_AUDIO, KEY_CURRENT_MEDIA, KEY_CURRENT_MEDIA_RESUME, KEY_AUDIO_LAST_PLAYLIST,
        KEY_MEDIA_LAST_PLAYLIST, KEY_MEDIA_LAST_PLAYLIST_RESUME, KEY_CURRENT_AUDIO_RESUME_THUMB,
        POSITION_IN_MEDIA_LIST, POSITION_IN_AUDIO_LIST, POSITION_IN_SONG, POSITION_IN_MEDIA,
        //Remote access
        KEYSTORE_PASSWORD_IV, KEY_COOKIE_ENCRYPT_KEY, KEY_COOKIE_SIGN_KEY, KEYSTORE_PASSWORD, ENCRYPTED_KEY_NAME,
        //Others
        KEY_NAVIGATOR_SCREEN_UNSTABLE, KEY_FRAGMENT_ID, KEY_DEBLOCKING, KEY_LAST_SESSION_CRASHED, KEY_METERED_CONNECTION, KEY_MEDIALIBRARY_SCAN

    )

    // Interfata TV e singura interfata a aplicatiei, pe orice device (telefon/tableta/TV) -
    // vezi StartActivity.showTvUi() (hardcodat true). Inainte, aici depindea de device.isTv sau
    // de flag-ul tvUI (migrat la true DOAR pe device-uri TV reale, niciodata pe telefon/tableta -
    // ramasita dinainte de unificarea interfetei) - pe telefon/tableta showTvUi ajungea sa fie
    // false, iar cod care depinde de el (ex. VLCBottomSheetDialogFragment.onCreate() -
    // suprascrierea de tema pentru dialoguri) era sarit silentios, cauzand crash-uri (tema
    // Leanback ramasa neschimbata, nepotrivita cu componente MaterialComponents ca TextInputLayout).
    // overrideTvUI ramane doar ca switch pentru teste (NetworkModelTest).
    val showTvUi : Boolean
        get() = !overrideTvUI
}

const val KEY_CURRENT_SETTINGS_VERSION = "current_settings_version"
const val KEY_CURRENT_SETTINGS_VERSION_AFTER_LIBVLC_INSTANTIATION = "current_settings_libvlc_version"
const val KEY_CURRENT_MAJOR_VERSION = "key_current_major_version"

// Keys
const val KEY_ARTISTS_SHOW_ALL = "artists_show_all"
const val KEY_SHOW_HEADERS = "show_headers"
const val KEY_APP_THEME = "app_theme"
const val KEY_BLACK_THEME = "enable_black_theme"
const val KEY_DAYNIGHT = "daynight"
const val SHOW_VIDEO_THUMBNAILS = "show_video_thumbnails"
const val KEY_VIDEO_CONFIRM_RESUME = "video_confirm_resume"
const val KEY_AUDIO_CONFIRM_RESUME = "audio_confirm_resume"
const val KEY_MEDIALIBRARY_AUTO_RESCAN = "auto_rescan"
const val KEY_TV_ONBOARDING_DONE = "key_tv_onboarding_done"
const val KEY_INCOGNITO = "incognito_mode"
/* Dan: mod de confidentialitate DISTINCT de KEY_INCOGNITO si de KEY_DIRECT_NETWORK_OPEN.
 * Cand e true, filmele deschise extern prin DNO (flag MEDIA_DIRECT_NETWORK_OPEN) nu se
 * salveaza in istoric. NU activeaza/dezactiveaza functia DNO (aia = KEY_DIRECT_NETWORK_OPEN,
 * doar din Setari -> Retea). Inert daca DNO e oprit (niciun film nu primeste flag-ul). */
const val KEY_INCOGNITO_DNO = "incognito_dno"
const val KEY_LAST_WHATS_NEW = "last_whats_new"
const val KEY_SHOW_WHATS_NEW = "show_whats_new"
const val KEY_LAST_UPDATE_TIME = "last_update_time"
const val KEY_SHOW_UPDATE = "show_update"

// Playback settings category
const val KEY_AUDIO_LAST_PLAYLIST = "audio_list"
const val KEY_MEDIA_LAST_PLAYLIST = "media_list"
const val KEY_MEDIA_LAST_PLAYLIST_RESUME = "media_list_resume"
const val KEY_CURRENT_AUDIO = "current_song"
const val KEY_CURRENT_MEDIA = "current_media"
const val KEY_CURRENT_MEDIA_RESUME = "current_media_resume"
const val KEY_CURRENT_AUDIO_RESUME_TITLE = "key_current_audio_resume_title"
const val KEY_CURRENT_AUDIO_RESUME_ARTIST = "key_current_audio_resume_artist"
const val KEY_CURRENT_AUDIO_RESUME_THUMB = "key_current_audio_resume_thumb"
const val KEY_CURRENT_MEDIA_IS_AUDIO = "key_current_media_is_audio"

// AUDIO category
const val KEY_AUDIO_CURRENT_TAB = "key_audio_current_tab"
const val KEY_AUDIO_ALBUM_SONG_CURRENT_TAB = "key_audio_album_song_current_tab"

//UI
const val LIST_TITLE_ELLIPSIZE = "list_title_ellipsize"
const val KEY_VIDEO_JUMP_DELAY = "video_jump_delay"
const val KEY_VIDEO_LONG_JUMP_DELAY = "video_long_jump_delay"
const val KEY_VIDEO_DOUBLE_TAP_JUMP_DELAY = "video_double_tap_jump_delay"
const val KEY_AUDIO_JUMP_DELAY = "audio_jump_delay"
const val KEY_AUDIO_LONG_JUMP_DELAY = "audio_long_jump_delay"
const val KEY_AUDIO_FORCE_SHUFFLE = "audio_force_shuffle"
const val KEY_AUDIO_SHOW_TRACK_NUMBERS = "audio_show_track_numbers"
const val KEY_AUDIO_SHOW_CHAPTER_BUTTONS = "audio_show_chapter_buttons"
const val KEY_AUDIO_SHOW_BOOkMARK_BUTTONS = "audio_show_bookmark_buttons"
const val KEY_AUDIO_SHOW_BOOKMARK_MARKERS = "audio_show_bookmark_markers"
const val KEY_PERSISTENT_INCOGNITO = "persistent_incognito"
const val KEY_BROWSE_NETWORK = "browse_network"
const val KEY_VIDEOS_CARDS = "video_display_in_cards"
const val KEY_GROUP_VIDEOS = "video_min_group_length"


// AudioPlayer
const val AUDIO_SHUFFLING = "audio_shuffling"
const val MEDIA_SHUFFLING = "media_shuffling"
const val POSITION_IN_SONG = "position_in_song"
const val POSITION_IN_MEDIA = "position_in_media"
const val POSITION_IN_AUDIO_LIST = "position_in_audio_list"
const val POSITION_IN_MEDIA_LIST = "position_in_media_list"
const val SHOW_REMAINING_TIME = "show_remaining_time"
const val PREF_PLAYLIST_TIPS_SHOWN = "playlist_tips_shown"
const val PREF_AUDIOPLAYER_TIPS_SHOWN = "audioplayer_tips_shown"
const val KEY_MEDIALIBRARY_SCAN = "ml_scan"
const val KEY_SHOW_TRACK_INFO = "show_track_info"
const val ML_SCAN_ON = 0
const val ML_SCAN_OFF = 1

//Remote access
const val KEY_ENABLE_REMOTE_ACCESS = "enable_remote_access"
const val KEY_REMOTE_ACCESS_LAST_STATE_STOPPED = "remote_access_last_state_stopped"
const val KEY_REMOTE_ACCESS_ML_CONTENT = "remote_access_medialibrary_content"
const val REMOTE_ACCESS_FILE_BROWSER_CONTENT = "remote_access_file_browser_content"
const val REMOTE_ACCESS_NETWORK_BROWSER_CONTENT = "remote_access_network_browser_content"
const val REMOTE_ACCESS_HISTORY_CONTENT = "remote_access_history_content"
const val REMOTE_ACCESS_PLAYBACK_CONTROL = "remote_access_playback_control"
const val REMOTE_ACCESS_LOGS = "remote_access_logs"
const val KEYSTORE_PASSWORD = "keystore_encrypted_password"
const val KEYSTORE_PASSWORD_IV = "keystore_encrypted_password_iv"
const val ENCRYPTED_KEY_NAME = "encryption_key"
const val KEY_COOKIE_ENCRYPT_KEY = "cookie_encrypt_key"
const val KEY_COOKIE_SIGN_KEY = "cookie_sign_key"
const val KEY_REMOTE_ACCESS_INFO = "remote_access_info"

//Equalizer
const val KEY_CURRENT_EQUALIZER_ID = "current_equalizer_id"
const val KEY_EQUALIZER_ENABLED = "equalizer_enabled"


//Tips

const val PREF_TIPS_SHOWN = "video_player_tips_shown"
const val PREF_WIDGETS_TIPS_SHOWN = "widgets_tips_shown"
const val PREF_RESTORE_VIDEO_TIPS_SHOWN = "pref_restore_video_tips_shown"
const val PREF_SHOW_VIDEO_SETTINGS_DISCLAIMER = "pref_show_video_settings_disclaimer"

const val PREF_TV_UI = "tv_ui"
const val PLAYLIST_MODE_VIDEO = "playlist_mode_video"
const val PLAYLIST_MODE_AUDIO = "playlist_mode_audio"

const val SCREEN_ORIENTATION = "screen_orientation"
const val VIDEO_RESUME_TIME = "VideoResumeTime"
const val VIDEO_RESUME_URI = "VideoResumeUri"
const val ENABLE_SEEK_BUTTONS = "enable_seek_buttons"
const val SHOW_SEEK_IN_COMPACT_NOTIFICATION = "show_seek_in_compact_notification"
const val LOCKSCREEN_COVER = "lockscreen_cover"
const val ENABLE_DOUBLE_TAP_SEEK = "enable_double_tap_seek"
const val ENABLE_SWIPE_SEEK = "enable_swipe_seek"
const val ENABLE_DOUBLE_TAP_PLAY = "enable_double_tap_play"
const val ENABLE_VOLUME_GESTURE = "enable_volume_gesture"
const val ENABLE_BRIGHTNESS_GESTURE = "enable_brightness_gesture"
const val SCREENSHOT_MODE = "screenshot_mode"
const val ENABLE_SCALE_GESTURE = "enable_scale_gesture"
const val ENABLE_FASTPLAY = "enable_fastplay"
const val FASTPLAY_SPEED = "fastplay_speed"
const val SAVE_BRIGHTNESS = "save_brightness"
const val BRIGHTNESS_VALUE = "brightness_value"
const val POPUP_KEEPSCREEN = "popup_keepscreen"
const val POPUP_FORCE_LEGACY = "popup_force_legacy"
const val KEY_DAN_PIP_CENTER_MSG = "dan_pip_center_msg"   // Dan (2026-12-26): "Mesaj PIP in Google Launcher"
// Dan (2026-12-25): bifat (implicit) = fereastra PIP ramane si dupa iesirea din program; debifat = se inchide
const val KEY_DAN_PIP_OUTSIDE = "dan_pip_outside_player"
/** Dan (2026-12-31): "Iesire extern in fundal" - la iesirea din program ramane doar sunetul (ca butonul "fundal"); implicit oprita. */
const val KEY_DAN_PIP_EXIT_BACKGROUND = "dan_pip_exit_background"
/** Dan (2026-12-31): "Bara fundal" - banda de sus cat redarea merge in fundal in afara programului (DanBackgroundBar); implicit pornita.
 *  Oprita: tasta aleasa aduce direct PIP-ul. */
const val KEY_DAN_PIP_BACKGROUND_BAR = "dan_pip_bar"   // Dan (2026-12-31): bifa "Bara fundal"; implicit dupa box (DanBackgroundBar.onByDefault). Cheia din V1.56 - V1.58 se scria singura la deschiderea paginii
/** Dan (2026-12-29): instalare noua -> fereastra cu alegerea pentru PIP in afara programului, o singura data (DanPipFirstAsk). */
const val KEY_DAN_PIP_ASK_PENDING = "dan_pip_ask_pending"
/** Dan (2026-12-28): "Control PIP extern" - tasta care deschide / inchide meniul PIP in afara playerului, fara accesibilitate. */
const val KEY_DAN_PIP_CONTROL = "dan_pip_control"
const val DAN_PIP_CONTROL_VOLUME_2 = "two_volume"   // Dan (2026-12-29): VOLUME x2 adaptiv - doua apasari rapide, cu pauza inainte si dupa
// Dan (2026-12-31): VOLUME+VOLUME- : doua apasari rapide in directii OPUSE, oricare prima (nu incepe cu "volume": vezi danPipControlValue)
const val DAN_PIP_CONTROL_VOLUME_OPPOSITE = "opposite_volume"
/** numele ei pe ecran (nu se traduce), acelasi peste tot */
const val DAN_PIP_LABEL_VOLUME_OPPOSITE = "VOLUME+VOLUME-"
const val DAN_PIP_CONTROL_VOLUME_1 = "one_volume"   // Dan (2026-12-29): VOLUME x1 - o singura apasare, cu pauza inainte si dupa (nu incepe cu "volume": vezi danPipControlValue)

/** Dan (2026-12-30): VOLUME x3 scoasa; orice varianta veche salvata (volume, volume_3c ...) = VOLUME x2. Nimic ales (Dan 2026-12-29):
 *  pe televizor [tv] = VOLUME+VOLUME- (Dan 2026-12-31, era VOLUME x2), pe box = HOME. "mute_home" (HOME/MUTE, scoasa de Dan 2026-12-30) = HOME. */
fun danPipControlValue(saved: String?, tv: Boolean): String =
        if (saved == null) { if (tv) DAN_PIP_CONTROL_VOLUME_OPPOSITE else DAN_PIP_CONTROL_HOME }
        else if (saved.startsWith("volume")) DAN_PIP_CONTROL_VOLUME_2 else if (saved == "mute_home") DAN_PIP_CONTROL_HOME else saved

const val DAN_PIP_CONTROL_MUTE = "mute"
/** Dan (2026-12-31): "Card sistem" - nicio tasta; banda PIP spune "Deschide prin cardul de sistem". Implicit doar pe ecranul clasic Google (DanBackgroundBar.pipControl) */
const val DAN_PIP_CONTROL_CARD = "system_card"
const val DAN_PIP_CONTROL_HOME = "home"   // Dan (2026-12-30): doar HOME, in locul HOME/MUTE
// Dan (2026-11-20): "Suprafata (Surface)" - imaginea VLC intr-un strat video propriu (Android 10+)
const val DAN_SURFACE_LAYER = "dan_surface_layer"
const val SHOW_ORIENTATION_BUTTON = "show_orientation_button"
const val RESTORE_BACKGROUND_VIDEO = "restore_background_video"
const val LOCK_USE_SENSOR = "lock_use_sensor"
const val DISPLAY_UNDER_NOTCH = "display_under_notch"
const val ALLOW_FOLD_AUTO_LAYOUT = "allow_fold_auto_layout"
const val HINGE_ON_RIGHT = "hinge_on_right"
const val AUDIO_HINGE_ON_RIGHT = "audio_hinge_on_right"
const val TV_FOLDERS_FIRST = "tv_folders_first"
const val KEY_OBSOLETE_RESTORE_FILE_WARNED = "obsolete_restore_file_warned"

const val VIDEO_PAUSED = "VideoPaused"
const val VIDEO_SPEED = "VideoSpeed"
const val VIDEO_RATIO = "video_ratio"
const val LOGIN_STORE = "store_login"
const val KEY_PLAYBACK_SPEED_VIDEO_GLOBAL = "playback_speed_video_global"
const val KEY_PLAYBACK_SPEED_AUDIO_GLOBAL = "playback_speed_audio_global"
const val KEY_PLAYBACK_SPEED_VIDEO_GLOBAL_VALUE = "playback_speed_video_global_value"
const val KEY_PLAYBACK_SPEED_AUDIO_GLOBAL_VALUE = "playback_speed_audio_global_value"
const val KEY_INCOGNITO_PLAYBACK_SPEED_VIDEO_GLOBAL_VALUE = "incognito_playback_speed_video_global_value"
const val KEY_INCOGNITO_PLAYBACK_SPEED_AUDIO_GLOBAL_VALUE = "incognito_playback_speed_audio_global_value"
const val KEY_VIDEO_APP_SWITCH = "video_action_switch"
const val KEY_VIDEO_RANGE_DUMMY = "video_range_dummy"
const val KEY_PLAYLIST_MODE_DUMMY = "playlist_mode_dummy"
const val KEY_DAN_BUTTON_SHAPE = "dan_button_shape"
const val KEY_DAN_BUTTON_COLOR = "dan_button_color"
// Dan (2026-12-18): TEST tema (pachet de culori) aleasa din Teme -> butonul "Teme"; "" = fara tema, "blue" = tema albastra
const val KEY_DAN_THEME_PALETTE = "dan_theme_palette"
// Dan (2026-12-22): Teme -> "Culoare meniuri" (deocamdata doar fundalul pieselor din playlist); "grey" / lipsa = griul de pana acum
const val KEY_DAN_MENU_COLOR = "dan_menu_color"
// Dan (2026-12-22): Teme -> "Focus" - rama de selectie a butoanelor; "default" / lipsa = culoarea de focus de pana acum
const val KEY_DAN_FOCUS_COLOR = "dan_focus_color"
// Dan (2026-12-23): Teme -> "Rama PIP" - culoarea ramei ferestrei PIP; lipsa = culoarea butoanelor (ca pana acum)
const val KEY_DAN_PIP_FRAME_COLOR = "dan_pip_frame_color"
// Dan (2026-12-24): Teme -> "Forma rama" (rama PIP) / "Forma focus" (butoane + carduri): "" = Implicit, "bicolor" = cu linia alba
const val KEY_DAN_FRAME_SHAPE = "dan_frame_shape"
const val KEY_DAN_FOCUS_SHAPE = "dan_focus_shape"
const val DAN_SHAPE_BICOLOR = "bicolor"
const val DAN_SHAPE_TV = "tv"   // doar la "Forma rama": Bicolor + 2 antene deasupra
const val KEY_HISTORY_MAX_ITEMS = "history_max_items"
/* Dan (2026-09-27): bifa "Imagine" din Istoric redare. Bifata (implicit) = totul ca pana acum.
 * Debifata = pozele nu mai apar in randul History si nu mai primesc miniatura in file manager;
 * cartonasul generic ramane, iar deschiderea lor nu e atinsa deloc. */
const val KEY_DAN_IMAGES_ENABLED = "dan_images_enabled"
/* Dan (2026-11-23): latimea pozelor PROPRII ale cardurilor din randul History (500/600/700/800,
 * implicit 800). Independenta de restul programului (file manager, playlist), care ramane la
 * o singura latime fixa - vezi ThumbnailsProvider.REST_THUMB_WIDTH. */
const val KEY_DAN_HISTORY_THUMB_WIDTH = "dan_history_thumb_width"
/* Dan (2026-11-24): latimea miniaturilor din restul programului (file manager, playlist, liste):
 * 160/200/240/352, implicit 240. Independenta de KEY_DAN_HISTORY_THUMB_WIDTH. */
const val KEY_DAN_THUMB_WIDTH = "dan_thumb_width"
/* Dan (2026-11-24): "Miniaturi la deschidere" - pornita, file manager-ul si playlistul NU mai fac
 * miniaturi la rasfoire; miniatura unui film se face doar cand e redat, imediat. */
const val KEY_DAN_THUMBS_ON_OPEN = "dan_thumbs_on_open"
/** Dan (2026-12-28): Descarcare subtitrari -> "Ignora anul" (implicit pornita) */
const val KEY_DAN_SUBS_IGNORE_YEAR = "dan_subs_ignore_year"
/* Dan (2026-11-30): cartonasele generice (vectori) - bifat = vectorul direct, debifat = desenat o data intr-o poza la
 * latimea setata, tinuta in cache. Prima: tot programul in afara de History; a doua: randul History. */
const val KEY_DAN_VECTOR_THUMBS = "dan_vector_thumbs"
const val KEY_DAN_VECTOR_HISTORY_CARDS = "dan_vector_history_cards"
/* Dan (2026-12-06): bifa "Miniaturi dezactivate" (pentru teste) - fara miniaturi in playlist si file manager: locul
 * pozei ramane gol, doar textul; nici nu se mai cer/preincarca miniaturi acolo. History neatins. */
const val KEY_DAN_THUMBS_DISABLED = "dan_thumbs_disabled"
// Dan (2026-12-27): "Protectie blocare interfata" (Setari avansate -> Video) - vezi DanBlockProtection; implicit OPRITA
const val KEY_DAN_BLOCK_PROTECTION = "dan_block_protection"
/** Dan (2026-12-29): "Anunt catre sistem redare" (implicit PORNITA, doar TV). Debifata = sistemul nu afla ca se reda ceva: ecranul principal nu mai arata
 *  cartonasul "Se reda acum", ale carui barulete il redeseneaza de ~43 ori pe secunda (masurat pe Nokia, cu film in PIP). */
const val KEY_DAN_ANNOUNCE_PLAYBACK = "dan_announce_playback"
/* Dan (2026-11-27): "HDR psihovizual" (Setari -> Video, doar pe box) - cat e HDR, culorile interfetei
 * se inchid cu 30%. Vezi DanHdrUi. */
const val KEY_DAN_HDR_PSIHOVIZUAL = "dan_hdr_psihovizual"
/* Dan (2026-11-30): "HDR psihovizual dinamic" - se exclude cu cea de sus; butoanele se inchid doar cat un film HDR e pe
 * ecran complet (semnalul motorului); in PIP culori normale. Vezi DanHdrUi. */
const val KEY_DAN_HDR_PSIHOVIZUAL_DYN = "dan_hdr_psihovizual_dinamic"
// Dan (2026-11-28): "Compozitor video pe placa grafica" - motor de afisare separat (vout gles2). Oprita = programul identic.
const val KEY_DAN_GPU_COMPOSITOR = "dan_gpu_compositor"
const val KEY_DIRECT_NETWORK_OPEN = "direct_network_open"
const val KEY_PLAYLIST_DURATION_MODE = "playlist_duration_mode"
const val VIDEO_TRANSITION_SHOW = "video_transition_show"
const val VIDEO_HUD_TIMEOUT = "video_hud_timeout_in_s"
const val RESULT_RESCAN = Activity.RESULT_FIRST_USER + 1
const val RESULT_RESTART = Activity.RESULT_FIRST_USER + 2
const val RESULT_RESTART_APP = Activity.RESULT_FIRST_USER + 3
const val RESULT_UPDATE_SEEN_MEDIA = Activity.RESULT_FIRST_USER + 4
const val RESULT_UPDATE_ARTISTS = Activity.RESULT_FIRST_USER + 5

const val BETA_WELCOME = "beta_welcome"

const val PLAYBACK_HISTORY = "playback_history"
const val AUDIO_RESUME_PLAYBACK = "audio_resume_playback"
const val VIDEO_RESUME_PLAYBACK = "video_resume_playback"
const val RESUME_PLAYBACK = "resume_playback"
const val AUDIO_DUCKING = "audio_ducking"

const val AUDIO_DELAY_GLOBAL = "audio_delay_global"
const val AUDIO_PLAY_PROGRESS_MODE = "audio_play_progress_mode"
const val AUDIO_STOP_AFTER = "audio_stop_after"

const val LAST_LOCK_ORIENTATION = "last_lock_orientation"
const val INITIAL_PERMISSION_ASKED = "initial_permission_asked"
const val PERMISSION_NEVER_ASK = "permission_never_ask"
const val PERMISSION_NEXT_ASK = "permission_next_ask"

const val WIDGETS_BACKGROUND_LAST_COLORS = "widgets_background_last_colors"
const val WIDGETS_FOREGROUND_LAST_COLORS = "widgets_foreground_last_colors"
const val CUSTOM_POPUP_HEIGHT = "custom_popup_height"

const val SLEEP_TIMER_DEFAULT_INTERVAL = "sleep_timer_default_interval"
const val SLEEP_TIMER_DEFAULT_WAIT = "sleep_timer_default_wait"
const val SLEEP_TIMER_DEFAULT_RESET_INTERACTION = "sleep_timer_default_reset_interaction"
const val SLEEP_TIMER_WAIT = "sleep_timer_wait"
const val SLEEP_TIMER_RESET_INTERACTION = "sleep_timer_reset_interaction"

const val NOTIFICATION_PERMISSION_ASKED = "notification_permission_asked"
const val PLAYLIST_REPLACE = "playlist_replace"
const val HTTP_USER_AGENT = "http_user_agent"
const val DAV1D_THREAD_NUMBER = "dav1d_thread_number"
const val KEY_QUICK_PLAY = "quick_play"
const val KEY_QUICK_PLAY_DEFAULT = "quick_play_default"
const val KEY_AOUT = "aout"

const val KEY_VIDEO_FILTER_ADJUST = "video_filter_adjust"
const val KEY_IMAGE_ADJUST_BRIGHTNESS = "image_adjust_brightness"
const val KEY_IMAGE_ADJUST_CONTRAST = "image_adjust_contrast"
const val KEY_IMAGE_ADJUST_SATURATION = "image_adjust_saturation"
const val KEY_IMAGE_ADJUST_GAMMA = "image_adjust_gamma"
const val KEY_IMAGE_ADJUST_HUE = "image_adjust_hue"
// "Setari imagine HW" (motor gles2 + modulul glconv dan_adjust). Aceeasi conventie ca cele SW:
// 0..200, 100 = neutru; hue 0..360. Fara UI inca (setat manual). Vezi KEY_HW_IMAGE_ENGINE.
const val KEY_HW_IMAGE_BRIGHTNESS = "hw_image_brightness"
const val KEY_HW_IMAGE_CONTRAST = "hw_image_contrast"
const val KEY_HW_IMAGE_SATURATION = "hw_image_saturation"
const val KEY_HW_IMAGE_GAMMA = "hw_image_gamma"
const val KEY_HW_IMAGE_HUE = "hw_image_hue"
// Claritate HW (sub-ecran identic cu SW). Master = hw_video_filter_sharpen (checkbox);
// hw_image_sharpen = zecimi 0..20, trimis /10f -> 0.0..2.0 catre dan-hw-sharpen-sigma.
// hw_sharpen_mpeg2_sigma / hw_sharpen_mpeg4_sigma exista in UI dar sunt DUMMY (per-codec pe
// HW nu e inca decis) - nu le citeste nimic.
const val KEY_HW_VIDEO_FILTER_SHARPEN = "hw_video_filter_sharpen"
const val KEY_HW_IMAGE_SHARPEN = "hw_image_sharpen"
const val KEY_VIDEO_FILTER_SHARPEN = "video_filter_sharpen"
const val KEY_IMAGE_SHARPEN_SIGMA = "image_sharpen_sigma"
// Algoritm claritate: "sigma" (Laplacian VLC, implicit) sau "unsharp" (unsharp mask uniform,
// lumina liniara). Un comutator per meniu (SW / HW), global pe calea respectiva.
const val KEY_SHARPEN_ALGO = "sharpen_algo"
const val KEY_HW_SHARPEN_ALGO = "hw_sharpen_algo"
const val KEY_VIDEO_FILTER_GRADFUN = "video_filter_gradfun"
const val KEY_VIDEO_FILTER_POSTPROC = "video_filter_postproc"
const val KEY_SWSCALE_MODE = "swscale_mode"
const val KEY_CHROMA = "chroma"

const val KEY_AR_ALTERNATE_FULL = "ar_alternate_full"
const val KEY_AR_MODE = "ar_mode_selection"
const val KEY_AR_ALTERNATE_H264 = "ar_alternate_h264"
const val KEY_AR_ALTERNATE_HEVC = "ar_alternate_hevc"
const val KEY_AR_ALTERNATE_AV1 = "ar_alternate_av1"
const val KEY_AR_ALTERNATE_VP9 = "ar_alternate_vp9"
const val KEY_AR_ALTERNATE_MPEG4 = "ar_alternate_mpeg4"
const val KEY_AR_ALTERNATE_MPEG2VIDEO = "ar_alternate_mpeg2video"


const val KEY_HARDWARE_ACCELERATION = "hardware_acceleration"
const val KEY_ALWAYS_FAST_SEEK = "always_fast_seek"
const val KEY_AUDIO_PLAYER_SHOW_COVER = "audio_player_show_cover"
const val KEY_ENABLE_CLONE_MODE = "enable_clone_mode"
const val KEY_USER_DECLINED_STORAGE_ACCESS = "user_declined_storage_access"
const val KEY_METERED_CONNECTION = "metered_connection"

//Widgets
const val KEY_WIDGET_THEME = "widget_theme"
const val KEY_OPACITY = "opacity"
const val KEY_BACKGROUND_COLOR = "background_color"
const val KEY_FOREGROUND_COLOR = "foreground_color"


//TV
const val KEY_MEDIA_SEEN = "media_seen"

//Audio
const val KEY_IGNORE_HEADSET_MEDIA_BUTTON_PRESSES = "ignore_headset_media_button_presses"
const val KEY_ENABLE_HEADSET_DETECTION = "enable_headset_detection"
const val KEY_ENABLE_PLAY_ON_HEADSET_INSERTION = "enable_play_on_headset_insertion"
const val KEY_AUDIO_TASK_REMOVED = "audio_task_removed"
const val KEY_AUDIO_BOOST = "audio_boost"
const val KEY_SAVE_INDIVIDUAL_AUDIO_DELAY = "save_individual_audio_delay"
const val KEY_AUDIO_RESUME_CARD = "audio_resume_card"
const val KEY_AUDIO_PREFERRED_LANGUAGE = "audio_preferred_language"

//Video
const val KEY_VIDEO_MATCH_FRAME_RATE = "video_match_frame_rate"

//Subtitles
const val KEY_SUBTITLE_PREFERRED_LANGUAGE = "subtitle_preferred_language"


//UI
const val KEY_SET_LOCALE = "set_locale"
const val KEY_INCLUDE_MISSING = "include_missing"

//files
const val BROWSER_SHOW_HIDDEN_FILES = "browser_show_hidden_files"
const val BROWSER_SHOW_ONLY_MULTIMEDIA = "browser_show_only_multimedia"
const val BROWSER_DISPLAY_IN_CARDS = "browser_display_in_cards"

// Albums
const val ALBUMS_SHOW_TRACK_NUMBER = "albums_show_track_number"

//widgets
const val WIDGETS_PREVIEW_PLAYING = "widgets_preview_playing"

//OpenSubtitles
const val KEY_OPEN_SUBTITLES_USER = "open_subtitles_user"
const val KEY_OPEN_SUBTITLES_LIMIT = "open_subtitles_limit"


const val KEY_SAFE_MODE_PIN = "safe_mode_pin"
const val KEY_RESTRICT_SETTINGS = "restrict_settings"
const val KEY_SAFE_MODE = "safe_mode"


const val KEY_LAST_SESSION_CRASHED = "last_session_crashed"

const val ENABLE_ANDROID_AUTO_SPEED_BUTTONS = "enable_android_auto_speed_buttons"
const val ENABLE_ANDROID_AUTO_SEEK_BUTTONS = "enable_android_auto_seek_buttons"

//VLC options
const val KEY_CUSTOM_LIBVLC_OPTIONS = "custom_libvlc_options"
const val KEY_SUBTITLES_COLOR = "subtitles_color"
const val KEY_AUDIO_DIGITAL_OUTPUT = "audio_digital_output"
/* Dan (2026-11-24): Setari -> Audio -> "Iesire audio": auto / stereo / passthrough (se exclud),
 * implicit stereo (2026-11-25). Inlocuieste bifa audio_digital_output (tinuta in sincron = passthrough). */
const val KEY_DAN_AUDIO_OUTPUT = "dan_audio_output"
const val KEY_ENABLE_TIME_STRETCHING_AUDIO = "enable_time_stretching_audio"
const val KEY_SUBTITLE_TEXT_ENCODING = "subtitle_text_encoding"
const val KEY_ENABLE_FRAME_SKIP = "enable_frame_skip"
const val KEY_ENABLE_VERBOSE_MODE = "enable_verbose_mode"
const val KEY_ENABLE_CASTING = "enable_casting"
const val KEY_CASTING_AUDIO_ONLY = "casting_audio_only"
const val KEY_CASTING_PASSTHROUGH = "casting_passthrough"
const val KEY_CASTING_QUALITY = "casting_quality"
const val KEY_DEBLOCKING = "deblocking"
const val KEY_NETWORK_CACHING_VALUE = "network_caching_value"
const val KEY_SUBTITLES_SIZE = "subtitles_size"
const val KEY_SUBTITLES_BOLD = "subtitles_bold"
const val KEY_SUBTITLES_BACKGROUND_COLOR = "subtitles_background_color"
const val KEY_SUBTITLES_COLOR_OPACITY = "subtitles_color_opacity"
const val KEY_SUBTITLES_BACKGROUND_COLOR_OPACITY = "subtitles_background_color_opacity"
const val KEY_SUBTITLES_BACKGROUND = "subtitles_background"
const val KEY_SUBTITLES_OUTLINE = "subtitles_outline"
const val KEY_SUBTITLES_OUTLINE_SIZE = "subtitles_outline_size"
const val KEY_SUBTITLES_OUTLINE_COLOR = "subtitles_outline_color"
const val KEY_SUBTITLES_OUTLINE_COLOR_OPACITY = "subtitles_outline_color_opacity"
const val KEY_SUBTITLES_SHADOW = "subtitles_shadow"
const val KEY_SUBTITLES_SHADOW_COLOR = "subtitles_shadow_color"
const val KEY_SUBTITLES_SHADOW_COLOR_OPACITY = "subtitles_shadow_color_opacity"
const val KEY_SUBTITLES_AUTOLOAD = "subtitles_autoload"
const val KEY_OPENGL = "opengl"
// "Setari imagine HW": forteaza vout gles2 + modulul glconv "dan_adjust" pentru procesarea
// imaginii pe calea HW opaca. Fara UI inca (setat manual). Fallback la android-opaque daca gles2 esueaza.
const val KEY_HW_IMAGE_ENGINE = "hw_image_engine"
const val KEY_HW_FORCE_4K = "hw_force_4k"   // Dan (2026-12-27): Setari imagine HW - "Activeaza pana la 4K"
const val KEY_SW_FORCE_4K = "sw_force_4k"   // Dan (2026-12-27): aceeasi bifa la Setari imagine SW
// Dan (2026-12-27): glisorul de sub bifa - treapta din DAN_MAX_RES (implicit prima = 1080p, Dan 2026-12-29; din 27.12 era ultima)
const val KEY_HW_MAX_RES = "hw_max_res"
const val KEY_SW_MAX_RES = "sw_max_res"
val DAN_MAX_RES = intArrayOf(1080, 1200, 1300, 1440, 1600, 1800, 2160)

/** Limita functiilor de imagine, in linii: 1080 cu bifa oprita, altfel treapta glisorului. */
fun danMaxRes(pref: SharedPreferences, hw: Boolean): Int =
        if (!pref.getBoolean(if (hw) KEY_HW_FORCE_4K else KEY_SW_FORCE_4K, false)) 1080
        else DAN_MAX_RES[pref.getInt(if (hw) KEY_HW_MAX_RES else KEY_SW_MAX_RES, 0).coerceIn(0, DAN_MAX_RES.lastIndex)]

//Control settings
const val KEY_BLURRED_COVER_BACKGROUND = "blurred_cover_background"


//Advanced
const val KEY_PREFER_SMBV1 = "prefer_smbv1"
const val KEY_AUDIO_REPLAY_GAIN_ENABLE = "audio-replay-gain-enable"
const val KEY_AUDIO_REPLAY_GAIN_PEAK_PROTECTION = "audio-replay-gain-peak-protection"
const val KEY_AUDIO_REPLAY_GAIN_MODE = "audio-replay-gain-mode"
const val KEY_AUDIO_REPLAY_GAIN_DEFAULT = "audio-replay-gain-default"
const val KEY_AUDIO_REPLAY_GAIN_PREAMP = "audio-replay-gain-preamp"
const val KEY_PREFERRED_RESOLUTION = "preferred_resolution"

//Auto
const val KEY_ANDROID_AUTO_QUEUE_FORMAT_VAL = "android_auto_queue_format_val"
const val KEY_ANDROID_AUTO_QUEUE_INFO_POS_VAL = "android_auto_queue_info_pos_val"
const val KEY_ANDROID_AUTO_TITLE_SCALE_VAL = "android_auto_title_scale_val"
const val KEY_ANDROID_AUTO_SUBTITLE_SCALE_VAL = "android_auto_subtitle_scale_val"



//To exclude
const val KEY_NAVIGATOR_SCREEN_UNSTABLE = "navigator_screen_unstable"
const val KEY_FRAGMENT_ID = "fragment_id"


class DeviceInfo(context: Context) {
    val pm = context.packageManager
    val hasTsp = pm.hasSystemFeature("android.hardware.touchscreen")
    val isAndroidTv = pm.hasSystemFeature("android.software.leanback")
    val isChromeBook = pm.hasSystemFeature("org.chromium.arc.device_management")
    val isTv = isAndroidTv || !isChromeBook && !hasTsp
}

@Suppress("UNCHECKED_CAST")
fun SharedPreferences.putSingle(key: String, value: Any) {
    when(value) {
        is Boolean -> edit { putBoolean(key, value) }
        is Int -> edit { putInt(key, value) }
        is Float -> edit { putFloat(key, value) }
        is Long -> edit { putLong(key, value) }
        is String -> edit { putString(key, value) }
        is List<*> -> edit { putStringSet(key, value.toSet() as Set<String>) }
        is Set<*> -> edit { putStringSet(key, value.toSet() as Set<String>) }
        else -> throw IllegalArgumentException("value $value class is invalid!")
    }
}

/**
 * Force an [Int] to be in a reange else set it to a default value
 *
 * @param min the minimum value to accept
 * @param max the maximum value to accept
 * @param defautValue the default value to return if it's not in the range
 * @return an [Int] in the range
 */
fun Int.coerceInOrDefault(min: Int, max: Int, defautValue: Int) = if (this < min || this > max) defautValue else this

fun deleteSharedPreferences(context: Context, name: String): Boolean {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
        return context.deleteSharedPreferences(name)
    } else {
        context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        val dir = File(context.applicationInfo.dataDir, "shared_prefs")
        return File(dir, "$name.xml").delete()
    }
}