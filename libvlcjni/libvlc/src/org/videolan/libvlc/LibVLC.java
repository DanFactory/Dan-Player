/*****************************************************************************
 * LibVLC.java
 *****************************************************************************
 * Copyright © 2010-2013 VLC authors and VideoLAN
 *
 * This program is free software; you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation; either version 2.1 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with this program; if not, write to the Free Software Foundation,
 * Inc., 51 Franklin Street, Fifth Floor, Boston MA 02110-1301, USA.
 *****************************************************************************/

package org.videolan.libvlc;

import android.content.Context;
import android.util.Log;

import androidx.annotation.Nullable;

import org.videolan.libvlc.interfaces.AbstractVLCEvent;
import org.videolan.libvlc.interfaces.ILibVLC;
import org.videolan.libvlc.util.HWDecoderUtil;

import java.util.ArrayList;
import java.util.List;

@SuppressWarnings("unused, JniMissingFunction")
public class LibVLC extends VLCObject<ILibVLC.Event> implements ILibVLC {
    private static final String TAG = "VLC/LibVLC";

    final Context mAppContext;

    public static class Event extends AbstractVLCEvent {
        protected Event(int type) {
            super(type);
        }
    }

    /**
     * Create a LibVLC withs options
     *
     * @param options
     */
    public LibVLC(Context context, List<String> options) {
        mAppContext = context.getApplicationContext();
        loadLibraries();

        if (options == null)
            options = new ArrayList<>();
        boolean setAout = true, setChroma = true;
        // check if aout/vout options are already set
        for (String option : options) {
            if (option.startsWith("--aout="))
                setAout = false;
            if (option.startsWith("--android-display-chroma"))
                setChroma = false;
            if (!setAout && !setChroma)
                break;
        }

        // set aout/vout options if they are not set
        if (setAout || setChroma) {
            if (setAout) {
                final HWDecoderUtil.AudioOutput hwAout = HWDecoderUtil.getAudioOutputFromDevice();
                if (hwAout == HWDecoderUtil.AudioOutput.OPENSLES)
                    options.add("--aout=opensles");
                else
                    options.add("--aout=android_audiotrack");
            }
            if (setChroma) {
                options.add("--android-display-chroma");
                options.add("RV16");
            }
        }
        nativeNew(options.toArray(new String[options.size()]), context.getDir("vlc", Context.MODE_PRIVATE).getAbsolutePath());
    }

    /**
     * Create a LibVLC
     */
    public LibVLC(Context context) {
        this(context, null);
    }

    /**
     * Get the libVLC version
     *
     * @return the libVLC version string
     */
    public static native String version();

    /**
     * Get the libVLC major version
     *
     * @return the libVLC major version, always >= 3
     */
    public static native int majorVersion();

    /**
     * Get the libVLC compiler
     *
     * @return the libVLC compiler string
     */
    public static native String compiler();

    /**
     * Get the libVLC changeset
     *
     * @return the libVLC changeset string
     */
    public static native String changeset();

    @Override
    protected ILibVLC.Event onEventNative(int eventType, long arg1, long arg2, float argf1, @Nullable String args1) {
        return null;
    }

    @Override
    public Context getAppContext() {
        return mAppContext;
    }

    @Override
    protected void onReleaseNative() {
        nativeRelease();
    }

    /**
     * Sets the application name. LibVLC passes this as the user agent string
     * when a protocol requires it.
     *
     * @param name human-readable application name, e.g. "FooBar player 1.2.3"
     * @param http HTTP User Agent, e.g. "FooBar/1.2.3 Python/2.6.0"
     */
    public void setUserAgent(String name, String http) {
        nativeSetUserAgent(name, http);
    }

    /**
     * Dan (2026-09-27): copiaza un fisier de pe retea intr-un fisier local, fara sa-l decodeze.
     *
     * Folosit pentru miniaturile de card la imaginile din retea: decodorul Androidului nu stie sa
     * citeasca o cale de retea, VLC stie. Aici se aduc doar octetii; miniatura se face mai departe
     * cu mecanismul obisnuit, care citeste la scara redusa.
     *
     * @param url      calea sursa, asa cum o stie VLC (smb://, ftp://, http://, ...)
     * @param destPath calea fisierului local care se scrie; la orice esec e stearsa
     * @param maxBytes limita de octeti; peste ea nu se descarca (nu e limita de memorie, ci de
     *                 trafic prin retea pentru un simplu cartonas)
     * @return true daca fisierul local e complet si nevid
     */
    public boolean fetchToFile(String url, String destPath, long maxBytes) {
        return nativeDanFetchToFile(url, destPath, maxBytes);
    }

    /**
     * Dan (2026-12-04): "PIP SDR 2" - fereastra PIP SDR 2 deschisa (true) / inchisa (false). O citeste DOAR
     * decodorul separat dan_pip_sdr, la pornire; motorul original nu e atins.
     */
    public void danSetPipSdr2(boolean on) {
        if (isReleased()) return;
        nativeDanSetPipSdr2(on);
    }

    /** Dan (2026-12-05, H264): memoria "profil nedeclarat" (ex. "video/avc:110=1;"), data motorului / citita inapoi. */
    public void danSetHwProfileMem(String mem) {
        if (isReleased()) return;
        nativeDanSetHwProfileMem(mem != null ? mem : "");
    }

