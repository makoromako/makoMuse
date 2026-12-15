package io.github.nanomuse.ui.avatar

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openminis.app.R
import io.github.nanomuse.avatar.MakoClipLibrary
import io.github.nanomuse.avatar.MakoClipLibrary.Clip
import io.github.nanomuse.avatar.MakoClipLibrary.Condition
import io.github.nanomuse.avatar.MakoClipLibrary.Trigger
import io.github.nanomuse.avatar.MakoClips
import io.github.nanomuse.ui.home.MuseTones
import io.github.nanomuse.ui.home.avatarDiscColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.random.Random

/**
 * makoMuse: the avatar page's clip library ([MakoClips]): the conditions in the order they are
 * tried, each with its clips and their shares, a Test that plays one of them as the face would,
 * and the means to add, change, move and delete them.
 */
@Composable
fun MakoClipsSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lib by MakoClips.library.collectAsState()
    var open by remember { mutableStateOf<String?>(null) }
    var addTo by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf<Pair<String, Clip>?>(null) }
    var confirmReset by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        val target = addTo ?: return@rememberLauncherForActivityResult
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        busy = true
        note = null
        scope.launch {
            val results = withContext(Dispatchers.IO) { uris.map { MakoClips.import(context, it, target) } }
            val added = results.filterIsInstance<MakoClips.Added.Ok>().map { it.clip }
            if (added.isNotEmpty()) {
                MakoClips.update { l ->
                    val mine = l.clipsOf(target).filter { c -> added.none { it.id == c.id } } + added
                    val shares = MakoClipLibrary.evenShares(mine.size)
                    val rebalanced = mine.mapIndexed { i, c -> c.copy(weight = shares[i]) }
                    l.copy(clips = l.clips.filter { it.conditionId != target } + rebalanced)
                }
            }
            val problems = results.mapNotNull { r ->
                when (r) {
                    is MakoClips.Added.Refused -> context.getString(R.string.mk_clips_refused, r.name, refusalText(context, r.why, r.probe))
                    is MakoClips.Added.Failed -> context.getString(R.string.mk_clips_refused, r.name, r.message)
                    else -> null
                }
            }
            note = (listOf(context.getString(R.string.mk_clips_added, added.size)) + problems).joinToString("\n")
            busy = false
        }
    }

    fun edit(id: String, change: (Condition) -> Condition) =
        MakoClips.update { l -> l.copy(conditions = l.conditions.map { if (it.id == id) change(it) else it }) }

    Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
        HorizontalDivider(color = MuseTones.hairline)
        Spacer(Modifier.height(14.dp))
        Text(stringResource(R.string.mk_clips_title), fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.height(4.dp))
        Caption(stringResource(R.string.mk_clips_body))
        Spacer(Modifier.height(10.dp))

        lib.conditions.forEachIndexed { index, c ->
            val clips = lib.clipsOf(c.id)
            val expanded = open == c.id
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 5.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MuseTones.surface),
            ) {
                Row(
                    Modifier.fillMaxWidth().clickable { open = if (expanded) null else c.id }.padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(c.name, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = if (c.enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            triggerLabel(c.trigger) + " · " + context.resources.getQuantityString(R.plurals.mk_clips_count, clips.size, clips.size),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = {
                        val pick = MakoClipLibrary.pick(MakoClipLibrary.poolOf(lib, c.id) { MakoClips.available(it) }, Random.nextDouble())
                        if (pick == null) note = context.getString(R.string.mk_clips_test_none) else testing = c.id to pick
                    }) { Text(stringResource(R.string.mk_clips_test)) }
                    Icon(if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                testing?.takeIf { it.first == c.id }?.let { (_, clip) ->
                    TestPlayer(clip, chance = MakoClipLibrary.chances(clips).getOrNull(clips.indexOf(clip)) ?: 0) { testing = null }
                }
                if (expanded) ConditionEditor(
                    c = c,
                    clips = clips,
                    first = index == 0,
                    last = index == lib.conditions.lastIndex,
                    busy = busy && addTo == c.id,
                    onEdit = { change -> edit(c.id, change) },
                    onAdd = {
                        addTo = c.id
                        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
                    },
                    onMove = { by ->
                        MakoClips.update { l ->
                            val list = l.conditions.toMutableList()
                            val i = list.indexOfFirst { it.id == c.id }
                            val j = i + by
                            if (i >= 0 && j in list.indices) { val t = list[i]; list[i] = list[j]; list[j] = t }
                            l.copy(conditions = list)
                        }
                    },
                    onDelete = {
                        MakoClips.update { l -> l.copy(conditions = l.conditions.filter { it.id != c.id }, clips = l.clips.filter { it.conditionId != c.id }) }
                        open = null
                    },
                )
            }
        }

        note?.let {
            Spacer(Modifier.height(6.dp))
            Caption(it)
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = {
                val id = UUID.randomUUID().toString().take(8)
                MakoClips.update { l ->
                    l.copy(conditions = l.conditions + Condition(id, context.getString(R.string.mk_clips_new_name), Trigger.REPLY))
                }
                open = id
            }) { Text(stringResource(R.string.mk_clips_new)) }
            TextButton(onClick = { confirmReset = true }) { Text(stringResource(R.string.mk_clips_reset)) }
        }
        Caption(stringResource(R.string.mk_clips_limits))
        Spacer(Modifier.height(4.dp))
        Caption(stringResource(R.string.mk_clips_backed_up))
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text(stringResource(R.string.mk_clips_reset_confirm_title)) },
            text = { Text(stringResource(R.string.mk_clips_reset_confirm_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmReset = false
                    open = null
                    MakoClips.update { MakoClipLibrary.defaults() }
                }) { Text(stringResource(R.string.mk_clips_reset_do)) }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text(stringResource(R.string.mk_clips_cancel)) } },
        )
    }
}

