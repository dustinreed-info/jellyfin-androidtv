package org.jellyfin.androidtv.data.service

import android.content.Context
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import coil3.ImageLoader
import coil3.request.ImageRequest
import coil3.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jellyfin.androidtv.auth.model.Server
import org.jellyfin.androidtv.preference.UserPreferences
import org.jellyfin.androidtv.preference.constant.BackdropBehavior
import org.jellyfin.androidtv.util.apiclient.getUrl
import org.jellyfin.androidtv.util.apiclient.itemBackdropImages
import org.jellyfin.androidtv.util.apiclient.parentBackdropImages
import org.jellyfin.sdk.Jellyfin
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.imageApi
import org.jellyfin.sdk.model.api.BaseItemDto
import java.time.Instant
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class BackgroundService(
	private val context: Context,
	private val jellyfin: Jellyfin,
	private val api: ApiClient,
	private val userPreferences: UserPreferences,
	private val imageLoader: ImageLoader,
) {
	companion object {
		val SLIDESHOW_DURATION = 30.seconds
		val TRANSITION_DURATION = 800.milliseconds

		// Time to wait before loading, so scrolling through items doesn't load the backdrop of all of them
		val LOAD_DELAY = 250.milliseconds
	}

	// Async
	private val scope = MainScope()
	private var backgroundJob: Job? = null
	private var lastUpdate = 0L

	// Current background data
	private var _backdropUrls = emptyList<String>()
	private var _currentBackground = MutableStateFlow<ImageBitmap?>(null)
	private var _blurBackground = MutableStateFlow(false)
	private var _enabled = MutableStateFlow(true)
	val currentBackground get() = _currentBackground.asStateFlow()
	val blurBackground get() = _blurBackground.asStateFlow()
	val enabled get() = _enabled.asStateFlow()

	/**
	 * Use all available backdrops from [baseItem] as background.
	 */
	fun setBackground(baseItem: BaseItemDto?) {
		val backdropBehavior = userPreferences[UserPreferences.backdropBehavior]

		// Check if item is set and backgrounds are enabled
		if (baseItem == null || backdropBehavior == BackdropBehavior.DISABLED)
			return clearBackgrounds()

		// Enable blur for backdrops
		_blurBackground.value = backdropBehavior == BackdropBehavior.BACKDROP_WITH_BLUR

		// Get all backdrop urls, there is no use in loading more pixels than the screen has
		val screenWidth = context.resources.displayMetrics.run { maxOf(widthPixels, heightPixels) }
		val backdropUrls = (baseItem.itemBackdropImages + baseItem.parentBackdropImages)
			.map { it.getUrl(api, maxWidth = screenWidth) }
			.distinct()

		loadBackgrounds(backdropUrls)
	}

	/**
	 * Use splashscreen from [server] as background.
	 */
	fun setBackground(server: Server) {
		// Check if item is set and backgrounds are enabled
		if (userPreferences[UserPreferences.backdropBehavior] == BackdropBehavior.DISABLED)
			return clearBackgrounds()

		// Check if splashscreen is enabled in (cached) branding options
		if (!server.splashscreenEnabled)
			return clearBackgrounds()

		// Disable blur on splashscreen
		_blurBackground.value = false

		// Manually grab the backdrop URL
		val api = jellyfin.createApi(baseUrl = server.address)
		val splashscreenUrl = api.imageApi.getSplashscreenUrl()

		loadBackgrounds(listOf(splashscreenUrl))
	}

	private fun loadBackgrounds(backdropUrls: List<String>) {
		// Re-enable backgrounds if disabled
		_enabled.value = true

		// Keep the current background when it doesn't change, like for episodes of the same series
		if (backdropUrls == _backdropUrls) return
		_backdropUrls = backdropUrls

		backgroundJob?.cancel()
		backgroundJob = scope.launch {
			if (backdropUrls.isNotEmpty()) {
				delay(LOAD_DELAY)
				showBackgrounds(backdropUrls)
			} else {
				showBackground(null)
			}
		}
	}

	/**
	 * Show all [backdropUrls] after each other. Images are loaded when needed as they use a lot of memory.
	 */
	private suspend fun showBackgrounds(backdropUrls: List<String>) {
		val remainingUrls = backdropUrls.toMutableList()
		var index = 0

		while (remainingUrls.isNotEmpty()) {
			val background = loadBackground(remainingUrls[index])

			if (background != null) {
				showBackground(background)
				if (remainingUrls.size == 1) return

				index++
				delay(SLIDESHOW_DURATION)
				_enabled.first { enabled -> enabled }
			} else {
				remainingUrls.removeAt(index)
			}

			if (index >= remainingUrls.size) index = 0
		}

		// None of the images could be loaded, allow trying again
		_backdropUrls = emptyList()
		showBackground(null)
	}

	private suspend fun loadBackground(url: String): ImageBitmap? = withContext(Dispatchers.IO) {
		imageLoader.execute(
			request = ImageRequest.Builder(context).data(url).build()
		).image?.toBitmap()?.asImageBitmap()
	}

	private suspend fun showBackground(background: ImageBitmap?) {
		// Wait for the previous transition to finish
		val transitionEnd = lastUpdate + TRANSITION_DURATION.inWholeMilliseconds
		delay(transitionEnd - Instant.now().toEpochMilli())

		lastUpdate = Instant.now().toEpochMilli()
		_currentBackground.value = background
	}

	fun clearBackgrounds() = loadBackgrounds(emptyList())

	/**
	 * Disable the showing of backgrounds until any function manipulating the backgrounds is called.
	 */
	fun disable() {
		_enabled.value = false
	}
}
