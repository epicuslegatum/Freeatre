package com.github.damontecres.wholphin.ui.nav

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import androidx.tv.material3.DrawerValue
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.rememberDrawerState
import com.github.damontecres.wholphin.data.model.JellyfinServer
import com.github.damontecres.wholphin.data.model.JellyfinUser
import com.github.damontecres.wholphin.preferences.UserPreferences
import com.github.damontecres.wholphin.services.BackdropService
import com.github.damontecres.wholphin.services.CardLookService
import com.github.damontecres.wholphin.services.NavigationManager
import com.github.damontecres.wholphin.ui.ambience.Ambience
import com.github.damontecres.wholphin.ui.ambience.LocalAmbience
import com.github.damontecres.wholphin.ui.ambience.Mist
import com.github.damontecres.wholphin.ui.ambience.lit
import com.github.damontecres.wholphin.ui.components.ErrorMessage
import com.github.damontecres.wholphin.ui.launchIO
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

// Top scrim configuration for text readability (clock, season tabs)
const val TOP_SCRIM_ALPHA = 0.55f
const val TOP_SCRIM_END_FRACTION = 0.25f // Fraction of backdrop image height

@HiltViewModel
class ApplicationContentViewModel
    @Inject
    constructor(
        val backdropService: BackdropService,
        private val cardLookService: CardLookService,
    ) : ViewModel() {
        val look = cardLookService.look

        init {
            // Library pages keep checking, but the mist is on the others too
            viewModelScope.launchIO { cardLookService.refresh() }
        }

        fun clearBackdrop() {
            viewModelScope.launchIO { backdropService.clearBackdrop() }
        }
    }

/**
 * This is generally the root composable of the of the app
 *
 * Here the navigation backstack is used and pages are rendered in the nav drawer or full screen
 */
@Composable
fun ApplicationContent(
    server: JellyfinServer,
    user: JellyfinUser,
    navigationManager: NavigationManager,
    preferences: UserPreferences,
    modifier: Modifier = Modifier,
    enableTopScrim: Boolean = true,
    viewModel: ApplicationContentViewModel = hiltViewModel(),
) {
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val ambience = remember { Ambience() }
    LaunchedEffect(ambience) { ambience.run() }
    Box(
        modifier =
            modifier.onPreviewKeyEvent {
                ambience.touch()
                false
            },
    ) {
        val backdropStyle = preferences.appPreferences.interfacePreferences.backdropStyle
        Backdrop(
            drawerIsOpen = drawerState.isOpen,
            backdropStyle = backdropStyle,
            enableTopScrim = enableTopScrim,
            viewModel = viewModel,
            behindImage = {
                PageMist(navigationManager.backStack.lastOrNull(), ambience, viewModel)
            },
        )
        val navDrawerListState = rememberLazyListState()
        CompositionLocalProvider(LocalAmbience provides ambience) {
            NavDisplay(
                backStack = navigationManager.backStack,
                onBack = { navigationManager.goBack() },
                entryDecorators =
                    listOf(
                        rememberSaveableStateHolderNavEntryDecorator(),
                        rememberViewModelStoreNavEntryDecorator(),
                    ),
                entryProvider = { key ->
                    key as Destination
                    val contentKey = "${key}_${server?.id}_${user?.id}"
                    NavEntry(key, contentKey = contentKey) {
                        if (key.fullScreen) {
                            DestinationContent(
                                destination = key,
                                preferences = preferences,
                                onClearBackdrop = viewModel::clearBackdrop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else if (user != null && server != null) {
                            NavDrawer(
                                destination = key,
                                preferences = preferences,
                                user = user,
                                server = server,
                                drawerState = drawerState,
                                navDrawerListState = navDrawerListState,
                                onClearBackdrop = viewModel::clearBackdrop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            ErrorMessage("Trying to go to $key without a user logged in", null)
                        }
                    }
                },
            )
        }
    }
}

/**
 * Mist in the colours of the selected card, or of the big picture on pages with one, where there's less of it
 */
@Composable
private fun PageMist(
    destination: Destination?,
    ambience: Ambience,
    viewModel: ApplicationContentViewModel,
) {
    val look by viewModel.look.collectAsStateWithLifecycle()
    val backdrop by viewModel.backdropService.backdropFlow.collectAsStateWithLifecycle()
    // The next page picks its own
    LaunchedEffect(destination) { ambience.tint = null }
    val plain = MaterialTheme.colorScheme.primary.lit(MIST_LIGHT / 2, Color.Gray)
    val strength =
        when {
            destination.hidesMist -> 0f
            backdrop.imageUrl != null && destination !is Destination.Home -> look.mist / 100f * BESIDE_PICTURE
            else -> look.mist / 100f
        }
    val tint = ambience.tint
    Mist(
        strength = strength,
        speed = look.mistSpeed / 100f,
        colors =
            when {
                tint != null -> tint.lit(MIST_LIGHT, plain) to tint.lit(MIST_LIGHT / 2, plain)
                else -> backdrop.secondaryColor.mist(plain) to backdrop.primaryColor.mist(plain)
            },
        ambience = ambience,
    )
}

private fun Color.mist(default: Color): Color = if (isSpecified && alpha > 0f) lit(MIST_LIGHT, default) else default

/** These cover the whole screen with something else, so it would be a waste */
private val Destination?.hidesMist: Boolean
    get() =
        this is Destination.Playback ||
            this is Destination.PlaybackList ||
            this is Destination.Slideshow ||
            this is Destination.NowPlaying

private const val MIST_LIGHT = .16f
private const val BESIDE_PICTURE = .6f
