package dev.rangefinder.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import dev.rangefinder.ui.common.groupedListColors

internal fun MutableList<SettingsRow>.item(
    title: String,
    supporting: String? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
) {
    add(SettingsRow(title, supporting, enabled, checked = null, onClick))
}

internal fun MutableList<SettingsRow>.switch(
    title: String,
    supporting: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    add(SettingsRow(title, supporting, enabled = true, checked) { onCheckedChange(!checked) })
}

internal class SettingsRow(
    val title: String,
    val supporting: String?,
    val enabled: Boolean,
    /** Null for a row without a switch. */
    val checked: Boolean?,
    val onClick: (() -> Unit)?,
)

/**
 * A titled group of Material segmented list items. Takes a list, not a content lambda, because each
 * item's shape depends on its place in the group.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SettingsGroup(title: String, rows: List<SettingsRow>) {
    Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
        Text(
            title,
            Modifier
                .padding(start = 16.dp, bottom = 8.dp)
                .semantics { heading() },
            color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.labelLarge,
        )
        rows.forEachIndexed { index, row -> SettingsRowItem(row, index, rows.size) }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SettingsRowItem(row: SettingsRow, index: Int, count: Int) {
    val shapes = ListItemDefaults.segmentedShapes(index, count)
    val supporting: @Composable (() -> Unit)? = row.supporting?.let { { Text(it) } }
    val trailing: @Composable (() -> Unit)? = row.checked?.let { { Switch(it, onCheckedChange = null) } }
    if (row.onClick == null) {
        SegmentedListItem(shapes, colors = groupedListColors(), supportingContent = supporting, trailingContent = trailing) { Text(row.title) }
    } else {
        SegmentedListItem(
            onClick = row.onClick,
            shapes = shapes,
            colors = groupedListColors(),
            // The whole row is the switch. The item's own `checked` variant would tint it as selected.
            modifier = if (row.checked == null) {
                Modifier
            } else {
                Modifier.semantics {
                    role = Role.Switch
                    toggleableState = ToggleableState(row.checked)
                }
            },
            enabled = row.enabled,
            supportingContent = supporting,
            trailingContent = trailing,
        ) { Text(row.title) }
    }
}
