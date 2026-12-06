package com.maxrave.simpmusic.ui.component

import androidx.compose.runtime.Composable
import androidx.navigation.NavController
import com.maxrave.simpmusic.expect.ui.PlatformBackdrop
import com.maxrave.simpmusic.viewModel.SharedViewModel
import kotlin.reflect.KClass

// Phase 1: the plain Material bar, so iPhone always has its tabs whichever style is picked.
@Composable
actual fun LiquidGlassAppBottomNavigationBar(
    startDestination: Any,
    navController: NavController,
    backdrop: PlatformBackdrop,
    viewModel: SharedViewModel,
    isScrolledToTop: Boolean,
    showAnalyticsTab: Boolean,
    showMixForYouTab: Boolean,
    onOpenNowPlaying: () -> Unit,
    liquidGlass: Boolean,
    reloadDestinationIfNeeded: (KClass<*>) -> Unit,
) {
    AppBottomNavigationBar(
        startDestination = startDestination,
        navController = navController,
        showAnalyticsTab = showAnalyticsTab,
        showMixForYouTab = showMixForYouTab,
        reloadDestinationIfNeeded = reloadDestinationIfNeeded,
    )
}
