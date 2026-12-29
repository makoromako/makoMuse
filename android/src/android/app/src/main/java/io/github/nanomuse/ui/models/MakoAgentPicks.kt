package io.github.nanomuse.ui.models

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import com.openminis.app.data.repository.ProviderRepository
import com.openminis.app.ui.components.SectionCard
import com.openminis.app.ui.components.SectionDesign
import com.openminis.app.ui.components.SectionDivider
import com.openminis.app.ui.components.SectionFooter
import com.openminis.app.ui.components.SectionHeader
import io.github.nanomuse.models.MakoAgentModels

/**
 * makoMuse: on Models the agent can call, the picks of Settings → Models, which the agent can
 * always call with `minis-model-use`; the list under it adds more. Read only: they change on
 * Settings → Models.
 */
@Composable
fun MakoAgentPicksSection(repo: ProviderRepository) {
    val context = LocalContext.current
    val config by repo.config.collectAsState()
    val picks = remember(config) { MakoAgentModels.picks(context, repo) }
    Column(Modifier.fillMaxWidth()) {
        SectionHeader(text = stringResource(R.string.mk_agent_picks_title))
        SectionCard {
            if (picks.isEmpty()) {
                Text(
                    text = stringResource(R.string.mk_agent_picks_none),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                )
            }
            picks.forEachIndexed { i, pick ->
                if (i > 0) SectionDivider()
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text(
                        text = stringResource(slotTitle(pick.slot)),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    val provider = config.instances.firstOrNull { it.id == pick.entry.providerInstanceId }?.label.orEmpty()
                    Text(
                        text = listOf(provider, pick.entry.model.id).filter { it.isNotBlank() }.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        SectionFooter(text = stringResource(R.string.mk_agent_picks_footer))
        Spacer(Modifier.height(SectionDesign.SectionTopGap))
    }
}
