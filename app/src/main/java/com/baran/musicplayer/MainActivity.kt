package com.baran.musicplayer

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.LruCache
import android.util.Size
import android.content.ContentUris
import android.graphics.BitmapFactory
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.Player
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

private val Bg = Color(0xFF0F1115)
private val Panel = Color(0xFF181B21)
private val Panel2 = Color(0xFF232830)
private val Accent = Color(0xFF4FC3F7)
private val TextMain = Color(0xFFECEFF4)
private val TextDim = Color(0xFF8E98A6)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Accent, background = Bg, surface = Panel)) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    PlayerApp()
                }
            }
        }
    }
}

private fun fmt(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(s / 60, s % 60)
}

private fun isIgnoringBattery(ctx: Context): Boolean {
    val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
    return pm.isIgnoringBatteryOptimizations(ctx.packageName)
}

/* ---------- artwork ---------- */

private val artCache = LruCache<String, ImageBitmap>(80)
private val noArt = java.util.Collections.synchronizedSet(HashSet<String>())
private val artGate = Semaphore(3) // at most 3 covers are read at the same time

private suspend fun loadArt(ctx: Context, t: Track, px: Int): ImageBitmap? = withContext(Dispatchers.IO) {
    val key = "${t.id}_$px"
    val cached = artCache.get(key)
    if (cached != null) return@withContext cached
    if (key in noArt) return@withContext null
    artGate.withPermit { readArt(ctx, t, px, key) }
}

private fun readArt(ctx: Context, t: Track, px: Int, key: String): ImageBitmap? {
    val bmp: Bitmap? = try {
        if (Build.VERSION.SDK_INT >= 29) {
            ctx.contentResolver.loadThumbnail(t.uri, Size(px, px), null)
        } else {
            val art = ContentUris.withAppendedId(Uri.parse("content://media/external/audio/albumart"), t.albumId)
            ctx.contentResolver.openInputStream(art)?.use { BitmapFactory.decodeStream(it) }
        }
    } catch (e: Exception) {
        null
    }
    val img = bmp?.asImageBitmap()
    if (img != null) artCache.put(key, img) else noArt.add(key)
    return img
}

