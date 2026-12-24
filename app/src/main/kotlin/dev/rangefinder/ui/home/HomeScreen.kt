package dev.rangefinder.ui.home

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
import dev.rangefinder.ui.nav.ViewerSource

/** Placeholder. See `Viewer` in ui/nav for what `startHandle` holds. */
@Composable
fun HomeScreen(
    onOpenRemote: () -> Unit,
    onOpenViewer: (source: ViewerSource, startHandle: Long) -> Unit,
    onOpenSettings: () -> Unit,
) {
    Surface(Modifier.fillMaxSize()) {
        Box(contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.home_title), style = MaterialTheme.typography.headlineMedium)
        }
    }
}
