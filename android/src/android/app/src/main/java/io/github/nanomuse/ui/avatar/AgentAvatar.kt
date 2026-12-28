package io.github.nanomuse.ui.avatar

import androidx.annotation.DrawableRes
import androidx.annotation.RawRes
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import com.openminis.app.config.confirm.ConfigConfirmationGate
import com.openminis.app.offload.OffloadPermissionManager
import com.openminis.app.service.SessionActivityTracker
import com.openminis.app.service.ToolOutcome
import io.github.nanomuse.avatar.AvatarStore
import kotlinx.coroutines.delay

/**
 * makoMuse: the built-in character is makoMuse's own, a clip of 10 seconds for each of the five
 * moods (rest, work, wait, done, wrong), each mood's still being its clip's first frame.
 *
 * What the face is doing. The built-in character — a small pale-yellow dragon, drawn and posed
 * with qwen-image-3.0-pro and animated with MiniMax-H3 (the 0.1.21 defaults; a user's own face now
 * comes from qwen-image-3.0 and wan2.2-i2v-flash, the same way) —
 * has a still per mood and a 4-second looping clip for the four moods that last long enough
 * to move; a custom face has a picture per mood when the image model could pose it.
 */
enum class AgentMood(@DrawableRes val drawable: Int, @RawRes val motion: Int?) {
    IDLE(R.drawable.nm_avatar_idle, R.raw.nm_motion_idle),
    WORKING(R.drawable.nm_avatar_working, R.raw.nm_motion_working),
    WAITING(R.drawable.nm_avatar_waiting, R.raw.nm_motion_waiting),
    HAPPY(R.drawable.nm_avatar_happy, R.raw.nm_motion_happy),
    ERROR(R.drawable.nm_avatar_error, R.raw.nm_motion_error), // makoMuse: the "wrong" clip
}

private const val HAPPY_AFTERGLOW_MS = 3_000L
/** makoMuse: the longest a clip asked to finish is waited for (the built-in clips are 10 seconds). */
private const val MK_CLIP_FINISH_LIMIT_MS = 20_000L
private const val ERROR_AFTERGLOW_MS = 4_000L

/**
 * The mood of the chat header, derived from the session's own streaming flag and the app-wide
 * "it needs you" gates. Nothing here is new state: waiting comes from the permission and config
 * confirmation queues, working from [isStreaming], and the short smile / wince after a turn ends
 * is the only thing remembered locally.
 */
@Composable
fun rememberAgentMood(isStreaming: Boolean, error: String?, sessionId: String? = null): AgentMood {
    val pendingPermission by OffloadPermissionManager.pendingRequest.collectAsState()
    val pendingAndroidPermission by OffloadPermissionManager.pendingAndroidPermission.collectAsState()
    val pendingSettingsGate by OffloadPermissionManager.pendingSettingsGate.collectAsState()
    val pendingConfig by ConfigConfirmationGate.pending.collectAsState()
    val pendingRiskRaw by io.github.nanomuse.guard.RiskGate.pending.collectAsState()
    val pendingRisk = pendingRiskRaw?.takeIf { sessionId == null || it.sessionId == sessionId }
    val globalWaiting = (sessionId == null || isStreaming) && (
        pendingPermission != null || pendingAndroidPermission != null ||
            pendingSettingsGate != null || pendingConfig != null
        )
    val waiting = globalWaiting || pendingRisk != null

    // The tracker's last tool outcome is sticky across turns, so only an outcome that landed
    // during *this* run may colour the afterglow: a plain reply after an old failure is a
    // success, not a second wince.
    var runOutcome by remember(sessionId) { mutableStateOf<ToolOutcome?>(null) }
    LaunchedEffect(isStreaming, sessionId) {
        if (isStreaming) {
            runOutcome = null
            if (sessionId != null) {
                SessionActivityTracker.sessionTools.collect { map ->
                    val o = map[sessionId]?.lastOutcome ?: ToolOutcome.Unknown
                    if (o != ToolOutcome.Unknown) runOutcome = o
                }
            } else {
                SessionActivityTracker.lastToolOutcome.collect { o ->
                    if (o != ToolOutcome.Unknown) runOutcome = o
                }
            }
        }
    }

    var afterglow by remember(sessionId) { mutableStateOf<AgentMood?>(null) }
    var previousStreaming by remember(sessionId) { mutableStateOf(isStreaming) }
    LaunchedEffect(isStreaming, sessionId) {
        if (previousStreaming && !isStreaming) {
            val outcome = runOutcome
            val failed = error != null || outcome == ToolOutcome.Error || outcome == ToolOutcome.Timeout
            // A run the user stopped ends quietly: no smile, no wince.
            if (outcome != ToolOutcome.Cancelled) {
                afterglow = if (failed) AgentMood.ERROR else AgentMood.HAPPY
                delay(if (failed) ERROR_AFTERGLOW_MS else HAPPY_AFTERGLOW_MS)
                afterglow = null
            }
        }
        previousStreaming = isStreaming
    }

    // Drawing a new face is work too (the chat's "change your avatar" flow).
    val avatarStage by io.github.nanomuse.avatar.AvatarFlow.stage.collectAsState()
    val avatarSlots by io.github.nanomuse.avatar.AvatarStudio.slots.collectAsState()
    val drawing = (sessionId == null || isStreaming) && (
        avatarStage is io.github.nanomuse.avatar.AvatarFlow.Stage.Finalizing ||
            (avatarStage is io.github.nanomuse.avatar.AvatarFlow.Stage.Choosing && avatarSlots.any { it is io.github.nanomuse.avatar.AvatarStudio.Slot.Loading })
        )

    return when {
        waiting -> AgentMood.WAITING
        isStreaming || drawing -> AgentMood.WORKING
        else -> afterglow ?: AgentMood.IDLE
    }
}

