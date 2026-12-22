package org.jellyfin.androidtv.ui.playback.overlay

import android.content.Context
import android.graphics.Bitmap
import androidx.core.content.ContextCompat
import androidx.leanback.widget.PlaybackSeekDataProvider
import coil3.ImageLoader
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.bitmapConfig
import coil3.request.maxBitmapSize
import coil3.size.Dimension
import coil3.size.Size
import coil3.toBitmap
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jellyfin.androidtv.R
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.trickplayApi
import org.jellyfin.sdk.api.client.util.AuthorizationHeaderBuilder
import org.jellyfin.sdk.model.serializer.toUUIDOrNull

class CustomSeekProvider(
	private val videoPlayerAdapter: VideoPlayerAdapter,
	private val imageLoader: ImageLoader,
	private val api: ApiClient,
	private val context: Context,
	private val forwardTime: Long
) : PlaybackSeekDataProvider() {
	private companion object {
		// Thumbnails around the edge of a sheet use two of them
		const val MAX_SHEETS = 2
	}

	private val scope by lazy { MainScope() }
	private val imageRequests = mutableMapOf<Int, Job>()

	// The server combines a lot of thumbnails in a single image. Decoding it takes long, so keep the most recently used ones
	private val sheets = LinkedHashMap<String, Deferred<Bitmap?>>(MAX_SHEETS, 0.75f, true)
	private var currentSeekPositions = LongArray(0)

	private var cachedPlaceholderThumbnail: Bitmap? = null

	override fun getSeekPositions(): LongArray {
		if (!videoPlayerAdapter.canSeek()) return LongArray(0)

		val currentSeekPosition = videoPlayerAdapter.currentPosition
		val videoEndPosition = videoPlayerAdapter.duration

		val firstSeekPosition = currentSeekPosition % forwardTime
		val lastSeekPosition = videoEndPosition - ((videoEndPosition - currentSeekPosition) % forwardTime)
		val seekPositionCount = ((lastSeekPosition - firstSeekPosition) / forwardTime).toInt() + 1

		val seekPositions = ArrayList<Long>(seekPositionCount + 2) // intermediate seek positions + beginning + end position
		seekPositions.add(0L)
		// Omit the first seek position if it represents the beginning of the video
		if (firstSeekPosition != 0L) {
			seekPositions.add(firstSeekPosition)
		}
		// Add all available seek positions but the last one
		for (i in 1..<seekPositionCount - 1) {
			seekPositions.add(firstSeekPosition + (i * forwardTime))
		}
		// Omit the last seek position if it represents the end of the video
		if (lastSeekPosition != videoEndPosition) {
			seekPositions.add(lastSeekPosition)
		}
		// Omit the video end seek position if it represents the beginning of the video
		if (videoEndPosition != 0L) {
			seekPositions.add(videoEndPosition)
		}

		currentSeekPositions = seekPositions.toLongArray()
		return currentSeekPositions
	}

	override fun getThumbnail(index: Int, callback: ResultCallback) {
		if (index >= currentSeekPositions.size) return

		imageRequests.remove(index)?.cancel()

		val item = videoPlayerAdapter.currentlyPlayingItem
		val mediaSource = videoPlayerAdapter.currentMediaSource
		val mediaSourceId = mediaSource?.id?.toUUIDOrNull()
		if (item == null || mediaSource == null || mediaSourceId == null) return

		val trickPlayResolutions = item.trickplay?.get(mediaSource.id)
		val trickPlayInfo = trickPlayResolutions?.values?.firstOrNull() ?: return

		val currentTimeMs = currentSeekPositions[index]
		val currentTile = currentTimeMs.floorDiv(trickPlayInfo.interval).toInt()

		val tileSize = trickPlayInfo.tileWidth * trickPlayInfo.tileHeight
		val tileOffset = currentTile % tileSize
		val tileIndex = currentTile / tileSize

		val tileOffsetX = tileOffset % trickPlayInfo.tileWidth
		val tileOffsetY = tileOffset / trickPlayInfo.tileWidth
		val offsetX = tileOffsetX * trickPlayInfo.width
		val offsetY = tileOffsetY * trickPlayInfo.height

		val url = api.trickplayApi.getTrickplayTileImageUrl(
			itemId = item.id,
			width = trickPlayInfo.width,
			index = tileIndex,
			mediaSourceId = mediaSourceId,
		)

		val placeholderThumbnail = getPlaceholderThumbnail(trickPlayInfo.width, trickPlayInfo.height)

		imageRequests[index] = scope.launch {
			callback.onThumbnailLoaded(placeholderThumbnail, index)

			val sheet = getSheet(url) ?: return@launch
			// The last sheet can be smaller
			if (offsetX + trickPlayInfo.width > sheet.width || offsetY + trickPlayInfo.height > sheet.height) return@launch

			val thumbnail = withContext(Dispatchers.Default) {
				Bitmap.createBitmap(sheet, offsetX, offsetY, trickPlayInfo.width, trickPlayInfo.height)
			}
			callback.onThumbnailLoaded(thumbnail, index)
		}
	}

	private suspend fun getSheet(url: String): Bitmap? {
		val sheet = sheets.getOrPut(url) { scope.async { loadSheet(url) } }
		while (sheets.size > MAX_SHEETS) sheets.remove(sheets.keys.first())

		val bitmap = sheet.await()
		// Try again for the next thumbnail
		if (bitmap == null) sheets.remove(url, sheet)
		return bitmap
	}

	private suspend fun loadSheet(url: String): Bitmap? = imageLoader.execute(ImageRequest.Builder(context).apply {
		data(url)
		size(Size.ORIGINAL)
		maxBitmapSize(Size(Dimension.Undefined, Dimension.Undefined))
		// Uses half the memory and has no visible difference for small thumbnails
		bitmapConfig(Bitmap.Config.RGB_565)
		// Sheets are too large to keep in the shared cache
		memoryCachePolicy(CachePolicy.DISABLED)
		httpHeaders(NetworkHeaders.Builder().apply {
			set(
				key = "Authorization",
				value = AuthorizationHeaderBuilder.buildHeader(
					api.clientInfo.name,
					api.clientInfo.version,
					api.deviceInfo.id,
					api.deviceInfo.name,
					api.accessToken
				)
			)
		}.build())
	}.build()).image?.toBitmap()

	override fun reset() {
		scope.coroutineContext.cancelChildren()
		imageRequests.clear()
		sheets.clear()

		currentSeekPositions = LongArray(0)
	}

	fun getPlaceholderThumbnail(width: Int, height: Int): Bitmap {
		if (cachedPlaceholderThumbnail?.width == width && cachedPlaceholderThumbnail?.height == height) {
			return cachedPlaceholderThumbnail!!
		}

		val color = ContextCompat.getColor(context, R.color.black_transparent_light)
		val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
		result.eraseColor(color)
		cachedPlaceholderThumbnail = result
		return result
	}
}
