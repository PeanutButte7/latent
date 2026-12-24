package dev.rangefinder.ui.remote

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

/** Placeholder. Already inside the forced-dark theme. */
@Composable
fun RemoteScreen(
    onBack: () -> Unit,
    onOpenViewer: (source: ViewerSource, startHandle: Long) -> Unit,
) {
    Surface(Modifier.fillMaxSize()) {
        Box(contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.remote_title), style = MaterialTheme.typography.headlineMedium)
        }
    }
}