@Composable
private fun Artwork(track: Track?, size: Dp, corner: Dp) {
    val ctx = LocalContext.current
    val px = with(LocalDensity.current) { size.roundToPx() }
    val bmp by produceState<ImageBitmap?>(null, track?.id, px) {
        value = if (track == null) null else loadArt(ctx, track, px)
    }
    Box(
        Modifier.size(size).clip(RoundedCornerShape(corner)).background(Panel2),
        contentAlignment = Alignment.Center
    ) {
        val b = bmp
        if (b != null) {
            Image(b, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Icon(Icons.Default.MusicNote, null, tint = TextDim, modifier = Modifier.size(size / 2))
        }
    }
}

/* ---------- screens ---------- */

@Composable
private fun PlayerApp(vm: PlayerViewModel = viewModel()) {
    val ctx = LocalContext.current
    val audioPerm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
    else Manifest.permission.READ_EXTERNAL_STORAGE
    fun granted(p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED

    var hasAudio by remember { mutableStateOf(granted(audioPerm)) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        hasAudio = granted(audioPerm)
        if (hasAudio) vm.loadLibrary()
    }
    LaunchedEffect(Unit) {
        if (hasAudio) vm.loadLibrary()
        val wanted = buildList {
            add(audioPerm)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { !granted(it) }
        if (wanted.isNotEmpty()) launcher.launch(wanted.toTypedArray())
    }

    // battery optimisation: the phone may kill background music unless this app is exempt
    var ignoringBattery by remember { mutableStateOf(isIgnoringBattery(ctx)) }
    var hideBatteryCard by remember { mutableStateOf(false) }
    val lifecycle = (ctx as ComponentActivity).lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) {
                ignoringBattery = isIgnoringBattery(ctx)
            }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }

    // keeps the progress bar moving
    LaunchedEffect(vm.isPlaying) {
        while (vm.isPlaying) {
            vm.refreshPosition()
            delay(500)
        }
    }

    var query by remember { mutableStateOf("") }
    var showFull by remember { mutableStateOf(false) }
    val filtered = remember(vm.tracks, query) {
        val q = query.trim()
        if (q.isEmpty()) vm.tracks
        else vm.tracks.filter { it.title.contains(q, true) || it.artist.contains(q, true) || it.album.contains(q, true) }
    }
    val current = vm.tracks.firstOrNull { it.mediaId == vm.currentId }

    BackHandler(enabled = showFull) { showFull = false }

    Box(Modifier.fillMaxSize().background(Bg)) {
        Column(Modifier.fillMaxSize().systemBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "موزیک‌پلیر", color = TextMain, fontSize = 22.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                if (hasAudio) {
                    IconButton(onClick = { vm.loadLibrary(force = true) }) {
                        Icon(Icons.Default.Refresh, "بارگذاری دوباره لیست", tint = TextDim)
                    }
                }
            }
            OutlinedTextField(
                value = query, onValueChange = { query = it },
                singleLine = true,
                placeholder = { Text("جستجوی آهنگ یا خواننده", color = TextDim) },
                leadingIcon = { Icon(Icons.Default.Search, null, tint = TextDim) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, "پاک کردن", tint = TextDim) }
                    }
                },
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = TextMain, unfocusedTextColor = TextMain,
                    focusedBorderColor = Accent, unfocusedBorderColor = Panel2,
                    focusedContainerColor = Panel, unfocusedContainerColor = Panel
                ),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
            )

            if (!ignoringBattery && !hideBatteryCard) {
                BatteryCard(
                    onAllow = {
                        try {
                            ctx.startActivity(
                                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
                            )
                        } catch (e: Exception) {
                            ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                        }
                    },
                    onLater = { hideBatteryCard = true }
                )
            }

            Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                    !hasAudio -> CenterMessage(
                        "برای پخش آهنگ‌ها اجازه‌ی دسترسی به موزیک‌های گوشی لازمه.",
                        "اجازه دادن"
                    ) { launcher.launch(arrayOf(audioPerm)) }
                    vm.loading && vm.tracks.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = Accent)
                    }
                    vm.tracks.isEmpty() -> CenterMessage("آهنگی روی گوشی پیدا نشد.", "بارگذاری دوباره") { vm.loadLibrary(force = true) }
                    filtered.isEmpty() -> CenterMessage("چیزی پیدا نشد.", null) {}
                    else -> LazyColumn(Modifier.fillMaxSize()) {
                        items(filtered, key = { it.id }) { t ->
                            TrackRow(t, active = t.mediaId == vm.currentId, playing = vm.isPlaying && t.mediaId == vm.currentId) {
                                vm.play(filtered, filtered.indexOf(t))
                            }
                        }
                    }
                }
            }

            if (current != null) {
                MiniPlayer(current, vm) { showFull = true }
            }
        }

        if (showFull && current != null) {
            FullPlayer(current, vm) { showFull = false }
        }
    }
}

@Composable
private fun CenterMessage(text: String, button: String?, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center
    ) {
        Text(text, color = TextDim, fontSize = 15.sp, textAlign = TextAlign.Center)
        if (button != null) {
            Spacer(Modifier.height(14.dp))
            Button(onClick = onClick, colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Bg)) {
                Text(button)
            }
        }
    }
}

@Composable
private fun BatteryCard(onAllow: () -> Unit, onLater: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(14.dp)).background(Panel).padding(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.BatteryAlert, null, tint = Accent)
            Spacer(Modifier.width(10.dp))
            Text(
                "تا آهنگ با بستن اپ یا خاموش شدن صفحه قطع نشه، اپ رو از بهینه‌سازی باتری مستثنی کن.",
                color = TextMain, fontSize = 13.sp, lineHeight = 20.sp
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
            TextButton(onClick = onAllow) { Text("مستثنی کردن", color = Accent) }
            TextButton(onClick = onLater) { Text("بعداً", color = TextDim) }
        }
    }
}

@Composable
private fun TrackRow(t: Track, active: Boolean, playing: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick)
            .background(if (active) Panel else Color.Transparent)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Artwork(t, 48.dp, 10.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                t.title, color = if (active) Accent else TextMain, fontSize = 15.sp,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            if (t.artist.isNotBlank()) {
                Text(t.artist, color = TextDim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.width(10.dp))
        if (playing) {
            Icon(Icons.Default.GraphicEq, null, tint = Accent, modifier = Modifier.size(20.dp))
        } else {
            Text(fmt(t.durationMs), color = TextDim, fontSize = 12.sp)
        }
    }
}

