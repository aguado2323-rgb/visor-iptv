package com.visor.tv.player

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.produceState
import com.visor.tv.ui.Focusable
import com.visor.tv.ui.Img
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import com.visor.tv.VisorApp
import com.visor.tv.data.EpgEntry
import com.visor.tv.data.Engine
import com.visor.tv.data.next
import com.visor.tv.data.FavItem
import com.visor.tv.data.PlayItem
import com.visor.tv.ui.LocalPalette
import com.visor.tv.ui.Pill
import com.visor.tv.ui.T
import com.visor.tv.ui.TvButton
import com.visor.tv.ui.Type
import com.visor.tv.ui.VisorTheme
import com.visor.tv.ui.screens.hm
import com.visor.tv.ui.screens.startManualRecording
import androidx.compose.runtime.rememberCoroutineScope
import com.visor.tv.addons.PlaySource
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class PlayerActivity : ComponentActivity() {
    /** Lo pone la pantalla del reproductor: guarda por dónde ibas y para el vídeo. */
    var stopPlayback: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val app = application as VisorApp
        if (app.queue.current == null) { finish(); return }
        MiniPlayer.stop() // solo un vídeo a la vez
        setContent {
            VisorTheme(app.settings.theme) {
                PlayerScreen(app) { finish() }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        // Al salir de la app (botón Inicio, otra app, pantalla apagada) el vídeo nunca sigue sonando
        // en segundo plano: se guarda por dónde ibas, se para y se cierra la app.
        // Si el propio reproductor se está cerrando (Atrás, "Ver en ventana") no hay que hacer nada.
        if (isFinishing || isChangingConfigurations) return
        stopPlayback?.invoke()
        stopPlayback = null
        (application as VisorApp).folders.relockAll()
        finishAffinity()
    }
}

private fun fmt(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

@Composable
private fun PlayerScreen(app: VisorApp, onExit: () -> Unit) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    var item by remember { mutableStateOf(app.queue.current!!) }
    var engineType by remember { mutableStateOf(app.settings.engineFor(app.queue.current!!.kind)) }
    var overlay by remember { mutableStateOf(true) }
    var panel by remember { mutableStateOf(false) }
    var guide by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    /** El error es de buscar la fuente (Descubrir), no del reproductor: el mensaje ya lo explica. */
    var sourceError by remember { mutableStateOf(false) }
    // Aviso de "siguiente episodio" al final de cada capítulo
    var nextShown by remember { mutableStateOf(false) }
    var nextDismissed by remember { mutableStateOf(false) }
    var countdown by remember { mutableIntStateOf(10) }
    val nextButton = remember { FocusRequester() }
    var epgNow by remember { mutableStateOf<EpgEntry?>(null) }
    var pos by remember { mutableLongStateOf(0L) }
    var dur by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(true) }
    var lastKey by remember { mutableLongStateOf(System.currentTimeMillis()) }
    /** OK del mando ha pausado la película: los controles se abren con el foco en "Reanudar". */
    var pausedByOk by remember { mutableStateOf(false) }
    /**
     * El OK que ha pausado aún no se ha soltado. Los botones se pulsan al soltar la tecla, así que si no se
     * descarta, ese mismo OK pulsaría "Reanudar" nada más recibir el foco y el vídeo seguiría.
     */
    var swallowOk by remember { mutableStateOf(false) }
    var tracksVersion by remember { mutableStateOf(0) }
    // Pausar y rebobinar el directo
    var liveDelay by remember { mutableLongStateOf(0L) }
    var liveWindow by remember { mutableLongStateOf(0L) }
    var notice by remember { mutableStateOf<String?>(null) }
    var noticeAt by remember { mutableLongStateOf(0L) }
    val rootFocus = remember { FocusRequester() }
    val firstButton = remember { FocusRequester() }
    val seekFocus = remember { FocusRequester() }
    val isLive = item.kind == "live"
    // Descubrir: la dirección no se conoce de antemano. Al empezar se busca la mejor fuente y, si una falla
    // al reproducirse, se prueba la siguiente sin volver a la ficha.
    val scope = rememberCoroutineScope()
    var finding by remember { mutableStateOf<String?>(null) }
    var source by remember { mutableStateOf<PlaySource?>(null) }
    var sourceFor by remember { mutableStateOf("") }
    var sourceJob by remember { mutableStateOf<Job?>(null) }
    val failedSources = remember { mutableSetOf<String>() }

    val engine: PlayerEngine = remember(engineType) {
        val audio = app.settings.audioLang.code
        val subs = app.settings.subsDefault.code
        (if (engineType == Engine.VLC) VlcEngine(ctx, audio, subs)
         else ExoEngine(ctx, app.http, audio, subs, allowTimeshift = app.queue.current?.kind == "live"))
            .also { it.setAspect(app.settings.aspect) }
    }

    fun saveProgress() {
        if (!isLive) app.progress.update(item, engine.position(), engine.duration())
    }

    fun startAddon(it: PlayItem) {
        sourceJob?.cancel()
        if (sourceFor != it.key) { sourceFor = it.key; source = null; failedSources.clear() }
        fun go(s: PlaySource) {
            engine.prepare(s.url, app.progress.positionOf(it.key), false, s.subtitles.map { sub -> ExternalSub(sub.url, sub.lang, langLabel(sub.lang, "Subtítulos") + " (addon)") })
            playing = true
        }
        // Al cambiar de reproductor se sigue con la misma fuente
        source?.let { s -> go(s); return }
        finding = if (failedSources.isEmpty()) "Buscando la mejor fuente…" else "Probando otra fuente…"
        sourceJob = scope.launch {
            try {
                val s = app.discover.source(it, failedSources)
                source = s
                finding = null
                go(s)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                finding = null
                sourceError = true
                error = e.message ?: "No se pudo abrir ninguna fuente"
                overlay = true
            }
        }
    }

    fun start(it: PlayItem) {
        error = null
        sourceError = false
        if (it.kind == "addon") { startAddon(it); return }
        val url = try { app.repo.urlFor(it, app.settings.liveFormat.ext) } catch (e: Exception) { error = "Sin cuenta"; return }
        engine.prepare(url, app.progress.positionOf(it.key), it.kind == "live")
        playing = true
        app.recents.add(it)
    }

    fun hasNext() = (item.kind == "episode" || item.kind == "addon") && app.queue.index < app.queue.items.lastIndex

    fun playNext() {
        saveProgress()
        nextShown = false
        nextDismissed = false
        app.queue.move(1)?.let { n -> item = n; start(n) }
    }

    DisposableEffect(engine) {
        engine.onError = { msg ->
            val s = source
            if (item.kind == "addon" && s != null && failedSources.size < 3) {
                // Esta fuente no se deja reproducir: se guarda por dónde ibas y se prueba la siguiente
                saveProgress()
                failedSources += s.streamId
                source = null
                start(item)
            } else {
                error = msg; overlay = true
            }
        }
        engine.onNotice = { notice = it; noticeAt = System.currentTimeMillis() }
        engine.onEnded = {
            saveProgress()
            if (hasNext() && !nextDismissed) playNext()
            else if (!isLive) onExit()
        }
        start(item)
        (ctx as? PlayerActivity)?.stopPlayback = {
            sourceJob?.cancel()
            saveProgress()
            if (engine.isPlaying()) engine.togglePause()
        }
        onDispose {
            (ctx as? PlayerActivity)?.stopPlayback = null
            sourceJob?.cancel()
            saveProgress()
            engine.release()
        }
    }

    // EPG del canal en directo
    LaunchedEffect(item.key) {
        epgNow = null
        if (item.kind == "live") epgNow = app.repo.shortEpg(item.id, 3).firstOrNull { it.isNow() }
    }
    // Posición, auto-ocultar y guardado periódico
    LaunchedEffect(engine) {
        var tick = 0
        while (true) {
            delay(500)
            pos = engine.position(); dur = engine.duration(); playing = engine.isPlaying()
            liveDelay = engine.liveDelayMs(); liveWindow = engine.liveWindowMs()
            if (notice != null && System.currentTimeMillis() - noticeAt > 4000) notice = null
            if (overlay && !panel && error == null && (playing || isLive) && System.currentTimeMillis() - lastKey > 6000) overlay = false
            if (guide && System.currentTimeMillis() - lastKey > 15000) guide = false
            // Últimos 20 s del capítulo (créditos): ofrece el siguiente
            if (hasNext() && !nextShown && !nextDismissed && dur > 60_000 && dur - pos in 1..20_000) {
                countdown = 10
                nextShown = true
            }
            if (++tick % 60 == 0) saveProgress()
        }
    }
    LaunchedEffect(overlay, guide) {
        if (guide) return@LaunchedEffect // la guía coloca el foco en el canal actual
        if (!overlay) try { rootFocus.requestFocus() } catch (_: Exception) { }
        else try {
            // Pausado con OK: el foco va a "Reanudar" para seguir viendo con otro OK.
            // Si no, en películas y series va a la barra de tiempo para poder avanzar enseguida.
            if (pausedByOk) { pausedByOk = false; firstButton.requestFocus() }
            else if (!isLive && engine.duration() > 0) seekFocus.requestFocus() else firstButton.requestFocus()
        } catch (_: Exception) { }
    }

    fun jumpTo(i: Int, list: List<PlayItem>? = null) {
        saveProgress()
        if (list != null) app.queue.set(list, i) else app.queue.index = i
        app.queue.current?.let { n -> item = n; start(n) }
        guide = false
        overlay = true
        lastKey = System.currentTimeMillis()
    }

    fun zap(delta: Int) {
        saveProgress()
        app.queue.move(delta)?.let { n -> item = n; start(n); overlay = true; lastKey = System.currentTimeMillis() }
    }

    LaunchedEffect(nextShown) {
        if (!nextShown) return@LaunchedEffect
        try { nextButton.requestFocus() } catch (_: Exception) { }
        while (nextShown && countdown > 0) { delay(1000); countdown-- }
        if (nextShown) playNext()
    }

    BackHandler {
        when {
            nextShown -> { nextShown = false; nextDismissed = true }
            guide -> guide = false
            panel -> panel = false
            overlay && error == null -> overlay = false
            else -> onExit()
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onPreviewKeyEvent { e ->
                if (e.type == KeyEventType.KeyDown) lastKey = System.currentTimeMillis()
                if (swallowOk && (e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter)) {
                    if (e.type == KeyEventType.KeyUp) swallowOk = false
                    return@onPreviewKeyEvent true
                }
                if (e.type != KeyEventType.KeyDown || overlay || guide || nextShown) return@onPreviewKeyEvent false
                when (e.key) {
                    Key.DirectionUp -> { if (isLive) zap(-1) else overlay = true; true }
                    Key.DirectionDown -> { if (isLive) zap(1) else overlay = true; true }
                    Key.DirectionLeft -> { if (isLive) guide = true else { engine.seekBy(-10_000); overlay = true }; true }
                    Key.DirectionRight -> { if (!isLive) engine.seekBy(30_000); overlay = true; true }
                    Key.MediaPlayPause, Key.MediaPlay, Key.MediaPause -> { engine.togglePause(); true }
                    Key.MediaFastForward -> { engine.seekBy(if (isLive) 10_000 else 30_000); true }
                    Key.MediaRewind -> { engine.seekBy(-10_000); true }
                    Key.Menu -> { overlay = true; if (!isLive) panel = true; true }
                    // En directo, OK abre la guía de canales sin salir del vídeo; ≡ Menú muestra los controles.
                    // En películas y series, OK pausa el vídeo y muestra los controles.
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                        if (isLive) guide = true
                        else {
                            if (engine.isPlaying()) engine.togglePause()
                            playing = false
                            pausedByOk = true
                            swallowOk = true
                            overlay = true
                        }
                        true
                    }
                    else -> false
                }
            }
            .focusRequester(rootFocus)
            .focusable(),
    ) {
        key(engine) { engine.VideoSurface(Modifier.fillMaxSize()) }

        // Por detrás del directo (pausa o rebobinado): aviso arriba a la derecha
        if (isLive && engine.timeshift && liveDelay >= 2_000) {
            Row(Modifier.padding(28.dp).align(Alignment.TopEnd)) {
                Pill((if (!playing) "⏸  " else "") + "−" + mmss(liveDelay) + " del directo", Color.Black.copy(alpha = 0.7f), Color.White)
            }
        }
        finding?.let { msg ->
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                T(msg, Type.h2, Color.White)
                T(listOf(item.subtitle, item.title).filter { it.isNotBlank() }.joinToString(" · "), Type.small, Color.White.copy(alpha = 0.7f))
            }
        }
        notice?.let { msg ->
            Row(Modifier.padding(top = 70.dp, end = 28.dp).align(Alignment.TopEnd)) { Pill(msg, Color.Black.copy(alpha = 0.75f), Color.White) }
        }

        val rec = app.recordings.activeFor(item.id).takeIf { isLive }
        if (rec != null) {
            Row(Modifier.padding(28.dp).align(Alignment.TopStart), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("● REC  hasta ${hm(rec.end)}", p.rec, Color.White)
            }
        }

        // Con el panel de audio y subtítulos abierto, los controles de abajo se ocultan para no quedar cortados.
        if (overlay && !panel) {
            Column(
                Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 28.dp, end = 28.dp, bottom = 24.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(p.surface.copy(alpha = 0.94f))
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                T(listOf(item.subtitle, item.title).filter { it.isNotBlank() }.joinToString(" · "), Type.h2)
                if (isLive) {
                    val e = epgNow
                    T(if (e != null) "${hm(e.start)} – ${hm(e.end)} · ${e.title}" else "En directo", Type.small, p.muted)
                    if (engine.timeshift) T(
                        if (liveDelay >= 2_000) "Vas ${mmss(liveDelay)} por detrás del directo · ⏪ ⏩ 10 s · puedes volver hasta ${mmss(liveWindow)}"
                        else "En directo · ⏯ pausa y ⏪ rebobina (hasta ${mmss(liveWindow.coerceAtLeast(0))} guardados)",
                        Type.small, p.muted,
                    )
                    T("OK o ← guía de canales · ↑ ↓ cambiar de canal · ≡ opciones", Type.small, p.muted)
                    if (e != null) {
                        val frac = ((System.currentTimeMillis() - e.start).toFloat() / (e.end - e.start)).coerceIn(0f, 1f)
                        ProgressBar(frac)
                    }
                } else if (dur > 0) {
                    SeekBar(pos, dur, seekFocus) { target ->
                        engine.seekBy(target - engine.position())
                        pos = target
                    }
                }
                if (item.kind == "addon" && error == null) source?.let { T("Fuente: ${it.label}", Type.small, p.muted) }
                if (error != null) {
                    T(
                        if (sourceError) "$error." else "No se pudo reproducir ($error). Prueba con el otro reproductor o con otro formato en Ajustes.",
                        Type.small, p.rec, maxLines = 2,
                    )
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TvButton(if (playing) "Pausa" else "Reanudar", focusRequester = firstButton, onClick = { engine.togglePause() })
                    if (!isLive) {
                        TvButton("−10 s", onClick = { engine.seekBy(-10_000) })
                        TvButton("+30 s", onClick = { engine.seekBy(30_000) })
                    } else if (engine.timeshift) {
                        TvButton("−10 s", onClick = { engine.seekBy(-10_000) })
                        if (liveDelay >= 2_000) {
                            TvButton("+10 s", onClick = { engine.seekBy(10_000) })
                            TvButton("● Directo", dot = p.rec, onClick = { engine.goLive() })
                        }
                    }
                    TvButton("Audio y subtítulos", onClick = { panel = !panel; tracksVersion++ })
                    // Ajustar → Rellenar → Zoom; se recuerda para la próxima vez
                    TvButton("Imagen: ${app.settings.aspect.label}", onClick = {
                        val next = app.settings.aspect.next()
                        app.settings.updateAspect(next)
                        engine.setAspect(next)
                    })
                    if (isLive) {
                        if (rec == null) TvButton("Grabar", dot = p.rec, onClick = { startManualRecording(app, item.id, item.title, epgNow) })
                        else TvButton("Detener grabación", dot = p.rec, onClick = { app.recordings.cancel(rec.id) })
                    }
                    val favType = when (item.kind) { "live" -> "live"; "vod" -> "vod"; else -> null }
                    if (favType != null) {
                        val fav = app.favorites.contains(favType, item.id)
                        TvButton(if (fav) "★" else "☆", selected = fav, onClick = {
                            app.favorites.toggle(FavItem(type = favType, id = item.id, name = item.title, icon = item.icon, ext = item.ext, epgId = item.epgId, num = item.subtitle.toIntOrNull() ?: 0))
                        })
                    }
                    if (isLive) TvButton("Ver en ventana", onClick = {
                        // El canal sigue en una ventana pequeña mientras navegas por la app
                        MiniPlayer.start(app, item, engineType)
                        onExit()
                    })
                    TvButton("Usar ${if (engineType == Engine.EXO) "VLC" else "ExoPlayer"}", onClick = {
                        saveProgress()
                        engineType = if (engineType == Engine.EXO) Engine.VLC else Engine.EXO
                    })
                }
            }
        }

        if (panel) {
            TracksPanel(engine, tracksVersion, Modifier.align(Alignment.CenterEnd)) { tracksVersion++ }
        }

        if (nextShown) {
            val next = app.queue.items.getOrNull(app.queue.index + 1)
            Column(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(32.dp)
                    .width(380.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(p.surface.copy(alpha = 0.96f))
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                T("Siguiente episodio", Type.small, p.muted)
                T(next?.title ?: "", Type.h2, maxLines = 2)
                T("Empieza en $countdown s", Type.small, p.muted)
                Box(Modifier.fillMaxWidth().height(3.dp).clip(CircleShape).background(p.line)) {
                    Box(Modifier.fillMaxWidth((10 - countdown) / 10f).height(3.dp).background(p.text))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TvButton("Ver ahora", focusRequester = nextButton, onClick = { playNext() })
                    TvButton("Cancelar", onClick = { nextShown = false; nextDismissed = true })
                }
            }
        }

        if (guide && isLive) {
            ChannelGuidePanel(app, app.queue.items, app.queue.index, item.id, Modifier.align(Alignment.CenterStart)) { i, list -> jumpTo(i, list) }
        }
    }
}

