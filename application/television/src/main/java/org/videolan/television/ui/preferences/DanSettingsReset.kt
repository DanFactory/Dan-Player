/*
 * Dan player
 * Copyright (C) 2026 Daniel Iorga
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 */

package org.videolan.television.ui.preferences

import android.content.Context
import org.videolan.television.ui.DanButtonTheme
import org.videolan.tools.*

/**
 * Dan (2026-12-30): Setari -> "Resetare setari" - setarile ajung EXACT ca la o instalare noua.
 *  Se sterge TOT din fisierul de setari, in afara de ce e in KEEP (date, nu setari). Inainte (20.12) se stergeau doar cheile citite
 *  din ecranele XML: cele salvate sub alt nume ("Doar software", Aspect Ratio, cache retea...) si cele alese din player ramaneau.
 *  O setare noua se reseteaza singura; aici se adauga DOAR datele noi care trebuie sa ramana.
 *  Raman: History, playlisturi, reluari, scurtaturi, servere, biblioteca, conturi, PIN, permisiuni si, din 27.12, TEMA + wallpaper-ul.
 */
object DanSettingsReset {

    private val KEEP = setOf(
            // versiuni si pasi facuti o singura data
            KEY_CURRENT_SETTINGS_VERSION, KEY_CURRENT_SETTINGS_VERSION_AFTER_LIBVLC_INSTANTIATION, KEY_CURRENT_MAJOR_VERSION,
            "first_run", PREF_TV_UI, KEY_TV_ONBOARDING_DONE, KEY_LAST_WHATS_NEW, KEY_SHOW_WHATS_NEW, KEY_LAST_UPDATE_TIME, BETA_WELCOME,
            "dan_box_presets_done", "dan_box_recognized", "dan_touch_gl_auto_done", "dan_watch_next_purged", "dan_hdr_psihovizual_init",
            "dan_gles3_test", "dan_hw_profile_mem", KEY_DAN_PIP_ASK_PENDING, "widget_migration_key", "tv_channel_id",
            KEY_OBSOLETE_RESTORE_FILE_WARNED, PREF_SHOW_VIDEO_SETTINGS_DISCLAIMER, KEY_NAVIGATOR_SCREEN_UNSTABLE, KEY_LAST_SESSION_CRASHED,
            // sfaturile deja aratate
            PREF_PLAYLIST_TIPS_SHOWN, PREF_AUDIOPLAYER_TIPS_SHOWN, PREF_TIPS_SHOWN, PREF_WIDGETS_TIPS_SHOWN, PREF_RESTORE_VIDEO_TIPS_SHOWN,
            // permisiuni
            INITIAL_PERMISSION_ASKED, NOTIFICATION_PERMISSION_ASKED, PERMISSION_NEVER_ASK, PERMISSION_NEXT_ASK,
            KEY_USER_DECLINED_STORAGE_ACCESS, "user_declined_settings_access",
            // biblioteca, servere, scurtaturi, DVD
            KEY_MEDIALIBRARY_SCAN, "dan_added_servers", "dan_servers_on_home", "dan_dvd_whole_uris", "dan_media_item_hidden",
            // ultima redare (reluare)
            KEY_AUDIO_LAST_PLAYLIST, KEY_MEDIA_LAST_PLAYLIST, KEY_MEDIA_LAST_PLAYLIST_RESUME, KEY_CURRENT_AUDIO, KEY_CURRENT_MEDIA,
            KEY_CURRENT_MEDIA_RESUME, KEY_CURRENT_AUDIO_RESUME_TITLE, KEY_CURRENT_AUDIO_RESUME_ARTIST, KEY_CURRENT_AUDIO_RESUME_THUMB,
            KEY_CURRENT_MEDIA_IS_AUDIO, POSITION_IN_SONG, POSITION_IN_MEDIA, POSITION_IN_AUDIO_LIST, POSITION_IN_MEDIA_LIST,
            VIDEO_RESUME_TIME, VIDEO_RESUME_URI, VIDEO_PAUSED,
            // conturi, PIN, chei
            KEY_SAFE_MODE_PIN, LOGIN_STORE, KEY_OPEN_SUBTITLES_USER, KEY_OPEN_SUBTITLES_LIMIT, KEYSTORE_PASSWORD, KEYSTORE_PASSWORD_IV,
            ENCRYPTED_KEY_NAME, KEY_COOKIE_ENCRYPT_KEY, KEY_COOKIE_SIGN_KEY, "valid_sessions",
            // tema si wallpaper-ul (revin doar din Teme -> "Implicit")
            "dan_custom_colors", "dan_wallpaper_type", "dan_wallpaper_install_pending") + DanButtonTheme.THEME_KEYS

    /** "tree_uri_" = accesul dat pe un card / stick; "custom_equalizer_" = egalizatoare proprii vechi, inca nemutate in baza de date;
     *  "isolated_thumb_source_" = poza de pe cardul fiecarui playlist. */
    private val KEEP_PREFIX = listOf("tree_uri_", "custom_equalizer_", "isolated_thumb_source_")

    fun reset(ctx: Context) {
        val prefs = Settings.getInstance(ctx)
        val editor = prefs.edit()
        prefs.all.keys.filter { k -> k !in KEEP && KEEP_PREFIX.none { k.startsWith(it) } }.forEach { editor.remove(it) }
        // ce mai scrie prima instalare pe drum (VersionMigration 1 si 4)
        editor.putString(KEY_APP_THEME, androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO.toString()).putInt(VIDEO_HUD_TIMEOUT, 4)
        editor.commit()
        // fisierul MIDI SoundFont ales din Audio
        org.videolan.resources.VLCOptions.getSoundFontFile(ctx).delete()
        // Dan (2026-12-20): apoi exact ce face PRIMA INSTALARE, in aceeasi ordine:
        // 1) setul general de instalare (PIP = PIP, wallpaper animat cu PIP, DNO, playlisturi izolate, HDR, Setari imagine oprite, subtitrari...)
        org.videolan.vlc.util.ImageSettingsPresets.applyInstallPresets(prefs)
        // HDR psihovizual: la instalare se scrie explicit oprit (DanHdrUi)
        prefs.edit().putBoolean(org.videolan.tools.KEY_DAN_HDR_PSIHOVIZUAL, false).commit()
        // 2) pragurile de pixeli (la pornire se scriu o data din ecranul lor)
        androidx.preference.PreferenceManager.setDefaultValues(ctx, org.videolan.television.R.xml.preferences_codec_control, true)
        // 3) presetarile per box (lista box-urilor) - fiecare box isi primeste iar presetarile lui
        org.videolan.vlc.util.DanBoxPresets.applyAfterReset(ctx)
    }
}
