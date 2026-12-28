package io.github.nanomuse.talk

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import io.github.nanomuse.avatar.AvatarStore
import io.github.nanomuse.avatar.OwnClip
import io.github.nanomuse.talk.MakoLipTrack.Mouth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val FRAME_NANOS = 12_000_000L

/** makoMuse: the size of the face on the chat while it talks. */
private val TALK_DISC = 210.dp

/** From this size on the face is framed from the chest up; at the header's own sizes all of Moo shows. */
private val WHOLE_UP_TO = 76.dp

/**
 * makoMuse: the header's face size: [disc] at rest, and big while Moo talks, unless the setting
 * is off, the person tapped it small, or the face is not Moo.
 */
@Composable
fun rememberMakoTalkDisc(disc: Dp?): Dp? {
    if (disc == null) return null
    val context = LocalContext.current
    val talking by MakoTalk.talking.collectAsState()
    val small by MakoTalk.keptSmall.collectAsState()
    val moo = rememberMooIsTheFace()
    val big = talking && !small && moo && remember(talking) { MakoTalk.grows(context) }
    val size by animateDpAsState(if (big) TALK_DISC else disc, tween(360, easing = FastOutSlowInEasing), label = "makoTalkDisc")
    return size
}

/** Whether the face is Moo rather than a picture, an emoji or a clip of the person's own. */
@Composable
private fun rememberMooIsTheFace(): Boolean {
    val custom by AvatarStore.current.collectAsState()
    val emoji by AvatarStore.emoji.collectAsState()
    val clip by OwnClip.current.collectAsState()
    val moods by OwnClip.moods.collectAsState()
    return custom == null && emoji == null && clip == null && moods.isEmpty()
}

/** makoMuse: Moo talking, drawn live from one picture: its mouth follows the audio being played. */
@Composable
fun MakoMooFace(size: Dp, description: String?, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val art by produceState(MooArt.ready) { if (value == null) value = withContext(Dispatchers.IO) { MooArt.load(context) } }
    val painter = remember { MooPainter() }
    val frame = remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        var last = 0L
        while (true) withFrameNanos { now ->
            // about 60 times a second is plenty, also on a 165 Hz screen
            if (now - last < FRAME_NANOS) return@withFrameNanos
            painter.step(if (last == 0L) 0f else (now - last) / 1e9f)
            last = now
            frame.longValue = now
        }
    }
    val whole = 1f - ((size - WHOLE_UP_TO) / (TALK_DISC - WHOLE_UP_TO)).coerceIn(0f, 1f)
    androidx.compose.foundation.Canvas(
        modifier.size(size).semantics { if (description != null) contentDescription = description },
    ) {
        frame.longValue // drawn again each frame
        art?.let { a -> drawIntoCanvas { painter.draw(it.nativeCanvas, this.size.width, a, whole) } }
    }
}

/** Moo's picture without mouth and eyes, and the eyes on their own. Kept once loaded. */
internal class MooArt(val plate: Bitmap, val eyes: Bitmap) {
    companion object {
        @Volatile var ready: MooArt? = null
            private set

        fun load(context: Context): MooArt? = ready ?: runCatching {
            val asIs = BitmapFactory.Options().apply { inScaled = false }
            fun read(id: Int) = BitmapFactory.decodeResource(context.resources, id, asIs)!!.apply { setHasMipMap(true) }
            MooArt(read(R.drawable.mk_moo_plate), read(R.drawable.mk_moo_eyes))
        }.getOrNull()?.also { ready = it }
    }
}

/** Moves and draws Moo; [step] once a frame, then [draw]. Main thread. */
internal class MooPainter {
    private val motion = MakoMooMotion()
    private val pose = MakoMooRig.Pose()
    private val mouth = MakoLipTrack.REST.copyOf()
    private val wanted = FloatArray(Mouth.SIZE)
    private val verts = FloatArray(MakoMooRig.VERTS)

    private var speech: MakoTalk.Speech? = null
    private var clock = MakoSmoothClock()
    private var speed = 1f
    private var sinceAsked = ASK_EVERY

    private val picture = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private val box = RectF()
    private val from = android.graphics.Rect()

    fun step(seconds: Float) {
        val now = MakoTalk.speech.value
        if (now !== speech) {
            speech = now
            clock = MakoSmoothClock()
            sinceAsked = ASK_EVERY
        }
        val track = now?.track
        // asking the player takes a call to another process, so not every frame
        sinceAsked += seconds
        val ask = sinceAsked >= ASK_EVERY
        if (ask && now != null) {
            sinceAsked = 0f
            speed = now.speed
        }
        val at = if (now == null) null else clock.tick(if (ask) now.position() else null, seconds, speed)
        if (track != null && at != null) track.mouthAt(at, wanted) else MakoLipTrack.REST.copyInto(wanted)
        // the track is smooth already; this only softens the joins between two pieces of audio
        val pull = (seconds * 45f).coerceIn(0f, 1f)
        for (i in mouth.indices) mouth[i] += (wanted[i] - mouth[i]) * pull
        val nod = if (track != null && at != null) track.nodAt(at) else 0f
        motion.step(seconds, if (track != null && at != null) track.voicedAt(at) else now != null)
        pose.nod += (nod - pose.nod) * pull
        pose.tilt = motion.tilt
        pose.turn = motion.turn
        pose.breath = motion.breath
    }