@Composable
private fun Caption(text: String) {
    Text(text, fontSize = 12.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun triggerLabel(t: Trigger): String = stringResource(
    when (t) {
        Trigger.REST -> R.string.mk_trigger_rest
        Trigger.WORKING -> R.string.mk_trigger_working
        Trigger.WAITING -> R.string.mk_trigger_waiting
        Trigger.DONE -> R.string.mk_trigger_done
        Trigger.ERROR -> R.string.mk_trigger_error
        Trigger.REPLY -> R.string.mk_trigger_reply
    },
)

/** The face's circle playing [clip] once, the way the chat would show it, then gone. */
@Composable
private fun TestPlayer(clip: Clip, chance: Int, onDone: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(96.dp).clip(CircleShape).background(avatarDiscColor())) {
            Thumb(clip, 96)
            val context = LocalContext.current
            val builtin = MakoClips.builtinMood(clip)
            val path = MakoClips.file(clip.id)?.path
            androidx.compose.runtime.key(clip.id, chance) {
                LoopingClip(key = "test:${clip.id}", modifier = Modifier.size(96.dp), finish = true, onFinished = onDone) { player ->
                    val res = builtin?.motion
                    if (res != null) {
                        context.resources.openRawResourceFd(res).use { fd -> player.setDataSource(fd.fileDescriptor, fd.startOffset, fd.length) }
                    } else if (path != null) {
                        player.setDataSource(path)
                    }
                }
            }
        }
        Spacer(Modifier.width(12.dp))
        Text(
            stringResource(R.string.mk_clips_testing, clip.label, chance),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onDone) { Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.mk_clips_cancel)) }
    }
}

/** A clip's still: Moo's mood picture, or the clip's first frame. */
@Composable
private fun Thumb(clip: Clip, sizeDp: Int) {
    val builtin = MakoClips.builtinMood(clip)
    val poster = remember(clip.id) { MakoClips.poster(clip) }
    val m = Modifier.size(sizeDp.dp).clip(CircleShape)
    when {
        builtin != null -> Image(painterResource(builtin.drawable), contentDescription = null, contentScale = ContentScale.Crop, modifier = m)
        poster != null -> Image(poster, contentDescription = null, contentScale = ContentScale.Crop, modifier = m)
        else -> Box(m.background(MuseTones.fill))
    }
}

