package org.jellyfin.androidtv.ui.playback

import org.jellyfin.sdk.model.api.MediaStream
import org.jellyfin.sdk.model.api.MediaStreamType

/**
 * The subtitles picked by the user, described in a way that can be found again in another episode where the stream indexes may differ.
 */
sealed interface SubtitleChoice {
	/** Find the subtitle stream index for this choice, `-1` for no subtitles or `null` when nothing in [streams] fits. */
	fun findIndex(streams: List<MediaStream>): Int?

	data object Off : SubtitleChoice {
		override fun findIndex(streams: List<MediaStream>) = -1
	}

	data class Track(
		val language: String?,
		val title: String?,
		val isForced: Boolean,
		val isHearingImpaired: Boolean,
	) : SubtitleChoice {
		override fun findIndex(streams: List<MediaStream>): Int? {
			val wantedLanguage = normalizeLanguage(language)

			return streams
				.filter { it.type == MediaStreamType.SUBTITLE && normalizeLanguage(it.language) == wantedLanguage }
				// A track without a language can only be recognized by its title
				.filter { wantedLanguage != null || (title != null && it.title == title) }
				// Forced tracks only contain a few lines, showing all lines instead is not what the user asked for
				.filter { !isForced || it.isForced || (title != null && it.title == title) }
				// The first of the best matches is used
				.maxByOrNull { stream ->
					var score = 0
					if (title != null && stream.title == title) score += 4
					if (stream.isForced == isForced) score += 2
					if (stream.isHearingImpaired == isHearingImpaired) score += 1
					score
				}
				?.index
		}
	}

	companion object {
		fun of(stream: MediaStream?) = when (stream) {
			null -> Off
			else -> Track(
				language = stream.language,
				title = stream.title?.takeIf { it.isNotBlank() },
				isForced = stream.isForced,
				isHearingImpaired = stream.isHearingImpaired,
			)
		}
	}
}