@Composable
private fun ProgressBar(frac: Float) {
    val p = LocalPalette.current
    Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(p.line)) {
        Box(Modifier.fillMaxWidth(frac.coerceIn(0f, 1f)).height(4.dp).background(p.text))
    }
}

@Composable
private fun TracksPanel(engine: PlayerEngine, version: Int, modifier: Modifier, onChanged: () -> Unit) {
    val p = LocalPalette.current
    val audio = remember(version) { engine.audioTracks() }
    val subs = remember(version) { engine.subtitleTracks() }
    val first = remember { FocusRequester() }
    Column(
        modifier
            .width(460.dp)
            .fillMaxHeight()
            .background(p.surface.copy(alpha = 0.97f))
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        T("Audio y subtítulos", Type.heading)
        T("Atrás para cerrar", Type.small, p.muted)
        T("IDIOMA DEL AUDIO", Type.small.copy(fontWeight = FontWeight.Bold), p.muted, Modifier.padding(top = 18.dp, bottom = 4.dp))
        if (audio.isEmpty()) T("Este contenido solo tiene una pista de audio", Type.body, p.muted)
        audio.forEachIndexed { i, t ->
            TrackRow(t.label, t.selected, if (i == 0) first else null) { engine.selectAudio(t.id); onChanged() }
        }
        T("SUBTÍTULOS", Type.small.copy(fontWeight = FontWeight.Bold), p.muted, Modifier.padding(top = 18.dp, bottom = 4.dp))
        TrackRow("Desactivados", subs.none { it.selected }, if (audio.isEmpty()) first else null) { engine.selectSubtitle(null); onChanged() }
        subs.forEach { t ->
            TrackRow(t.label, t.selected, null) { engine.selectSubtitle(t.id); onChanged() }
        }
        if (subs.isEmpty()) T("Este contenido no trae subtítulos", Type.body, p.muted, Modifier.padding(top = 4.dp))
    }
    LaunchedEffect(Unit) { try { first.requestFocus() } catch (_: Exception) { } }
}