@Composable
private fun ConditionEditor(
    c: Condition,
    clips: List<Clip>,
    first: Boolean,
    last: Boolean,
    busy: Boolean,
    onEdit: ((Condition) -> Condition) -> Unit,
    onAdd: () -> Unit,
    onMove: (Int) -> Unit,
    onDelete: () -> Unit,
) {
    var triggerMenu by remember { mutableStateOf(false) }
    var wordsText by remember(c.id) { mutableStateOf(c.words.joinToString(", ")) }
    Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 12.dp)) {
        OutlinedTextField(
            value = c.name,
            onValueChange = { v -> onEdit { it.copy(name = v.take(60)) } },
            label = { Text(stringResource(R.string.mk_clips_name)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.mk_clips_trigger_label), fontSize = 14.sp, modifier = Modifier.weight(1f))
            Box {
                TextButton(onClick = { triggerMenu = true }) { Text(triggerLabel(c.trigger)) }
                DropdownMenu(expanded = triggerMenu, onDismissRequest = { triggerMenu = false }) {
                    Trigger.entries.forEach { t ->
                        DropdownMenuItem(text = { Text(triggerLabel(t)) }, onClick = { triggerMenu = false; onEdit { it.copy(trigger = t) } })
                    }
                }
            }
        }
        if (c.trigger == Trigger.REPLY) {
            OutlinedTextField(
                value = c.description,
                onValueChange = { v -> onEdit { it.copy(description = v.take(300)) } },
                label = { Text(stringResource(R.string.mk_clips_description)) },
                placeholder = { Text(stringResource(R.string.mk_clips_description_hint)) },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = wordsText,
                onValueChange = { v ->
                    wordsText = v
                    onEdit { it.copy(words = v.split(',').map(String::trim).filter(String::isNotEmpty).take(50)) }
                },
                label = { Text(stringResource(R.string.mk_clips_words)) },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(4.dp))
            Caption(stringResource(R.string.mk_clips_reply_hint))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.mk_clips_on), fontSize = 14.sp, modifier = Modifier.weight(1f))
            Switch(checked = c.enabled, onCheckedChange = { on -> onEdit { it.copy(enabled = on) } })
        }
        Spacer(Modifier.height(4.dp))
        if (clips.isEmpty()) Caption(stringResource(R.string.mk_clips_none))
        val chances = MakoClipLibrary.chances(clips)
        clips.forEachIndexed { i, clip ->
            ClipRow(
                clip = clip,
                chance = chances.getOrElse(i) { 0 },
                alone = clips.size == 1,
                // the condition's other clips take the rest of 100, so its shares stay its own
                onShare = { v -> setShares(c.id) { mine -> MakoClipLibrary.setShare(mine.map { it.weight }, i, v) } },
                onRemove = {
                    MakoClips.update { l ->
                        val kept = l.clips.filterNot { it.id == clip.id && it.conditionId == c.id }
                        val ws = MakoClipLibrary.rescale(kept.filter { it.conditionId == c.id }.map { it.weight })
                        var k = 0
                        l.copy(clips = kept.map { if (it.conditionId == c.id) it.copy(weight = ws[k++]) else it })
                    }
                },
            )
        }
        if (clips.isNotEmpty()) {
            val total = clips.sumOf { it.weight }
            if (total != 100) Caption(stringResource(R.string.mk_clips_total_off, total))
            if (clips.any { it.isBuiltin }) Caption(stringResource(R.string.mk_clips_moo_note))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onAdd, enabled = !busy) { Text(stringResource(R.string.mk_clips_add)) }
            if (busy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            if (clips.size > 1) {
                TextButton(onClick = { setShares(c.id) { mine -> MakoClipLibrary.evenShares(mine.size) } }) {
                    Text(stringResource(R.string.mk_clips_even))
                }
            }
        }
        Row {
            if (!first) TextButton(onClick = { onMove(-1) }) { Text(stringResource(R.string.mk_clips_up)) }
            if (!last) TextButton(onClick = { onMove(1) }) { Text(stringResource(R.string.mk_clips_down)) }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onDelete) { Text(stringResource(R.string.mk_clips_delete), color = MaterialTheme.colorScheme.error) }
        }
    }
}

/** The shares of one condition's clips, in their order, replaced by what [weightsOf] makes of them. */
private fun setShares(conditionId: String, weightsOf: (List<Clip>) -> List<Int>) = MakoClips.update { l ->
    val ws = weightsOf(l.clipsOf(conditionId))
    var k = 0
    l.copy(clips = l.clips.map { if (it.conditionId == conditionId && k < ws.size) it.copy(weight = ws[k++]) else it })
}

@Composable
private fun ClipRow(clip: Clip, chance: Int, alone: Boolean, onShare: (Int) -> Unit, onRemove: () -> Unit) {
    var text by remember(clip.id, clip.conditionId, clip.weight) { mutableStateOf(clip.weight.toString()) }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Thumb(clip, 40)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(clip.label, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val secs = (clip.durationMs / 1000L).toInt()
            Text(
                (if (secs > 0) "$secs s · " else "") + stringResource(R.string.mk_clips_chance, chance),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        OutlinedTextField(
            value = text,
            onValueChange = { v ->
                val digits = v.filter(Char::isDigit).take(3)
                text = digits
                val w = digits.toIntOrNull()?.coerceIn(0, 100) ?: return@OutlinedTextField
                onShare(w)
            },
            enabled = !alone,
            suffix = { Text("%") },
            label = { Text(stringResource(R.string.mk_clips_share)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.width(92.dp),
        )
        IconButton(onClick = onRemove) { Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.mk_clips_remove)) }
    }
}
