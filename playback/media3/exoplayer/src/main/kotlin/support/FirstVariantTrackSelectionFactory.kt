package org.jellyfin.playback.media3.exoplayer.support

import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.BandwidthMeter

/**
 * Never adapts between variants that have the same bitrate, only the first listed one is used.
 *
 * For HDR video the server lists the original stream first, followed by SDR transcodes that all declare the bitrate of the original. Their
 * segments start at different times, so a switch between them leaves gaps that stall playback, and the server has to transcode the video.
 */
@OptIn(UnstableApi::class)
class FirstVariantTrackSelectionFactory(
	private val factory: ExoTrackSelection.Factory = AdaptiveTrackSelection.Factory(),
) : ExoTrackSelection.Factory {
	override fun createTrackSelections(
		definitions: Array<out ExoTrackSelection.Definition?>,
		bandwidthMeter: BandwidthMeter,
		mediaPeriodId: MediaSource.MediaPeriodId,
		timeline: Timeline,
	): Array<out ExoTrackSelection?> = factory.createTrackSelections(
		definitions.map { definition ->
			if (definition == null) return@map null

			val tracks = firstTrackPerBitrate(definition.tracks) { definition.group.getFormat(it).bitrate }
			if (tracks.size == definition.tracks.size) definition
			else ExoTrackSelection.Definition(definition.group, tracks, definition.type)
		}.toTypedArray(),
		bandwidthMeter,
		mediaPeriodId,
		timeline,
	)
}

/**
 * Keep the lowest track index of each bitrate in the original order. Tracks without a known bitrate are always kept.
 */
fun firstTrackPerBitrate(tracks: IntArray, bitrate: (track: Int) -> Int): IntArray {
	val first = tracks.sorted().distinctBy(bitrate).toSet()
	return tracks.filter { it in first || bitrate(it) == Format.NO_VALUE }.toIntArray()
}