@Composable
private fun MiniPlayer(t: Track, vm: PlayerViewModel, onOpen: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(Panel)) {
        val frac = if (vm.durationMs > 0) (vm.positionMs.toFloat() / vm.durationMs).coerceIn(0f, 1f) else 0f
        LinearProgressIndicator(
            progress = { frac }, color = Accent, trackColor = Panel2,
            modifier = Modifier.fillMaxWidth().height(2.dp)
        )
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Artwork(t, 44.dp, 8.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(t.title, color = TextMain, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (t.artist.isNotBlank()) {
                    Text(t.artist, color = TextDim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            IconButton(onClick = { vm.togglePlay() }) {
                Icon(
                    if (vm.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    if (vm.isPlaying) "توقف" else "پخش", tint = TextMain, modifier = Modifier.size(30.dp)
                )
            }
            IconButton(onClick = { vm.next() }) {
                Icon(Icons.Default.SkipNext, "بعدی", tint = TextMain)
            }
        }
    }
}

@Composable
private fun FullPlayer(t: Track, vm: PlayerViewModel, onClose: () -> Unit) {
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    val duration = vm.durationMs.coerceAtLeast(1L)
    val shownMs = if (dragging) (dragValue * duration).toLong() else vm.positionMs

    Column(
        Modifier.fillMaxSize().background(Bg).systemBarsPadding().padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
            IconButton(onClick = onClose) {
                Icon(Icons.Default.KeyboardArrowDown, "بستن", tint = TextMain, modifier = Modifier.size(32.dp))
            }
        }
        Spacer(Modifier.weight(1f))
        Artwork(t, 290.dp, 22.dp)
        Spacer(Modifier.height(28.dp))
        Text(
            t.title, color = TextMain, fontSize = 20.sp, fontWeight = FontWeight.Bold,
            maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center
        )
        if (t.artist.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(t.artist, color = TextDim, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(22.dp))

        // the progress bar and the buttons keep the usual left-to-right music-player order
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Column(Modifier.fillMaxWidth()) {
                Slider(
                    value = if (dragging) dragValue else (vm.positionMs.toFloat() / duration).coerceIn(0f, 1f),
                    onValueChange = { dragging = true; dragValue = it },
                    onValueChangeFinished = {
                        vm.seekTo((dragValue * duration).toLong())
                        dragging = false
                    },
                    colors = SliderDefaults.colors(
                        thumbColor = Accent, activeTrackColor = Accent, inactiveTrackColor = Panel2
                    )
                )
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(fmt(shownMs), color = TextDim, fontSize = 12.sp)
                    Text(fmt(duration), color = TextDim, fontSize = 12.sp)
                }
                Spacer(Modifier.height(16.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { vm.toggleShuffle() }) {
                        Icon(Icons.Default.Shuffle, "ترتیب تصادفی", tint = if (vm.shuffle) Accent else TextDim)
                    }
                    IconButton(onClick = { vm.previous() }, modifier = Modifier.size(52.dp)) {
                        Icon(Icons.Default.SkipPrevious, "قبلی", tint = TextMain, modifier = Modifier.size(36.dp))
                    }
                    Box(
                        Modifier.size(68.dp).clip(CircleShape).background(Accent).clickable { vm.togglePlay() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            if (vm.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            if (vm.isPlaying) "توقف" else "پخش", tint = Bg, modifier = Modifier.size(38.dp)
                        )
                    }
                    IconButton(onClick = { vm.next() }, modifier = Modifier.size(52.dp)) {
                        Icon(Icons.Default.SkipNext, "بعدی", tint = TextMain, modifier = Modifier.size(36.dp))
                    }
                    IconButton(onClick = { vm.cycleRepeat() }) {
                        Icon(
                            if (vm.repeatMode == Player.REPEAT_MODE_ONE) Icons.Default.RepeatOne else Icons.Default.Repeat,
                            "تکرار",
                            tint = if (vm.repeatMode == Player.REPEAT_MODE_OFF) TextDim else Accent
                        )
                    }
                }
            }
        }
        Spacer(Modifier.weight(1.2f))
    }
}
