package io.github.nanomuse.ui.chat

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import kotlinx.coroutines.launch

/**
 * makoMuse: what holding a picture or video in an agent reply can do. The chat screen provides
 * it; without it (previews, other screens) a hold does nothing, as before.
 */
class MakoMediaActions(
    /** Quote the picture or video in the composer: its kind, name and where it lives. */
    val onReply: (kind: String, name: String, url: String) -> Unit,
    /** Delete the message it sits in; null hides the item (a reply is still arriving). */
    val onDelete: ((messageId: String) -> Unit)?,
)

val LocalMakoMediaActions = staticCompositionLocalOf<MakoMediaActions?> { null }

/** makoMuse: the gestures for a picture or video, and the menu a hold opens (placed inside it). */
class MakoMediaHoldState(val modifier: Modifier, val menu: @Composable () -> Unit)

/**
 * makoMuse: a tap still does what it did ([onTap]); a hold opens Reply and Delete message. Put
 * [MakoMediaHoldState.modifier] on the picture or video and call [MakoMediaHoldState.menu]
 * inside the same layout, so the menu opens next to it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun rememberMakoMediaHold(kind: String, url: String, messageId: String?, onTap: (() -> Unit)?, file: java.io.File? = null): MakoMediaHoldState {
    val actions = LocalMakoMediaActions.current
        ?: return MakoMediaHoldState(if (onTap != null) Modifier.clickable { onTap() } else Modifier) {}
    var menu by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val modifier = Modifier.combinedClickable(
        onClick = { onTap?.invoke() },
        onLongClick = {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            menu = true
        },
    )
    return MakoMediaHoldState(modifier) {
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.mk_reply)) },
                onClick = {
                    menu = false
                    val name = url.substringBefore('?').trimEnd('/').substringAfterLast('/')
                    actions.onReply(kind, name, url)
                },
                leadingIcon = { Icon(Icons.AutoMirrored.Filled.Reply, contentDescription = null, modifier = Modifier.size(18.dp)) },
            )
            // Save to device: the file as it is, into Pictures or Movies/makoMuse
            if (file != null || url.startsWith("https://") || url.startsWith("http://")) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.mk_save_to_device)) },
                    onClick = {
                        menu = false
                        scope.launch { io.github.nanomuse.media.MakoSaveMedia.saveAndTell(context, file, url) }
                    },
                    leadingIcon = { Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(18.dp)) },
                )
            }
            val delete = actions.onDelete
            if (delete != null && messageId != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.mk_delete_message), color = MaterialTheme.colorScheme.error) },
                    onClick = { menu = false; delete(messageId) },
                    leadingIcon = {
                        Icon(Icons.Filled.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                    },
                )
            }
        }
    }
}

/** makoMuse: [rememberMakoMediaHold] around [content], which receives the gesture modifier. */
@Composable
fun MakoMediaHold(
    kind: String,
    url: String,
    messageId: String?,
    onTap: (() -> Unit)?,
    file: java.io.File? = null,
    content: @Composable (Modifier) -> Unit,
) {
    val hold = rememberMakoMediaHold(kind, url, messageId, onTap, file)
    Box {
        content(hold.modifier)
        hold.menu()
    }
}
