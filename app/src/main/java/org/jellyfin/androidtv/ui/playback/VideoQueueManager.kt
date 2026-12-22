package org.jellyfin.androidtv.ui.playback

import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.MediaStream
import java.util.UUID

class VideoQueueManager {
	private var _currentVideoQueue: List<BaseItemDto> = emptyList()
	private var _currentMediaPosition = -1

	// Choices are only valid for the series or video they were made for
	private var audioLanguage: Pair<UUID, String>? = null
	private var subtitleChoice: Pair<UUID, SubtitleChoice>? = null

	private val BaseItemDto.choiceScope get() = seriesId ?: id

	fun setCurrentVideoQueue(items: List<BaseItemDto>?) {
		if (items.isNullOrEmpty()) return clearVideoQueue()

		_currentVideoQueue = items.toMutableList()
		_currentMediaPosition = 0
	}

	fun getCurrentVideoQueue(): List<BaseItemDto> = _currentVideoQueue

	fun setCurrentMediaPosition(currentMediaPosition: Int) {
		if (currentMediaPosition !in 0.._currentVideoQueue.size) return

		_currentMediaPosition = currentMediaPosition
	}

	fun getCurrentMediaPosition() = _currentMediaPosition

	fun getAudioLanguage(item: BaseItemDto): String? =
		audioLanguage?.takeIf { (scope) -> scope == item.choiceScope }?.second

	fun setAudioLanguage(item: BaseItemDto, language: String) {
		audioLanguage = item.choiceScope to language
	}

	/**
	 * Remember the subtitles picked by the user for [item] and other episodes of its series. Use `null` when subtitles were turned off.
	 */
	fun setSubtitleChoice(item: BaseItemDto, stream: MediaStream?) {
		subtitleChoice = item.choiceScope to SubtitleChoice.of(stream)
	}

	/**
	 * Find the stream index in [streams] for the subtitles the user picked before. Returns `-1` when subtitles were turned off or `null` if
	 * the server default should be used.
	 */
	fun findSubtitleIndex(item: BaseItemDto, streams: List<MediaStream>?): Int? =
		subtitleChoice?.takeIf { (scope) -> scope == item.choiceScope }?.second?.findIndex(streams ?: return null)

	fun clearVideoQueue() {
		_currentVideoQueue = emptyList()
		_currentMediaPosition = -1
		audioLanguage = null
		subtitleChoice = null
	}
}
