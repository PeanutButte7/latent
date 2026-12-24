package dev.rangefinder.ui.common

import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import dev.rangefinder.LocalAppGraph
import dev.rangefinder.link.LinkPermissions
import dev.rangefinder.media.CameraFile

/**
 * Starts imports, and asks to show notifications along with the first one. The import does not
 * wait for the answer; it only decides whether progress shows outside the app.
 */
@Composable
fun rememberImportStarter(): (List<CameraFile>) -> Unit {
    val context = LocalContext.current
    val imports = LocalAppGraph.current.media.imports
    var asked by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(RequestPermission()) {}
    return { files ->
        imports.enqueue(files)
        if (!asked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, LinkPermissions.notifications) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            asked = true
            launcher.launch(LinkPermissions.notifications)
        }
    }
}
