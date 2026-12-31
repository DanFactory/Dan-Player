package org.videolan.vlc.media

import android.content.Context
import android.net.Uri
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Log
import android.widget.Toast
import androidx.annotation.MainThread
import androidx.core.net.toUri
import androidx.lifecycle.MutableLiveData
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.actor
import org.videolan.BuildConfig
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.RendererItem
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.interfaces.IMediaList
import org.videolan.libvlc.interfaces.IVLCVout
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.resources.VLCInstance
import org.videolan.resources.VLCOptions
import org.videolan.resources.util.CodecHardwareManager
import org.videolan.tools.KEY_EQUALIZER_ENABLED
import org.videolan.tools.*
import org.videolan.vlc.*
import org.videolan.vlc.gui.dialogs.VideoTracksDialog
import org.videolan.vlc.gui.dialogs.adapters.VlcTrack
import org.videolan.vlc.repository.EqualizerRepository
import org.videolan.vlc.repository.SlaveRepository
import java.util.Locale
import kotlin.math.absoluteValue

class PlayerController(val context: Context) : IVLCVout.Callback, MediaPlayer.EventListener, CoroutineScope {
    override val coroutineContext = Dispatchers.Main.immediate + SupervisorJob()

    //    private val exceptionHandler by lazy(LazyThreadSafetyMode.NONE) { CoroutineExceptionHandler { _, _ -> onPlayerError() } }
    private val playerContext by lazy(LazyThreadSafetyMode.NONE) { newSingleThreadContext("vlc-player") }
    private val settings by lazy(LazyThreadSafetyMode.NONE) { Settings.getInstance(context) }
    val progress by lazy(LazyThreadSafetyMode.NONE) { MutableLiveData<Progress>().apply { value = Progress() } }
    val speed by lazy(LazyThreadSafetyMode.NONE) { MutableLiveData<Float>().apply { value = 1.0F } }
    private val slaveRepository by lazy { SlaveRepository.getInstance(context) }

    var mediaplayer = newMediaPlayer()
        private set
    var switchToVideo = false
    var seekable = false
    var pausable = false
    var previousMediaStats: IMedia.Stats? = null
        private set
    @Volatile var hasRenderer = false
        private set
    var isManualAR = false
    var currentMediaWrapper: MediaWrapper? = null

    fun getVout(): IVLCVout? = mediaplayer.vlcVout

    fun canDoPassthrough() = mediaplayer.hasMedia() && !mediaplayer.isReleased && mediaplayer.canDoPassthrough()

    fun getMedia(): IMedia? = mediaplayer.media

    fun play() {
        if (mediaplayer.danIsFilmBlocked()) {   // Dan (2026-12-27): "Protectie blocare interfata" - pauza definitiva
            org.videolan.vlc.util.DanBlockProtection.showMessage()
            return
        }
        if (mediaplayer.hasMedia() && !mediaplayer.isReleased) mediaplayer.play()
    }

    fun pause(): Boolean {
        if (isPlaying() && mediaplayer.hasMedia() && pausable) {
            mediaplayer.pause()
            return true
        }
        return false
    }

    fun stop() {
        if (mediaplayer.hasMedia() && !mediaplayer.isReleased) {
            mediaplayer.stop()
            mediaplayer.aspectRatio = null
            isManualAR = false
            danLayerPlaybackStopped()
            org.videolan.vlc.util.DanHdrUi.onPlaybackStopped() // Dan (2026-11-30): "dinamic" - butoanele revin imediat
        }
        setPlaybackStopped()
    }

