package org.jellyfin.androidtv.ui.playback

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.MediaStream
import org.jellyfin.sdk.model.api.MediaStreamType
import java.util.UUID

class SubtitleChoiceTests : FunSpec({
	fun stream(
		index: Int,
		language: String?,
		title: String? = null,
		forced: Boolean = false,
		hearingImpaired: Boolean = false,
		type: MediaStreamType = MediaStreamType.SUBTITLE,
	) = mockk<MediaStream> {
		every { this@mockk.index } returns index
		every { this@mockk.language } returns language
		every { this@mockk.title } returns title
		every { this@mockk.isForced } returns forced
		every { this@mockk.isHearingImpaired } returns hearingImpaired
		every { this@mockk.type } returns type
	}

	fun item(id: UUID = UUID.randomUUID(), seriesId: UUID? = null) = mockk<BaseItemDto> {
		every { this@mockk.id } returns id
		every { this@mockk.seriesId } returns seriesId
	}

	test("The language is found at another index") {
		val choice = SubtitleChoice.of(stream(2, "eng"))
		val streams = listOf(
			stream(1, "eng", type = MediaStreamType.AUDIO),
			stream(2, "ita"),
			stream(3, "eng"),
		)

		choice.findIndex(streams) shouldBe 3
	}

	test("Full, forced and SDH tracks of the same language are told apart") {
		val streams = listOf(
			stream(2, "eng", forced = true),
			stream(3, "eng", hearingImpaired = true),
			stream(4, "eng"),
		)

		SubtitleChoice.of(stream(9, "eng")).findIndex(streams) shouldBe 4
		SubtitleChoice.of(stream(9, "eng", forced = true)).findIndex(streams) shouldBe 2
		SubtitleChoice.of(stream(9, "eng", hearingImpaired = true)).findIndex(streams) shouldBe 3
	}

	test("The title decides between tracks with the same flags") {
		val streams = listOf(stream(2, "eng", title = "Signs"), stream(3, "eng", title = "Dialogue"))

		SubtitleChoice.of(stream(9, "eng", title = "Dialogue")).findIndex(streams) shouldBe 3
		SubtitleChoice.of(stream(9, "eng", title = "Other")).findIndex(streams) shouldBe 2
	}

	test("A forced choice never turns on full subtitles") {
		SubtitleChoice.of(stream(9, "eng", forced = true)).findIndex(listOf(stream(2, "eng"))).shouldBeNull()
	}

	test("Nothing is found without a matching language") {
		SubtitleChoice.of(stream(9, "eng")).findIndex(listOf(stream(2, "ita"), stream(3, null))).shouldBeNull()
		SubtitleChoice.of(stream(9, null)).findIndex(listOf(stream(2, null))).shouldBeNull()
		SubtitleChoice.of(stream(9, null, title = "Full")).findIndex(listOf(stream(2, null), stream(3, null, "Full"))) shouldBe 3
	}

	test("The choice is kept for the series and not used for anything else") {
		val seriesId = UUID.randomUUID()
		val manager = VideoQueueManager()
		val streams = listOf(stream(2, "eng"))

		manager.findSubtitleIndex(item(seriesId = seriesId), streams).shouldBeNull()

		manager.setSubtitleChoice(item(seriesId = seriesId), null)
		manager.findSubtitleIndex(item(seriesId = seriesId), streams) shouldBe -1
		manager.findSubtitleIndex(item(seriesId = UUID.randomUUID()), streams).shouldBeNull()
		manager.findSubtitleIndex(item(), streams).shouldBeNull()

		manager.setSubtitleChoice(item(seriesId = seriesId), stream(5, "eng"))
		manager.findSubtitleIndex(item(seriesId = seriesId), streams) shouldBe 2
		manager.findSubtitleIndex(item(seriesId = seriesId), null).shouldBeNull()
	}

	test("The audio language is kept for the series and not used for anything else") {
		val seriesId = UUID.randomUUID()
		val manager = VideoQueueManager()

		manager.setAudioLanguage(item(seriesId = seriesId), "jpn")
		manager.getAudioLanguage(item(seriesId = seriesId)) shouldBe "jpn"
		manager.getAudioLanguage(item()).shouldBeNull()
	}
})
