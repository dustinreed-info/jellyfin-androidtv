package org.jellyfin.androidtv.ui.playback

import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.metadata.MetadataOutput
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.video.VideoRendererEventListener
import io.github.peerless2012.ass.media.render.AssRenderer
import org.jellyfin.androidtv.preference.SystemPreferences
import java.util.UUID
import kotlin.math.abs

/**
 * Shows subtitles later (positive) or earlier (negative) than the video. Changed from the main thread, read by the playback thread.
 */
class SubtitleDelay {
	companion object {
		const val MAX_MS = 60_000
	}

	@Volatile
	var milliseconds: Int = 0
		set(value) {
			field = value.coerceIn(-MAX_MS, MAX_MS)
		}

	/** The position in the subtitles that should be visible at [positionUs] of the video. */
	fun apply(positionUs: Long): Long = positionUs - milliseconds * 1000L
}

/**
 * Applies [delay] to all subtitle renderers created by [factory], for text, image and libass subtitles.
 */
@OptIn(UnstableApi::class)
class DelayedSubtitleRenderersFactory(
	private val factory: RenderersFactory,
	private val delay: SubtitleDelay,
) : RenderersFactory {
	override fun createRenderers(
		eventHandler: Handler,
		videoRendererEventListener: VideoRendererEventListener,
		audioRendererEventListener: AudioRendererEventListener,
		textRendererOutput: TextOutput,
		metadataRendererOutput: MetadataOutput,
	): Array<Renderer> = factory.createRenderers(
		eventHandler,
		videoRendererEventListener,
		audioRendererEventListener,
		textRendererOutput,
		metadataRendererOutput,
	).map { renderer ->
		// The libass renderer has no track type as it only forwards the position to libass
		if (renderer.trackType == C.TRACK_TYPE_TEXT || renderer is AssRenderer) DelayedRenderer(renderer, delay)
		else renderer
	}.toTypedArray()

	override fun createSecondaryRenderer(
		renderer: Renderer,
		eventHandler: Handler,
		videoRendererEventListener: VideoRendererEventListener,
		audioRendererEventListener: AudioRendererEventListener,
		textRendererOutput: TextOutput,
		metadataRendererOutput: MetadataOutput,
	): Renderer? = factory.createSecondaryRenderer(
		renderer,
		eventHandler,
		videoRendererEventListener,
		audioRendererEventListener,
		textRendererOutput,
		metadataRendererOutput,
	)

	private class DelayedRenderer(
		renderer: Renderer,
		private val delay: SubtitleDelay,
	) : ForwardingRenderer(renderer) {
		override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
			super.render(delay.apply(positionUs), elapsedRealtimeUs)
		}

		// The player only tells a TextRenderer when the video ends, so this one would keep the last frame on screen until all subtitles
		// are shown. The video is never waiting for subtitles that are ready.
		override fun isEnded() = super.isEnded() || super.isReady()
	}
}

/**
 * Remembers the subtitle delay of the most recently adjusted videos.
 */
class SubtitleDelayStore(
	private val systemPreferences: SystemPreferences,
) {
	companion object {
		const val MAX_ENTRIES = 200

		/** Set the delay for [id] in the [stored] value, most recent entry last. A delay of zero is not stored. */
		fun update(stored: String, id: String, milliseconds: Int): String = parse(stored)
			.apply {
				remove(id)
				if (milliseconds != 0) put(id, milliseconds)
			}
			.entries
			.toList()
			.takeLast(MAX_ENTRIES)
			.joinToString(",") { (key, value) -> "$key=$value" }

		fun find(stored: String, id: String): Int = parse(stored)[id] ?: 0

		private fun parse(stored: String) = LinkedHashMap<String, Int>().apply {
			for (entry in stored.split(',')) {
				val milliseconds = entry.substringAfter('=', "").toIntOrNull() ?: continue
				if (abs(milliseconds.toLong()) <= SubtitleDelay.MAX_MS) put(entry.substringBefore('='), milliseconds)
			}
		}
	}

	operator fun get(itemId: UUID): Int = find(systemPreferences[SystemPreferences.subtitleDelays], itemId.toString())

	operator fun set(itemId: UUID, milliseconds: Int) {
		systemPreferences[SystemPreferences.subtitleDelays] =
			update(systemPreferences[SystemPreferences.subtitleDelays], itemId.toString(), milliseconds)
	}
}