/** Guía de canales encima del vídeo: la lista de la carpeta con lo que echan ahora en cada canal. */
@Composable
private fun ChannelGuidePanel(
    app: VisorApp,
    items: List<PlayItem>,
    current: Int,
    playingId: Int,
    modifier: Modifier,
    onPick: (Int, List<PlayItem>?) -> Unit,
) {
    val p = LocalPalette.current
    var tab by remember { mutableIntStateOf(0) } // 0 = carpeta, 1 = recientes
    // Recientes sin el canal que ya estás viendo
    val recents = app.recents.items.filter { it.id != playingId }
    val shown = if (tab == 0) items else recents
    val focusIndex = if (tab == 0) current else 0
    val currentFocus = remember { FocusRequester() }
    Column(
        modifier
            .width(440.dp)
            .fillMaxHeight()
            .background(p.surface.copy(alpha = 0.96f))
            .padding(horizontal = 14.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(start = 4.dp)) {
            TvButton("Esta carpeta", selected = tab == 0, onClick = { tab = 0 }, onFocused = { tab = 0 })
            TvButton("Recientes (${recents.size})", selected = tab == 1, onClick = { tab = 1 }, onFocused = { tab = 1 })
        }
        T("OK para cambiar · ↑ para cambiar de lista · Atrás para cerrar", Type.small, p.muted, Modifier.padding(start = 8.dp))
        if (shown.isEmpty()) {
            T("Aún no hay canales recientes.", Type.small, p.muted, Modifier.padding(8.dp))
        }
        key(tab) {
            val listState = rememberLazyListState(initialFirstVisibleItemIndex = (focusIndex - 3).coerceAtLeast(0))
            LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                itemsIndexed(shown, key = { _, it -> it.key }) { i, it ->
                    val isCurrent = it.id == playingId
                    GuideChannelRow(app, it, isCurrent, if (i == focusIndex) currentFocus else null) {
                        if (tab == 0) onPick(i, null) else onPick(i, recents)
                    }
                }
            }
        }
    }
    LaunchedEffect(Unit) {
        delay(60)
        try { currentFocus.requestFocus() } catch (_: Exception) { }
    }
}

