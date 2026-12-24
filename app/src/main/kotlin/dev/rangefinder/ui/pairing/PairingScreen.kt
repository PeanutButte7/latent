package dev.rangefinder.ui.pairing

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

/** Placeholder. Call [onPaired] once `CameraLink.pair` has returned. */
@Composable
fun PairingScreen(
    onPaired: () -> Unit,
) {
    Surface(Modifier.fillMaxSize()) {
        Box(contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.pairing_title), style = MaterialTheme.typography.headlineMedium)
        }
    }
}
