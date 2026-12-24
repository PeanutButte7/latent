package dev.rangefinder.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import dev.rangefinder.R

/** Placeholder. Forgetting the camera needs no callback: the nav graph reacts to it. */
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
) {
    Surface(Modifier.fillMaxSize()) {
        Box(contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.settings_title), style = MaterialTheme.typography.headlineMedium)
        }
    }
}