@Composable
private fun GuideChannelRow(app: VisorApp, it: PlayItem, playing: Boolean, fr: FocusRequester?, onClick: () -> Unit) {
    val p = LocalPalette.current
    val epg by produceState<List<EpgEntry>?>(null, it.id) {
        delay(200) // al bajar rápido no se piden guías que no se llegan a ver
        value = app.repo.shortEpg(it.id, 3)
    }
    val now = epg?.firstOrNull { e -> e.isNow() }
    val next = epg?.firstOrNull { e -> now != null && e.start >= now.end }
    Focusable(onClick = onClick, focusRequester = fr, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) { focused ->
        val fg = if (focused) p.focusText else p.text
        Row(
            Modifier.fillMaxWidth().background(if (focused) p.focusBg else Color.Transparent).padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Img(it.icon, Modifier.width(44.dp).height(30.dp).clip(RoundedCornerShape(6.dp)), crop = false)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (playing) Box(Modifier.size(7.dp).clip(CircleShape).background(p.rec))
                    T((if (it.subtitle.isNotBlank()) it.subtitle + "  " else "") + it.title, Type.label, fg)
                }
                T(now?.let { e -> "${e.title} · hasta ${hm(e.end)}" } ?: if (epg == null) "…" else "Sin guía", Type.small, fg.copy(alpha = 0.75f))
                if (now != null) {
                    val frac = ((System.currentTimeMillis() - now.start).toFloat() / (now.end - now.start)).coerceIn(0f, 1f)
                    Box(Modifier.fillMaxWidth().height(2.dp).clip(CircleShape).background(fg.copy(alpha = 0.2f))) {
                        Box(Modifier.fillMaxWidth(frac).height(2.dp).background(fg))
                    }
                }
                if (focused && next != null) T("Después: ${hm(next.start)} ${next.title}", Type.small, fg.copy(alpha = 0.65f))
            }
        }
    }
}