    /** Draws into a square [side] wide: all of Moo at [whole] 1, from the chest up at 0. */
    fun draw(canvas: Canvas, side: Float, art: MooArt, whole: Float) {
        canvas.save()
        canvas.drawColor(Color.WHITE)
        val left = 140f * (1 - whole)
        val top = 34f * (1 - whole)
        val scale = side / (788f + (MakoMooRig.PICTURE - 788f) * whole)
        canvas.scale(scale, scale)
        canvas.translate(-left, -top)
        MakoMooRig.mesh(pose, verts)
        canvas.drawBitmapMesh(art.plate, MakoMooRig.CELLS, MakoMooRig.CELLS, verts, 0, null, 0, picture)
        on(canvas, MakoMooRig.LEFT_EYE_X, MakoMooRig.LEFT_EYE_Y) { eye(canvas, art, 0) }
        on(canvas, MakoMooRig.RIGHT_EYE_X, MakoMooRig.RIGHT_EYE_Y) { eye(canvas, art, 1) }
        on(canvas, MakoMooRig.MOUTH_X, MakoMooRig.MOUTH_Y) { mouth(canvas) }
        canvas.restore()
    }

    /** Draws [what] where the picture's point ([x], [y]) has moved to, leaning with the head. */
    private inline fun on(canvas: Canvas, x: Float, y: Float, what: () -> Unit) {
        canvas.save()
        MakoMooRig.move(x, y, pose) { nx, ny -> canvas.translate(nx, ny) }
        canvas.rotate(pose.tilt)
        what()
        canvas.restore()
    }

    private fun eye(canvas: Canvas, art: MooArt, which: Int) {
        val shut = motion.blink
        if (shut >= .8f) {
            path.rewind()
            path.moveTo(-15f, 2f)
            path.cubicTo(-8f, 10f, 8f, 10f, 15f, 2f)
            line.color = INK
            line.strokeWidth = 4.6f
            canvas.drawPath(path, line)
            return
        }
        val half = art.eyes.height / 2
        val tall = half * maxOf(1 - shut, .12f)
        from.set(which * 2 * half, 0, (which + 1) * 2 * half, 2 * half)
        box.set(-half.toFloat(), shut * 3 - tall, half.toFloat(), shut * 3 + tall)
        canvas.drawBitmap(art.eyes, from, box, picture)
    }

    private fun mouth(canvas: Canvas) {
        val w = mouth[Mouth.HALF_WIDTH]
        val open = maxOf(mouth[Mouth.OPEN], 0f)
        val smile = mouth[Mouth.SMILE] * .95f
        // the rounder the mouth, the fuller its corners
        val k = w * (.55f + .45f * (open / (1.3f * w)).coerceIn(0f, 1f))
        val upper = (smile - .32f * open) * 4 / 3
        val lower = (smile + .68f * open) * 4 / 3
        path.rewind()
        path.moveTo(-w, 0f)
        path.cubicTo(-k, upper, k, upper, w, 0f)
        path.cubicTo(k, lower, -k, lower, -w, 0f)
        path.close()
        if (open > 1.2f) {
            canvas.save()
            canvas.clipPath(path)
            fill.color = INSIDE
            canvas.drawPath(path, fill)
            fill.color = TONGUE
            fill.alpha = (255 * (mouth[Mouth.TONGUE] * 1.6f).coerceIn(0f, 1f)).toInt()
            val mid = smile + .56f * open + 2
            val high = maxOf(open * .42f, .5f)
            box.set(-w * .72f, mid - high, w * .72f, mid + high)
            canvas.drawOval(box, fill)
            teeth.rewind()
            teeth.moveTo(-w, 0f)
            teeth.cubicTo(-k, upper, k, upper, w, 0f)
            line.color = TEETH
            line.alpha = (255 * (mouth[Mouth.TEETH] * 1.3f).coerceIn(0f, 1f)).toInt()
            line.strokeWidth = 2 * minOf(open * .38f, 7f)
            canvas.drawPath(teeth, line)
            canvas.restore()
        }
        line.color = INK
        line.strokeWidth = 4.4f
        canvas.drawPath(path, line)
    }

    private val teeth = Path()

    private companion object {
        const val ASK_EVERY = 0.08f
        val INK = Color.rgb(31, 18, 15)
        val INSIDE = Color.rgb(77, 23, 26)
        val TONGUE = Color.rgb(242, 128, 133)
        val TEETH = Color.rgb(255, 250, 240)
    }
}