/**
 * The face at [size]: the built-in dragon, or the user's own picture set from Settings →
 * Appearance. It cross-fades between moods and moves the way Muse's does — a slow breath at
 * rest, a busy bob while working, a curious tilt while waiting, a pop when it is pleased and a
 * quick shake when something failed. Tapping it opens the appearance page. A clip of the
 * person's own ([io.github.nanomuse.avatar.OwnClip]) plays over the still for every mood.
 */
@Composable
fun AgentAvatar(
    mood: AgentMood,
    size: Dp,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    onClick: (() -> Unit)? = null,
    // makoMuse: told which mood is on screen, which can trail [mood] while a clip plays to its end
    onShown: ((AgentMood) -> Unit)? = null,
) {
    val custom by AvatarStore.current.collectAsState()
    val emoji by AvatarStore.emoji.collectAsState()
    val clips by io.github.nanomuse.avatar.AvatarMotion.clips.collectAsState()
    val ownClip by io.github.nanomuse.avatar.OwnClip.current.collectAsState()
    val ownPoster by io.github.nanomuse.avatar.OwnClip.poster.collectAsState()
    val ownMoods by io.github.nanomuse.avatar.OwnClip.moods.collectAsState()
    val ownMoodPosters by io.github.nanomuse.avatar.OwnClip.moodPosters.collectAsState()
    val density = LocalDensity.current
    val motion = rememberInfiniteTransition(label = "avatarMotion")

    // makoMuse: a clip other than rest plays to its end before the next mood shows, and a
    // done or wrong that comes while another clip is playing waits its turn rather than being
    // skipped. [requested] is what the chat asks for; [mood] below is what is on screen.
    val requested = mood
    // makoMuse: the clip library (MakoClips) comes first; Moo's own clips in it play only while
    // the face is Moo's, so a face of the person's own keeps its clips
    val mkLib by io.github.nanomuse.avatar.MakoClips.library.collectAsState()
    val mkMooFace = custom == null && emoji == null && ownClip == null && ownMoods.isEmpty()
    // with Moo's face the library decides alone: a clip taken out of it does not play
    fun hasMoodClip(m: AgentMood): Boolean = io.github.nanomuse.avatar.MakoClips.has(mkLib, m, mkMooFace) || (!mkMooFace && when {
        ownMoods[m] != null -> true
        ownClip != null -> false
        custom != null -> clips[m] != null
        emoji != null -> false
        else -> m.motion != null
    })
    var shownMood by remember { mutableStateOf(requested) }
    var queued by remember { mutableStateOf<AgentMood?>(null) }
    // makoMuse: the library's clip for the mood on screen, picked by share each time the mood starts
    val mkChosen = remember(shownMood, mkLib, mkMooFace) { io.github.nanomuse.avatar.MakoClips.choose(mkLib, shownMood, mkMooFace) }
    // makoMuse: while the app speaks, Moo talks in place of the clips, cutting short the one
    // playing; a done or wrong that comes meanwhile plays when the speech is over
    val mkSpeaking by io.github.nanomuse.talk.MakoTalk.talking.collectAsState()
    val mkTalks = mkSpeaking && mkMooFace
    val holdsToEnd = !mkTalks && shownMood != AgentMood.IDLE && hasMoodClip(shownMood)
    LaunchedEffect(requested) {
        if (requested == AgentMood.HAPPY || requested == AgentMood.ERROR) queued = requested
        if (!holdsToEnd && !mkTalks) {
            shownMood = queued ?: requested
            queued = null
        }
    }
    var mkTalked by remember { mutableStateOf(false) }
    LaunchedEffect(mkTalks) {
        if (mkTalks) {
            mkTalked = true
            if (queued == null && (shownMood == AgentMood.HAPPY || shownMood == AgentMood.ERROR)) queued = shownMood
        } else if (mkTalked) {
            mkTalked = false
            val after = queued
            queued = null
            shownMood = if (after != null && hasMoodClip(after)) after else requested
        }
    }
    val finishShown: () -> Unit = {
        val next = queued ?: requested
        queued = null
        shownMood = next
    }
    // A clip asked to finish that never says so (a broken file) is let go after its length and a margin.
    val wantsSwitch = holdsToEnd && (queued ?: requested) != shownMood
    val finishLatest by androidx.compose.runtime.rememberUpdatedState(finishShown)
    LaunchedEffect(shownMood, wantsSwitch) {
        if (wantsSwitch) {
            delay(MK_CLIP_FINISH_LIMIT_MS)
            finishLatest()
        }
    }
    val onShownNow by androidx.compose.runtime.rememberUpdatedState(onShown)
    LaunchedEffect(shownMood) { onShownNow?.invoke(shownMood) }
    @Suppress("NAME_SHADOWING")
    val mood = shownMood

    // Rest: a slow, barely visible breath. Working: a quicker one, plus a bob.
    val breath by motion.animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(
            tween(durationMillis = if (mood == AgentMood.WORKING) 700 else 2600, easing = FastOutSlowInEasing),
            RepeatMode.Reverse,
        ),
        label = "breath",
    )
    // Waiting: a gentle side-to-side tilt, as if listening.
    val tilt by motion.animateFloat(
        initialValue = -1f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 1100, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "tilt",
    )
    // Happy: one springy pop on arrival. Error: one short shake.
    val pop = remember { Animatable(1f) }
    val shake = remember { Animatable(0f) }
    LaunchedEffect(mood) {
        when (mood) {
            AgentMood.HAPPY -> {
                pop.snapTo(1f)
                pop.animateTo(1.14f, spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium))
                pop.animateTo(1f, spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessLow))
            }
            AgentMood.ERROR -> {
                shake.snapTo(0f)
                shake.animateTo(
                    0f,
                    keyframes {
                        durationMillis = 420
                        -1f at 60 using LinearEasing
                        1f at 140 using LinearEasing
                        -0.6f at 220 using LinearEasing
                        0.6f at 300 using LinearEasing
                        0f at 420
                    },
                )
            }
            else -> { pop.snapTo(1f); shake.snapTo(0f) }
        }
    }

    // makoMuse: a face that is playing a clip holds still, so the clip shows exactly as it was
    // made; the breath, bob, tilt, pop and shake are for faces with stills only.
    val steady = mkTalks || hasMoodClip(mood) || ownClip != null
    val scale = when {
        steady -> 1f
        mood == AgentMood.WORKING -> 1f + 0.045f * breath
        mood == AgentMood.HAPPY -> pop.value
        else -> 1f + 0.018f * breath
    }
    val bobPx = if (!steady && mood == AgentMood.WORKING) with(density) { (-2.5).dp.toPx() } * breath else 0f
    val shakePx = if (steady) 0f else with(density) { 3.dp.toPx() } * shake.value
    val rotation = if (!steady && mood == AgentMood.WAITING) 4f * tilt else 0f

    val base = modifier
        .size(size)
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
            translationY = bobPx
            translationX = shakePx
            rotationZ = rotation
        }
        .clip(CircleShape)
    val own = ownClip
    androidx.compose.foundation.layout.Box(if (onClick != null) base.clickable(onClick = onClick) else base) {
        if (mkTalks) {
            io.github.nanomuse.talk.MakoMooFace(size, contentDescription) // makoMuse
            return@Box
        }
        Crossfade(
            targetState = mood,
            // makoMuse: a plain cut; the clips start and end on the same pose, and a fade showed as a white blur
            animationSpec = androidx.compose.animation.core.snap(),
            label = "avatarMood",
            modifier = Modifier.size(size),
        ) { current ->
            val mkClip = if (current == mood) mkChosen else null
            if (mkClip != null) {
                MakoLibraryClip(mkClip, size, contentDescription, finish = wantsSwitch, onFinished = finishShown) // makoMuse
            } else {
            val set = custom
            val moodOwn = ownMoods[current]
            val poster = ownMoodPosters[current] ?: ownPoster
            if (set != null) {
                Image(
                    bitmap = set.forMood(current),
                    contentDescription = contentDescription,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(size),
                )
                // The clip for this mood, when the video model has made one: it plays over the
                // still and shows only once its first frame is on screen, so nothing flickers.
                // A clip of the person's own stands in for all of them (below, outside the fade).
                val clip = if (own == null && moodOwn == null) clips[current] else null
                if (clip != null) {
                    androidx.compose.runtime.key(clip.path) {
                        LoopingClip(
                            key = clip.path, modifier = Modifier.size(size),
                            finish = current == mood && wantsSwitch, onFinished = finishShown, // makoMuse
                        ) { it.setDataSource(clip.path) }
                    }
                }
            } else if ((moodOwn != null || own != null) && poster != null) {
                // No studio face: the clip's first frame is the still, for every mood.
                Image(
                    bitmap = poster,
                    contentDescription = contentDescription,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(size),
                )
            } else if (emoji != null) {
                Image(
                    bitmap = remember(emoji) { io.github.nanomuse.avatar.EmojiPortrait.bitmap(emoji!!).asImageBitmap() },
                    contentDescription = contentDescription,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(size),
                )
            } else {
                Image(
                    painter = painterResource(current.drawable),
                    contentDescription = contentDescription,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(size),
                )
                // The built-in character ships with its clips, so it moves without a video model.
                val res = if (own == null && moodOwn == null && !mkMooFace) current.motion else null // makoMuse: Moo's clips come from the library
                if (res != null) {
                    val context = androidx.compose.ui.platform.LocalContext.current
                    androidx.compose.runtime.key(res) {
                        LoopingClip(
                            key = "raw:$res", modifier = Modifier.size(size),
                            finish = current == mood && wantsSwitch, onFinished = finishShown, // makoMuse
                        ) { player ->
                            context.resources.openRawResourceFd(res).use { fd -> player.setDataSource(fd.fileDescriptor, fd.startOffset, fd.length) }
                        }
                    }
                }
            }
            if (moodOwn != null) {
                androidx.compose.runtime.key(moodOwn.key) {
                    LoopingClip(
                        key = moodOwn.key, modifier = Modifier.size(size),
                        finish = current == mood && wantsSwitch, onFinished = finishShown, // makoMuse
                    ) { it.setDataSource(moodOwn.file.path) }
                }
            }
            } // makoMuse: end of the faces without a library clip
        }
        // The person's own clip (#324): one clip for every mood, so it sits outside the mood
        // fade and keeps playing while the still under it changes.
        if (own != null && ownMoods[mood] == null && mkChosen == null) { // makoMuse: not over a library clip
            androidx.compose.runtime.key(own.key) {
                LoopingClip(key = own.key, modifier = Modifier.size(size)) { it.setDataSource(own.file.path) }
            }
        }
    }
}