/** Fila de pista a todo el ancho del panel: marca ✓ la activa y deja hasta dos líneas para nombres largos. */
@Composable
private fun TrackRow(label: String, selected: Boolean, fr: FocusRequester?, onClick: () -> Unit) {
    val p = LocalPalette.current
    Focusable(onClick = onClick, focusRequester = fr, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) { focused ->
        val fg = if (focused) p.focusText else p.text
        Row(
            Modifier
                .fillMaxWidth()
                .background(if (focused) p.focusBg else if (selected) p.surface2 else Color.Transparent)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            T(if (selected) "✓" else "", Type.label, fg, Modifier.width(16.dp))
            T(label, Type.label.copy(fontSize = 15.sp), fg, Modifier.weight(1f), maxLines = 2)
        }
    }
}


/**
 * Barra de tiempo navegable con el mando. Con el foco encima, ← → mueven una marca de destino sin cortar
 * el vídeo; si mantienes pulsado, cada vez avanza más (10 s → 30 s → 1 min → 5 min). Al soltar, en menos
 * de un segundo salta ahí; OK salta al momento.
 */
@Composable
private fun SeekBar(pos: Long, dur: Long, fr: FocusRequester, onSeekTo: (Long) -> Unit) {
    val p = LocalPalette.current
    var focused by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<Long?>(null) }
    var stamp by remember { mutableLongStateOf(0L) }

    // Confirma el salto cuando dejas de pulsar
    LaunchedEffect(stamp) {
        if (preview == null) return@LaunchedEffect
        delay(900)
        preview?.let(onSeekTo)
        preview = null
    }

    val shown = preview ?: pos
    val frac = (shown.toFloat() / dur).coerceIn(0f, 1f)
    val playedFrac = (pos.toFloat() / dur).coerceIn(0f, 1f)

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            T(fmt(shown), Type.label, if (preview != null) p.text else p.muted)
            if (preview != null) {
                val diff = preview!! - pos
                T((if (diff >= 0) "+" else "−") + fmt(kotlin.math.abs(diff)), Type.small, p.muted)
            }
            Box(Modifier.weight(1f))
            T(if (focused) "← → para avanzar o retroceder · mantén pulsado para ir más rápido" else "", Type.small, p.muted)
            T("−" + fmt((dur - shown).coerceAtLeast(0)), Type.small, p.muted)
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(22.dp)
                .focusRequester(fr)
                .onFocusChanged { focused = it.isFocused; if (!it.isFocused && preview != null) { onSeekTo(preview!!); preview = null } }
                .onPreviewKeyEvent { e ->
                    if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    val rc = e.nativeKeyEvent.repeatCount
                    val step = when {
                        rc < 3 -> 10_000L
                        rc < 10 -> 30_000L
                        rc < 20 -> 60_000L
                        else -> 300_000L
                    }
                    when (e.key) {
                        Key.DirectionRight -> { preview = ((preview ?: pos) + step).coerceAtMost(dur - 1000); stamp = System.nanoTime(); true }
                        Key.DirectionLeft -> { preview = ((preview ?: pos) - step).coerceAtLeast(0); stamp = System.nanoTime(); true }
                        Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                            preview?.let(onSeekTo); preview = null; true
                        }
                        else -> false
                    }
                }
                .focusable(),
            contentAlignment = Alignment.CenterStart,
        ) {
            val h = if (focused) 8.dp else 4.dp
            Box(Modifier.fillMaxWidth().height(h).clip(CircleShape).background(p.line)) {
                // Lo que llevas visto
                Box(Modifier.fillMaxWidth(playedFrac).height(h).background(p.text.copy(alpha = if (preview != null) 0.45f else 1f)))
                // Destino mientras eliges
                if (preview != null) Box(Modifier.fillMaxWidth(frac).height(h).background(p.text))
            }
            if (focused) {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    Box(
                        Modifier
                            .offset(x = (maxWidth - 18.dp) * frac)
                            .size(18.dp)
                            .clip(CircleShape)
                            .background(p.text)
                    )
                }
            }
        }
    }
}


/** 83 000 ms → "1:23". */
private fun mmss(ms: Long): String { val t = ms / 1000; return "%d:%02d".format(t / 60, t % 60) }