    public String danGetHwProfileMem() {
        if (isReleased()) return "";
        final String s = nativeDanGetHwProfileMem();
        return s != null ? s : "";
    }

    /** Dan (2026-12-05): tipul filmului curent decis de motor - 0 SDR, 1 SDR gama larga, 2 HLG, 3 PQ. */
    public int danGetHdrKind() {
        if (isReleased()) return 0;
        return nativeDanGetHdrKind();
    }

    /** Dan (2026-12-06): PIP SDR 2 - contorul primului cadru SDR scos de decodorul dan_pip_sdr (creste la fiecare pornire). */
    public int danGetPipSdr2Frame() {
        if (isReleased()) return 0;
        return nativeDanGetPipSdr2Frame();
    }

    /** Dan (2026-12-06): contorul cadrelor afisate (android_display / gles2) - PIP: negrul din rama se ascunde la primul cadru. */
    public int danGetVoutFrame() {
        if (isReleased()) return 0;
        return nativeDanGetVoutFrame();
    }

    /** Dan (2026-12-06): fereastra PIP a unui mod PIP View - 0 nu, 1 PIP View activ, 2 cu motorul PIP SDR. Setarile de
     *  imagine nu ating PIP-ul cu PIP View activ (afisajul gles2 si modulul dan_adjust citesc valoarea). */
    public void danSetPipViewWin(int mode) {
        if (isReleased()) return;
        nativeDanSetPipViewWin(mode);
    }

    private native void nativeDanSetPipViewWin(int mode);

    /** Dan (2026-12-11): "Subtitrari in PIP" debifata - motorul PIP SDR (gles2 propriu, filme HDR) nu picteaza subtitrarea. */
    public void danSetPipNoSubs(boolean on) {
        if (isReleased()) return;
        nativeDanSetPipNoSubs(on);
    }

    private native void nativeDanSetPipNoSubs(boolean on);

    /** Dan (2026-12-12): PIP SDR cu tranzitie ("Fara tranzitie" oprit) - la repornirea pistei video motorul reia imaginea
     *  de la cadrul-cheie anterior (blocuri pastrate), nu asteapta urmatorul cadru-cheie. */
    public void danSetGopReplay(boolean on) {
        if (isReleased()) return;
        nativeDanSetGopReplay(on);
    }

    private native void nativeDanSetGopReplay(boolean on);

    /** Dan (2026-12-30): TV, "fundal" din meniul PIP - vezi es_out.c "DAN GOP". Pus INAINTE de oprirea pistei video. */
    public void danSetGopBg(boolean on) {
        if (isReleased()) return;
        nativeDanSetGopBg(on);
    }

    private native void nativeDanSetGopBg(boolean on);

    /** Dan (2026-12-06): optiunea HDR "709" - filmul in PIP (true) / pe ecran intreg (false): prioritatea firului video. */
    public void danSet709Pip(boolean on) {
        if (isReleased()) return;
        nativeDanSet709Pip(on);
    }

    private native void nativeDanSet709Pip(boolean on);

    /** Dan (2026-12-06): transferul HDR din fluxul video al filmului curent (6 = PQ, 8 = HLG, 0 = altceva), citit de motor
     *  la deschiderea decodorului, inainte de primul cadru - independent de container si de box. */
    public int danGetBsTransfer() {
        if (isReleased()) return 0;
        return nativeDanGetBsTransfer();
    }

    private native int nativeDanGetBsTransfer();

    /* JNI */
    private native void nativeNew(String[] options, String homePath);

    private native int nativeDanGetVoutFrame();

    /** Dan (2026-12-06): numarul celui mai nou afisaj deschis - doar el numara cadre (dan-vout-frame). */
    public int danGetVoutGen() {
        if (isReleased()) return 0;
        return nativeDanGetVoutGen();
    }

    private native int nativeDanGetVoutGen();

    /** Dan (2026-12-29): film dovedit SDR peste 1080p, desenat acum prin GLES cu modulul de imagine. */
    public boolean danIsGlesSdrBig() {
        if (isReleased()) return false;
        return nativeDanIsGlesSdrBig();
    }

    private native boolean nativeDanIsGlesSdrBig();

    private native boolean nativeDanFetchToFile(String url, String destPath, long maxBytes);

    private native void nativeDanSetPipSdr2(boolean on);

    private native void nativeDanSetHwProfileMem(String mem);

    private native String nativeDanGetHwProfileMem();

    private native int nativeDanGetHdrKind();

    private native int nativeDanGetPipSdr2Frame();

    private native void nativeRelease();

    private native void nativeSetUserAgent(String name, String http);

    private static boolean sLoaded = false;

    public static synchronized void loadLibraries() {
        if (sLoaded)
            return;
        sLoaded = true;

        try {
            System.loadLibrary("c++_shared");
        } catch (UnsatisfiedLinkError ule) {
            Log.e(TAG, "Can't load c++_shared library");
        } catch (SecurityException se) {
            Log.e(TAG, "Encountered a security issue when loading c++_shared library");
        }

        try {
            System.loadLibrary("vlc");
            System.loadLibrary("vlcjni");
        } catch (UnsatisfiedLinkError ule) {
            Log.e(TAG, "Can't load vlcjni library: " + ule);
            /// FIXME Alert user
            System.exit(1);
        } catch (SecurityException se) {
            Log.e(TAG, "Encountered a security issue when loading vlcjni library: " + se);
            /// FIXME Alert user
            System.exit(1);
        }
    }
}
