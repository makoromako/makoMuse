package io.github.nanomuse.ui.models

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openminis.app.R
import com.openminis.app.ui.settings.SettingsSection
import io.github.nanomuse.chat.MakoImageBudget
import kotlin.math.roundToInt

/** makoMuse: the slider for how many megabytes of pictures go with each request ([MakoImageBudget]). */
@Composable
fun MakoImageBudgetSection() {
    val context = LocalContext.current
    var mb by remember { mutableIntStateOf(MakoImageBudget.mb(context)) }
    SettingsSection(footer = stringResource(R.string.mk_image_budget_sub)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.mk_image_budget_title), fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                Text(stringResource(R.string.mk_image_budget_value, mb), fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Slider(
                value = mb.toFloat(),
                onValueChange = { v ->
                    val next = v.roundToInt().coerceIn(MakoImageBudget.MIN_MB, MakoImageBudget.MAX_MB)
                    if (next != mb) {
                        mb = next
                        MakoImageBudget.set(context, next)
                    }
                },
                valueRange = MakoImageBudget.MIN_MB.toFloat()..MakoImageBudget.MAX_MB.toFloat(),
                steps = MakoImageBudget.MAX_MB - MakoImageBudget.MIN_MB - 1,
            )
        }
    }
}
