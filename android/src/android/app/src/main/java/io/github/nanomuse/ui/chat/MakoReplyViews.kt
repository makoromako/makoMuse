package io.github.nanomuse.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openminis.app.R
import com.openminis.app.agent.SoulStore
import io.github.nanomuse.chat.MakoReply

/**
 * makoMuse: the reply being written, shown at the top of the composer: who is quoted, the first
 * lines of what is quoted, and a cross to drop it. Nothing shows when there is no reply.
 */
@Composable
fun MakoReplyBar(modifier: Modifier = Modifier) {
    val quote by MakoReply.quote.collectAsState()
    val q = quote ?: return
    val soul by SoulStore.cachedMetadata.collectAsState()
    val who = if (q.fromAgent) {
        stringResource(R.string.mk_reply_to_agent, soul.name.trim().ifEmpty { stringResource(R.string.app_name) })
    } else {
        stringResource(R.string.mk_reply_to_you)
    }
    val accent = MaterialTheme.colorScheme.onSurface
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 4.dp, top = 8.dp)
            .height(IntrinsicSize.Min),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .width(3.dp)
                .fillMaxHeight()
                .clip(RoundedCornerShape(2.dp))
                .background(accent.copy(alpha = 0.5f)),
        )
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f).padding(vertical = 2.dp)) {
            Text(who, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = accent)
            Text(
                q.text,
                fontSize = 13.sp,
                lineHeight = 17.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = { MakoReply.cancel() }, modifier = Modifier.size(36.dp)) {
            Icon(
                Icons.Filled.Close,
                contentDescription = stringResource(R.string.mk_reply_cancel),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/** The quoted part of a sent message, inside its bubble: a bar on the left and the words, a little quieter. */
@Composable
fun MakoQuoteBlock(text: String, color: Color, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .padding(bottom = 6.dp)
            .height(IntrinsicSize.Min),
    ) {
        Box(
            Modifier
                .width(3.dp)
                .fillMaxHeight()
                .clip(RoundedCornerShape(2.dp))
                .background(color.copy(alpha = 0.45f)),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text,
            fontSize = 14.sp,
            lineHeight = 19.sp,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
            color = color.copy(alpha = 0.75f),
        )
    }
}