/**
 * makoMuse: one clip of the library, over its still: Moo's own mood picture for Moo's clips,
 * the clip's first frame for a clip of the person's own.
 */
@Composable
private fun MakoLibraryClip(
    clip: io.github.nanomuse.avatar.MakoClipLibrary.Clip,
    size: Dp,
    contentDescription: String?,
    finish: Boolean,
    onFinished: () -> Unit,
) {
    val builtin = io.github.nanomuse.avatar.MakoClips.builtinMood(clip)
    val poster = remember(clip.id) { io.github.nanomuse.avatar.MakoClips.poster(clip) }
    if (builtin != null) {
        Image(
            painter = painterResource(builtin.drawable),
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(size),
        )
    } else if (poster != null) {
        Image(bitmap = poster, contentDescription = contentDescription, contentScale = ContentScale.Crop, modifier = Modifier.size(size))
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    val path = io.github.nanomuse.avatar.MakoClips.file(clip.id)?.path
    androidx.compose.runtime.key(clip.id) {
        LoopingClip(key = "mako:${clip.id}", modifier = Modifier.size(size), finish = finish, onFinished = onFinished) { player ->
            val res = builtin?.motion
            if (res != null) {
                context.resources.openRawResourceFd(res).use { fd -> player.setDataSource(fd.fileDescriptor, fd.startOffset, fd.length) }
            } else if (path != null) {
                player.setDataSource(path)
            }
        }
    }
}

/**
 * The face on its pale disc, the way both headers show it. Every face — the built-in dragon
 * too — brings its own white background and fills the disc.
 */
@Composable
fun AgentAvatarDisc(
    mood: AgentMood,
    discSize: Dp,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    onClick: (() -> Unit)? = null,
) {
    androidx.compose.foundation.layout.Box(
        modifier = modifier
            .size(discSize)
            .clip(CircleShape)
            .background(io.github.nanomuse.ui.home.avatarDiscColor()),
        contentAlignment = androidx.compose.ui.Alignment.Center,
    ) {
        AgentAvatar(
            mood = mood,
            size = discSize,
            contentDescription = contentDescription,
            onClick = onClick,
        )
    }
}

/**
 * A muted, looping MP4 on a [android.view.TextureView] — the platform player, no extra
 * dependency; the clips are small H.264 files the video model made. Transparent until the first
 * frame renders, paused while the app is in the background, released with the surface.
 */
@Composable
internal fun LoopingClip(
    key: String,
    modifier: Modifier = Modifier,
    // makoMuse: [finish] stops the looping, so the clip plays to its end and then calls [onFinished]
    finish: Boolean = false,
    onFinished: () -> Unit = {},
    open: (android.media.MediaPlayer) -> Unit,
) {
    var ready by remember(key) { mutableStateOf(false) }
    val player = remember(key) { android.media.MediaPlayer() }
    val finishNow by androidx.compose.runtime.rememberUpdatedState(finish)
    val onFinishedNow by androidx.compose.runtime.rememberUpdatedState(onFinished)
    androidx.compose.runtime.LaunchedEffect(key, finish) {
        runCatching {
            player.isLooping = !finish
            // the end was reached before this was asked (or the clip never started): let go now
            if (finish && ready && !player.isPlaying) onFinishedNow()
        }
    }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    androidx.compose.runtime.DisposableEffect(key) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            runCatching {
                when (event) {
                    androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> if (player.isPlaying) player.pause()
                    androidx.lifecycle.Lifecycle.Event.ON_RESUME -> if (ready && !player.isPlaying) player.start()
                    else -> {}
                }
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            runCatching { player.release() }
        }
    }
    androidx.compose.ui.viewinterop.AndroidView(
        factory = { ctx ->
            android.view.TextureView(ctx).apply {
                isOpaque = false
                surfaceTextureListener = object : android.view.TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(surface: android.graphics.SurfaceTexture, width: Int, height: Int) {
                        runCatching {
                            player.reset()
                            open(player)
                            player.setSurface(android.view.Surface(surface))
                            player.isLooping = !finishNow
                            player.setOnCompletionListener { if (finishNow) onFinishedNow() } // makoMuse
                            player.setVolume(0f, 0f)
                            player.setVideoScalingMode(android.media.MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING)
                            player.setOnPreparedListener { it.start() }
                            player.setOnInfoListener { _, what, _ ->
                                if (what == android.media.MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) ready = true
                                false
                            }
                            player.setOnErrorListener { _, _, _ -> if (finishNow) onFinishedNow(); true }
                            player.prepareAsync()
                        }
                    }
                    override fun onSurfaceTextureSizeChanged(surface: android.graphics.SurfaceTexture, width: Int, height: Int) {}
                    override fun onSurfaceTextureUpdated(surface: android.graphics.SurfaceTexture) {}
                    override fun onSurfaceTextureDestroyed(surface: android.graphics.SurfaceTexture): Boolean {
                        runCatching { player.setSurface(null) }
                        return true
                    }
                }
            }
        },
        modifier = modifier.graphicsLayer { alpha = if (ready) 1f else 0f },
    )
}
