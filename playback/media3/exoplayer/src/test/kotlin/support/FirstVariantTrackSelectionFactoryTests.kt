package org.jellyfin.playback.media3.exoplayer.support

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.TrackGroup
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot

class FirstVariantTrackSelectionFactoryTests : FunSpec({
	test("Only the first variant of a bitrate is kept") {
		firstTrackPerBitrate(intArrayOf(2, 0, 1)) { 80_000_000 } shouldBe intArrayOf(0)
	}

	test("Variants with different bitrates can still adapt") {
		val bitrates = listOf(8_000_000, 4_000_000, 8_000_000, 2_000_000)
		firstTrackPerBitrate(intArrayOf(3, 2, 1, 0), bitrates::get) shouldBe intArrayOf(3, 1, 0)
	}

	test("Variants without a known bitrate are kept") {
		firstTrackPerBitrate(intArrayOf(0, 1, 2)) { Format.NO_VALUE } shouldBe intArrayOf(0, 1, 2)
	}

	test("The factory passes the original stream on without its SDR transcodes") {
		// All variants of an HDR stream declare the same bitrate
		val variant = Format.Builder().setAverageBitrate(80_000_000).build()
		val group = mockk<TrackGroup> { every { getFormat(any()) } returns variant }
		val passed = slot<Array<ExoTrackSelection.Definition?>>()
		val factory = mockk<ExoTrackSelection.Factory> {
			every { createTrackSelections(capture(passed), any(), any(), any()) } returns emptyArray()
		}

		FirstVariantTrackSelectionFactory(factory).createTrackSelections(
			arrayOf(ExoTrackSelection.Definition(group, intArrayOf(0, 1, 2), C.TRACK_TYPE_VIDEO), null),
			mockk(), mockk(), mockk(),
		)

		passed.captured[0]!!.tracks shouldBe intArrayOf(0)
		passed.captured[0]!!.type shouldBe C.TRACK_TYPE_VIDEO
		passed.captured[1] shouldBe null
	}
})
