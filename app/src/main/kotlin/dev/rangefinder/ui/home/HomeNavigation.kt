package dev.rangefinder.ui.home

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationItemIconPosition
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarArrangement
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.rangefinder.R
import dev.rangefinder.ui.nav.ViewerSource

/** Where one can go from Home and back: [selected] is the photos on screen, or null on Home itself. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun HomeNavigation(selected: ViewerSource?, onHome: () -> Unit, onBrowse: (ViewerSource) -> Unit) {
    // As Material recommends: from a medium width on, labels beside the icons and the items together in the middle.
    val isWide = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() } >= MEDIUM_WIDTH

    @Composable
    fun Destination(isSelected: Boolean, onClick: () -> Unit, @StringRes label: Int, @DrawableRes icon: Int, @DrawableRes filled: Int) {
        ShortNavigationBarItem(
            selected = isSelected,
            onClick = onClick,
            icon = { Icon(painterResource(if (isSelected) filled else icon), contentDescription = null) },
            label = { Text(stringResource(label)) },
            iconPosition = if (isWide) NavigationItemIconPosition.Start else NavigationItemIconPosition.Top,
        )
    }

    ShortNavigationBar(
        arrangement = if (isWide) ShortNavigationBarArrangement.Centered else ShortNavigationBarArrangement.EqualWeight,
    ) {
        Destination(selected == null, onHome, R.string.library_tab_home, R.drawable.ic_library_home, R.drawable.ic_library_home_filled)
        Destination(
            selected == ViewerSource.Camera, { onBrowse(ViewerSource.Camera) },
            R.string.library_tab_camera, R.drawable.ic_library_card, R.drawable.ic_library_card_filled,
        )
        Destination(
            selected == ViewerSource.Imported, { onBrowse(ViewerSource.Imported) },
            R.string.library_tab_imported, R.drawable.ic_library_photos, R.drawable.ic_library_photos_filled,
        )
    }
}

private val MEDIUM_WIDTH = 600.dp