    /** Dan (2026-11-24): oprire reala -> "Suprafata" poate face strat nou la filmul urmator. */
    private fun danLayerPlaybackStopped() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q)
            org.videolan.vlc.gui.video.DanSurfaceLayer.onPlaybackStopped()
    }

    private fun releaseMedia() = mediaplayer.media?.let {
        it.setEventListener(null)
        it.release()
    }

    private var mediaplayerEventListener: MediaPlayerEventListener? = null
    internal suspend fun startPlayback(media: IMedia, listener: MediaPlayerEventListener, time: Long) {
        if (org.videolan.tools.DanDiag.INST) android.util.Log.i("DIAG_INST", "startPlayback '${media.uri?.lastPathSegment}' " +
                "player=${System.identityHashCode(mediaplayer)} motorPlayer=$danPlayerEngine motorCurent=${System.identityHashCode(VLCInstance.getInstance(context))}")
        mediaplayerEventListener = listener
        resetPlaybackState(time, media.duration)
        // Dan (2026-11-23): raportul fortat e o setare a PLAYERULUI, nu a filmului - fara asta,
        // raportul filmului anterior (ex. 16:9, 960:409) ramanea pe filmul nou din lista (PIP),
        // iar la MPEG SW (pista 0x0) nimic nu-l mai corecta. Ca in stop().
        if (!mediaplayer.isReleased) mediaplayer.aspectRatio = null
        isManualAR = false
        mediaplayer.setEventListener(null)
        // Dan (2026-11-25): "film nou = suprafata noua". Filmul vechi avea imagine (pe stratul
        // "Suprafata")? Motorul ii distruge iesirea video la schimbarea filmului (media_player.c),
        // iar aici, inainte de play(), stratul e inlocuit cu unul nou (DanSurfaceLayer.renewForNextFilm).
        val danRenewLayer = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q
                && !mediaplayer.isReleased && mediaplayer.hasMedia() && mediaplayer.videoTracksCount > 0
                && org.videolan.vlc.gui.video.DanSurfaceLayer.voutOnLayer
        // Dan (2026-11-29): bifa "TextureView HDR" - motorul porneste filmul HDR intai pe SurfaceTexture (display.c),
        // ca mutarea ulterioara in PIP pe TextureView sa fie fluenta. Bifa oprita = nimic schimbat.
        // Dan (2026-12-02): pregatirea OPRITA - motorul TextureView merge acum pe drumul clasic (filmul legat direct de
        // TextureView, cu repornire), nu mai muta decodorul fara repornire. Conditia veche pastrata dupa "false &&".
        org.videolan.libvlc.AWindow.sDanTexturePrep = false && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q
                && (settings.getString(org.videolan.vlc.gui.video.PopupManager.DAN_PIP_VIEW, null)
                    ?: (if (settings.getBoolean(org.videolan.vlc.gui.video.PopupManager.DAN_TEXTURE_HDR, false)) org.videolan.vlc.gui.video.PopupManager.PV_TEX_SDR else "")
                    ).let { it == org.videolan.vlc.gui.video.PopupManager.PV_TEX_SDR || it == org.videolan.vlc.gui.video.PopupManager.PV_TEX_SDR_SEP }   // Dan (2026-12-01): PIP View C sau D
        withContext(Dispatchers.IO) { if (!mediaplayer.isReleased) mediaplayer.media = media.apply { if (hasRenderer) parse() } }
        if (danRenewLayer && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q && !mediaplayer.isReleased)
            (mediaplayer.vlcVout as? org.videolan.libvlc.AWindow)?.let {
                org.videolan.vlc.gui.video.DanSurfaceLayer.renewForNextFilm(it)
            }
        
        // Primul proces: Ajustăm timpul (200ms) pentru a permite inițializarea pistelor
        launch {
            delay(200)
            updateVideoAspectRatio()
        }

        mediaplayer.setEventListener(this@PlayerController)
        if (!mediaplayer.isReleased) {
            if (Settings.getInstance(context).getBoolean(KEY_EQUALIZER_ENABLED, false)) withContext(Dispatchers.IO) {
                val repository = EqualizerRepository.getInstance(context)
                mediaplayer.setEqualizer(repository.getCurrentEqualizer(context).getEqualizer())
            }
            mediaplayer.setVideoTitleDisplay(MediaPlayer.Position.Disable, 0)
            mediaplayer.play()
        }
    }

    private fun resetPlaybackState(time: Long, duration: Long) {
        seekable = true
        pausable = true
        lastTime = time
        updateProgress(time, duration)
    }

    @MainThread
    fun restart() {
        val mp = mediaplayer
        val volume:Int? = if (!mp.isReleased) mp.volume else null
        mediaplayer = newMediaPlayer()
        volume?.let {
            if (it > 100) {
                mediaplayer.volume = it
            }
        }
        release(mp)
    }

    fun setPosition(position: Float) {
        if (seekable && mediaplayer.hasMedia() && !mediaplayer.isReleased) mediaplayer.position = position
    }

    fun setTime(time: Long, fast:Boolean = false) {
        if (seekable && mediaplayer.hasMedia() && !mediaplayer.isReleased) mediaplayer.setTime(time, fast)
    }

    fun isPlaying() = playbackState == PlaybackStateCompat.STATE_PLAYING

    fun isPaused() = playbackState == PlaybackStateCompat.STATE_PAUSED

    fun isVideoPlaying() = !mediaplayer.isReleased && mediaplayer.vlcVout.areViewsAttached()

    fun canSwitchToVideo() = getVideoTracksCount() > 0

    fun getVideoTracksCount() = if (!mediaplayer.isReleased && mediaplayer.hasMedia()) mediaplayer.getVideoTracksCount() else 0

    fun getVideoTracks(): Array<out VlcTrack> = if (!mediaplayer.isReleased && mediaplayer.hasMedia()) mediaplayer.getAllVideoTracks() else emptyArray()

    fun getVideoTrack():String = if (!mediaplayer.isReleased && mediaplayer.hasMedia()) mediaplayer.getSelectedVideoTrack()?.getId() ?: "-1" else "-1"

    fun getCurrentVideoTrack(): VlcTrack? = if (!mediaplayer.isReleased && mediaplayer.hasMedia()) mediaplayer.getSelectedVideoTrack() else null

    fun getAudioTracksCount() = if (!mediaplayer.isReleased && mediaplayer.hasMedia()) mediaplayer.getAudioTracksCount() else 0

    fun getAudioTracks(): Array<out VlcTrack>? = if (!mediaplayer.isReleased && mediaplayer.hasMedia()) mediaplayer.getAllAudioTracks() else emptyArray()

    fun getAudioTrack():String = if (!mediaplayer.isReleased && mediaplayer.hasMedia()) mediaplayer.getSelectedAudioTrack()?.getId() ?: "-1" else "-1"

    fun setVideoTrack(index: String) = !mediaplayer.isReleased && mediaplayer.hasMedia() && mediaplayer.setVideoTrack(index)

    fun setAudioTrack(index: String) = !mediaplayer.isReleased && mediaplayer.hasMedia() && mediaplayer.setAudioTrack(index)

    fun unselectTrackType(trackType: VideoTracksDialog.TrackType) {
        val vlcTrackType = when(trackType) {
            VideoTracksDialog.TrackType.VIDEO -> 1
            VideoTracksDialog.TrackType.AUDIO -> 0
            VideoTracksDialog.TrackType.SPU -> 2
        }
        if (!mediaplayer.isReleased && mediaplayer.hasMedia()) mediaplayer.unselectTrackType(vlcTrackType)
    }

    fun setAudioDigitalOutputEnabled(enabled: Boolean) = !mediaplayer.isReleased && mediaplayer.setAudioDigitalOutputEnabled(enabled)

    /**
     * Dan (2026-11-24): Setari -> Audio -> "Iesire audio". Stereo = iesirea "stereo" a VLC (amestec
     * in 2 canale, aleasa de utilizator). Passthrough = iesirea digitala existenta. Auto = alegerea
     * VLC dupa aparatul HDMI (multicanal daca declara Dolby). Se aplica si in timpul redarii.
     */
    fun applyAudioOutputMode(player: MediaPlayer = mediaplayer): Boolean {
        if (player.isReleased) return false
        return when (VLCOptions.getDanAudioOutput(settings)) {
            VLCOptions.DAN_AUDIO_STEREO -> {
                player.setAudioDigitalOutputEnabled(false)
                player.setAudioOutputDevice("stereo")
            }
            VLCOptions.DAN_AUDIO_PASSTHROUGH -> {
                player.setAudioOutputDevice(null)
                player.setAudioDigitalOutputEnabled(true)
            }
            else -> {
                player.setAudioOutputDevice(null)
                player.setAudioDigitalOutputEnabled(false)
            }
        }
    }

    fun getAudioDelay() = if (mediaplayer.hasMedia() && !mediaplayer.isReleased) mediaplayer.audioDelay else 0L

    fun getSpuDelay() = if (mediaplayer.hasMedia() && !mediaplayer.isReleased) mediaplayer.spuDelay else 0L

    fun getRate() = if (mediaplayer.hasMedia() && !mediaplayer.isReleased && playbackState != PlaybackStateCompat.STATE_STOPPED) mediaplayer.rate else 1.0f

    fun setSpuDelay(delay: Long) = mediaplayer.setSpuDelay(delay)

    fun setVideoTrackEnabled(enabled: Boolean) = mediaplayer.setVideoTrackEnabled(enabled)

    fun addSubtitleTrack(path: String, select: Boolean) = mediaplayer.addSlave(IMedia.Slave.Type.Subtitle, path, select)

    fun addSubtitleTrack(uri: Uri, select: Boolean) = mediaplayer.addSlave(IMedia.Slave.Type.Subtitle, uri, select)

    fun getSpuTracks(): Array<out VlcTrack>? = mediaplayer.getAllSpuTracks()

    fun getSpuTrack() = mediaplayer.getSelectedSpuTrack()?.getId() ?: "-1"

    fun setSpuTrack(index: String) = mediaplayer.setSpuTrack(index)

    fun getSpuTracksCount() = mediaplayer.getSpuTracksCount()

    fun setAudioDelay(delay: Long) = mediaplayer.setAudioDelay(delay)

    fun setEqualizer(equalizer: MediaPlayer.Equalizer?) = mediaplayer.setEqualizer(equalizer)

    @MainThread
    fun setVideoScale(scale: Float) {
        mediaplayer.scale = scale
    }

    fun setVideoAspectRatio(aspect: String?) {
        mediaplayer.aspectRatio = aspect
    }

    fun setRenderer(renderer: RendererItem?) {
        if (!mediaplayer.isReleased) mediaplayer.setRenderer(renderer)
        hasRenderer = renderer !== null
    }

    /** Dan (2026-12-27): oprirea motorului vechi (in spate). Cat nu s-a terminat, el poate inca desena in fereastra lui
     *  - PopupManager nu o distruge pana atunci. */
    @Volatile var danReleaseJob: Job? = null
        private set

    fun release(player: MediaPlayer = mediaplayer) {
        danLayerPlaybackStopped()
        player.setEventListener(null)
        if (isVideoPlaying()) player.vlcVout.detachViews()
        releaseMedia()
        danReleaseJob = launch(Dispatchers.IO) {
            if (BuildConfig.DEBUG) { // Warn if player release is blocking
                try {
                    withTimeout(5000) { player.release() }
                } catch (exception: TimeoutCancellationException) {
                    launch { Toast.makeText(context, context.getString(org.videolan.resources.R.string.dan_media_stop_timeout), Toast.LENGTH_LONG).show() }
                }
            } else player.release()
        }
        setPlaybackStopped()
    }

    fun setSlaves(media: IMedia, mw: MediaWrapper) = launch {
        if (mediaplayer.isReleased) return@launch
        val slaves = mw.slaves
        slaves?.let { it.forEach { slave -> media.addSlave(slave) } }
        media.release()
        val savedSlaves = slaveRepository.getSlaves(mw.location)
        savedSlaves.forEach { slave ->
            // Dan: selecteaza automat subtitrarea reatasata din baza persistenta - altfel
            // ramane doar atasata, nu selectata (se adauga asincron, dupa ce Method A/restaurarea
            // normala si-au facut deja alegerea o singura data, pe lista de atunci, fara ea).
            // Piesele audio raman neschimbate (tot false, ca inainte).
            if (!slaves.contains(slave)) mediaplayer.addSlave(slave.type, slave.uri.toUri(), slave.type == IMedia.Slave.Type.Subtitle)
        }
        slaves?.let { slaveRepository.saveSlaves(mw) }
        // Dan (2026-11-24): film din RETEA pornit fara subtitrare legata si fara una salvata (din
        // playlist, History, lista reluata) - se citeste folderul lui ca in file manager, motorul
        // leaga singur .srt-ul de film (":dan-keep-slave-nodes"), iar subtitrarea se ataseaza si
        // se salveaza (data viitoare vine instant, din SlaveRepository). In fundal, dupa pornire.
        if (slaves.isNullOrEmpty() && savedSlaves.isEmpty() && mw.type == MediaWrapper.TYPE_VIDEO
                && org.videolan.vlc.util.DanFolderSubtitles.isNetwork(mw.uri)) {
            val found = org.videolan.vlc.util.DanFolderSubtitles.find(context, mw.uri)
            if (found.isEmpty() || mediaplayer.isReleased) return@launch
            // Inca acelasi film? (cat s-a citit folderul, se putea trece la altul)
            val current = mediaplayer.media?.let { m -> m.uri.also { m.release() } }
            if (current == null || Uri.decode(current.toString()) != Uri.decode(mw.uri.toString())) return@launch
            found.forEach { s -> mediaplayer.addSlave(s.type, s.uri.toUri(), s.type == IMedia.Slave.Type.Subtitle) }
            found.forEach { s -> slaveRepository.saveSlave(mw.location, s.type, s.priority, s.uri) }
        }
    }

    /** Dan (2026-11-29): log TEMPORAR DIAG_INST - motorul pe care a fost creat playerul curent */
    private var danPlayerEngine = 0

    private fun newMediaPlayer() : MediaPlayer {
        val danEngine = VLCInstance.getInstance(context)
        danPlayerEngine = System.identityHashCode(danEngine)
        if (org.videolan.tools.DanDiag.INST) android.util.Log.i("DIAG_INST", "newMediaPlayer pe motorul $danPlayerEngine", Throwable("cine"))
        return MediaPlayer(danEngine).apply {
            setAudioDigitalOutputEnabled(VLCOptions.isAudioDigitalOutputEnabled(settings))
            VLCOptions.getAout(settings)?.let { setAudioOutput(it) }
            // Dan (2026-11-24): "Iesire audio" = Stereo -> iesirea stereo a VLC (auto/passthrough:
            // exact ca inainte, prin randul de mai sus)
            if (VLCOptions.getDanAudioOutput(settings) == VLCOptions.DAN_AUDIO_STEREO) setAudioOutputDevice("stereo")
            setRenderer(PlaybackService.renderer.value)
            this.vlcVout.addCallback(this@PlayerController)
        }
    }

    override fun onSurfacesCreated(vlcVout: IVLCVout?) {}

    override fun onSurfacesDestroyed(vlcVout: IVLCVout?) {
        switchToVideo = false
    }

    fun getCurrentTime() = progress.value?.time ?: 0L

    fun getLength() = progress.value?.length ?: 0L

    fun setRate(rate: Float, save: Boolean) {
        if (mediaplayer.isReleased) return
        mediaplayer.rate = rate
        speed.postValue(rate)
    }

    /**
     * Update current media meta and return true if player needs to be updated
     *
     * @param id of the Meta event received, -1 for none
     * @return true if UI needs to be updated
     */
    internal fun updateCurrentMeta(id: Int, mw: MediaWrapper?): Boolean {
        if (id == IMedia.Meta.Publisher) return false
        mw?.updateMeta(mediaplayer)
        return id != IMedia.Meta.NowPlaying || mw?.nowPlaying !== null
    }

    /**
     * When changing current media, setPreviousStats is called to store statistics related to the
     * media. SetCurrentStats is called in the case where repeating is set to
     * PlaybackStateCompat.REPEAT_MODE_ONE, and the current media should not be released, as
     * it is still in use.
     */
    fun setCurrentStats() {
        val media = mediaplayer.media ?: return
        previousMediaStats = media.stats
    }

    fun setPreviousStats() {
        val media = mediaplayer.media ?: return
        previousMediaStats = media.stats
        media.release()
    }

    fun updateViewpoint(yaw: Float, pitch: Float, roll: Float, fov: Float, absolute: Boolean) = mediaplayer.updateViewpoint(yaw, pitch, roll, fov, absolute)

    fun navigate(where: Int) = mediaplayer.navigate(where)

    fun getChapters(title: Int): Array<out MediaPlayer.Chapter>? = if (!mediaplayer.isReleased) mediaplayer.getChapters(title) else emptyArray()

    fun getTitles(): Array<out MediaPlayer.Title>? = if (!mediaplayer.isReleased) mediaplayer.titles else emptyArray()

    fun getChapterIdx() = if (!mediaplayer.isReleased) mediaplayer.chapter else -1

    fun setChapterIdx(chapter: Int) {
        if (!mediaplayer.isReleased) mediaplayer.chapter = chapter
    }

    fun getTitleIdx() = if (!mediaplayer.isReleased) mediaplayer.title else -1

    fun setTitleIdx(title: Int) {
        if (!mediaplayer.isReleased)  mediaplayer.title = title
    }

    fun getVolume() = if (!mediaplayer.isReleased) mediaplayer.volume else 100

    fun setVolume(volume: Int) = if (!mediaplayer.isReleased) mediaplayer.setVolume(volume) else -1

    suspend fun expand(): IMediaList? {
        return mediaplayer.media?.let {
            return withContext(playerContext) {
                mediaplayer.setEventListener(null)
                val items = it.subItems()
                it.release()
                mediaplayer.setEventListener(this@PlayerController)
                items
            }
        }
    }

    private var lastTime = 0L
    var lastPosition = 0F
    @OptIn(ObsoleteCoroutinesApi::class)
    private val eventActor = actor<MediaPlayer.Event>(capacity = Channel.UNLIMITED, start = CoroutineStart.UNDISPATCHED) {
        for (event in channel) {
            when (event.type) {
                MediaPlayer.Event.Playing -> {
                    playbackState = PlaybackStateCompat.STATE_PLAYING
                    // Al doilea proces: Verificare în fundal la 400ms. Intervenim doar dacă nu e corect.
                    launch {
                        delay(400)
                        updateVideoAspectRatio()
                    }
                }
                MediaPlayer.Event.Paused -> playbackState = PlaybackStateCompat.STATE_PAUSED
                MediaPlayer.Event.EncounteredError -> setPlaybackStopped()
                MediaPlayer.Event.PausableChanged -> pausable = event.pausable
                MediaPlayer.Event.SeekableChanged -> seekable = event.seekable
                MediaPlayer.Event.LengthChanged -> updateProgress(newLength = event.lengthChanged)
                MediaPlayer.Event.TimeChanged -> {
                    val time = event.timeChanged
                    if ((time - lastTime).absoluteValue > 950L) {
                        updateProgress(newTime = time)
                        lastTime = time
                    }
                }
                MediaPlayer.Event.PositionChanged -> {
                    lastPosition = event.positionChanged

                }
                MediaPlayer.Event.Vout -> {
                    if (event.voutCount > 0) {
                        updateVideoAspectRatio()
                    }
                }
            }
            mediaplayerEventListener?.onEvent(event)
        }
    }

    @MainThread
    fun updateVideoAspectRatio() {
        try {
            if (mediaplayer.isReleased || !mediaplayer.hasMedia()) return
            if (isManualAR) return

            // Dan (2026-12-30): film filmat in picioare = declarat 1920x1080 + nota "roteste-l". Calculul de mai jos nu stie de nota
            // si cerea 16:9: pe HW imaginea vine gata rotita (1080x1920) si se intindea in PIP (in full cererea e stearsa la
            // reasezare). Rotit la 90 / 270: nu se cere nimic, motorul stie forma si pe HW, si pe SW.
            val danOrientation = mediaplayer.currentVideoTrack?.orientation
            if (danOrientation == org.videolan.libvlc.interfaces.IMedia.VideoTrack.Orientation.LeftBottom
                    || danOrientation == org.videolan.libvlc.interfaces.IMedia.VideoTrack.Orientation.RightTop) return

            val arMode = settings.getString(KEY_AR_MODE, "4") ?: "4"

            val track = mediaplayer.getSelectedVideoTrack()
            if (track != null) {
                val width = track.getWidth()
                val height = track.getHeight()
                val sarNum = track.getSarNum()
                val sarDen = track.getSarDen()

                if (width > 0 && height > 0) {
                    val ar = if (arMode == "2") {
                        // MOD REZOLUȚIE: Forțăm pixelii 1:1 din header, ignorăm SAR
                        String.format(Locale.US, "%d:%d", width, height)
                    } else {
                        // MOD UNIVERSAL (Dan Player Priority)
                        // Formula: (Width * SAR_num) : (Height * SAR_den)
                        // Dacă SAR e raportat greșit (0 sau 1:1) de hardware,
                        // folosim totuși valorile dar cu protecție la deformare.

                        var finalWidth = if (sarNum > 0 && sarNum != sarDen) width.toLong() * sarNum else width.toLong()
                        var finalHeight = if (sarDen > 0 && sarNum != sarDen) height.toLong() * sarDen else height.toLong()

                        // Reducem fracția prin GCD inainte s-o trimitem peste JNI: fara asta,
                        // un SAR ne-trivial (ex: 465904:426240) produce un raport nereduse de
                        // sute de milioane, care intra din nou in motorul nativ (Control() /
                        // VOUT_DISPLAY_CHANGE_SOURCE_ASPECT) si e re-redus acolo cu pierdere de
                        // precizie, corupand layout-ul deja calculat corect. Pur software.
                        if (finalWidth > 0 && finalHeight > 0) {
                            var a = finalWidth
                            var b = finalHeight
                            while (b != 0L) {
                                val t = b
                                b = a % b
                                a = t
                            }
                            val gcd = a
                            if (gcd > 1) {
                                finalWidth /= gcd
                                finalHeight /= gcd
                            }
                        }

                        // Dacă calculul rezultă într-o imagine "imposibilă" (ex: prea lată),
                        // înseamnă că hardware-ul ne minte masiv. Fallback la Rezoluție.
                        if (finalWidth > 0 && finalHeight > 0) {
                            String.format(Locale.US, "%d:%d", finalWidth, finalHeight)
                        } else {
                            String.format(Locale.US, "%d:%d", width, height)
                        }
                    }

                    if (mediaplayer.aspectRatio != ar) {
                        mediaplayer.aspectRatio = ar
                        mediaplayer.updateVideoSurfaces()
                        if (BuildConfig.DEBUG) Log.d("AspectRatioFix", "AR MODE $arMode applied: $ar")
                    }
                }
            }
        } catch (e: Exception) {
            if (BuildConfig.DEBUG) Log.e("AspectRatioFix", "Error updating AR", e)
        }
    }

    @JvmOverloads
    fun updateProgress(newTime: Long = progress.value?.time ?: 0L, newLength: Long = progress.value?.length ?: 0L) {
        progress.value = progress.value?.apply { time = newTime; length = newLength }
    }

    override fun onEvent(event: MediaPlayer.Event?) {
        if (event != null) eventActor.trySend(event)
    }

    private fun setPlaybackStopped() {
        playbackState = PlaybackStateCompat.STATE_STOPPED
        updateProgress(0L, 0L)
        lastTime = 0L
    }

    //    private fun onPlayerError() {
//        launch(UI) {
//            restart()
//            Toast.makeText(context, context.getString(R.string.feedback_player_crashed), Toast.LENGTH_LONG).show()
//        }
//    }
    companion object {
        @Volatile var playbackState = PlaybackStateCompat.STATE_NONE
            private set
    }
}

const val NO_LENGTH_PROGRESS_MAX = 1000
class Progress(var time: Long = 0L, var length: Long = 0L)

internal interface MediaPlayerEventListener {
    suspend fun onEvent(event: MediaPlayer.Event)
}

private fun Array<IMedia.Slave>?.contains(item: IMedia.Slave) : Boolean {
    if (this == null) return false
    for (slave in this) if (slave.uri == item.uri) return true
    return false
}
