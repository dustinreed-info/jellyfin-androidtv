package org.jellyfin.androidtv.ui.playback

import androidx.media3.common.C
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RenderersFactory
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify

class SubtitleDelayTests : FunSpec({
	test("Only subtitle renderers are delayed") {
		val video = mockk<Renderer>(relaxed = true) { every { trackType } returns C.TRACK_TYPE_VIDEO }
		val text = mockk<Renderer>(relaxed = true) { every { trackType } returns C.TRACK_TYPE_TEXT }
		val factory = mockk<RenderersFactory> {
			every { createRenderers(any(), any(), any(), any(), any()) } returns arrayOf(video, text)
		}
		val delay = SubtitleDelay()

		val renderers = DelayedSubtitleRenderersFactory(factory, delay)
			.createRenderers(mockk(), mockk(), mockk(), mockk(), mockk())

		renderers[0] shouldBeSameInstanceAs video

		renderers[1].render(10_000_000L, 1L)
		verify { text.render(10_000_000L, 1L) }

		// Later subtitles are the ones that belong to an earlier position
		delay.milliseconds = 500
		renderers[1].render(10_000_000L, 2L)
		verify { text.render(9_500_000L, 2L) }

		delay.milliseconds = -500
		renderers[1].render(10_000_000L, 3L)
		verify { text.render(10_500_000L, 3L) }
	}

	test("Subtitles after the end don't keep the video from ending") {
		val text = mockk<Renderer>(relaxed = true) {
			every { trackType } returns C.TRACK_TYPE_TEXT
			every { isEnded } returns false
			every { isReady } returns true
		}
		val factory = mockk<RenderersFactory> {
			every { createRenderers(any(), any(), any(), any(), any()) } returns arrayOf(text)
		}
		val renderer = DelayedSubtitleRenderersFactory(factory, SubtitleDelay())
			.createRenderers(mockk(), mockk(), mockk(), mockk(), mockk())
			.single()

		renderer.isEnded shouldBe true

		// Subtitles that are still loading
		every { text.isReady } returns false
		renderer.isEnded shouldBe false
	}

	test("The delay is limited") {
		val delay = SubtitleDelay()
		delay.milliseconds = Int.MAX_VALUE
		delay.milliseconds shouldBe SubtitleDelay.MAX_MS
	}

	test("Delays are stored per video") {
		var stored = SubtitleDelayStore.update("", "a", 300)
		stored = SubtitleDelayStore.update(stored, "b", -1200)
		SubtitleDelayStore.find(stored, "a") shouldBe 300
		SubtitleDelayStore.find(stored, "b") shouldBe -1200
		SubtitleDelayStore.find(stored, "c") shouldBe 0

		stored = SubtitleDelayStore.update(stored, "a", 0)
		stored shouldBe "b=-1200"
	}

	test("The oldest delays are dropped") {
		val stored = (0..SubtitleDelayStore.MAX_ENTRIES).fold("") { value, id -> SubtitleDelayStore.update(value, "id$id", 100) }
		SubtitleDelayStore.find(stored, "id0") shouldBe 0
		SubtitleDelayStore.find(stored, "id1") shouldBe 100
		SubtitleDelayStore.find(stored, "id${SubtitleDelayStore.MAX_ENTRIES}") shouldBe 100
	}

	test("Invalid stored values are ignored") {
		SubtitleDelayStore.find("a,b=x,=,c=99999999999,d=100", "d") shouldBe 100
		SubtitleDelayStore.find("a,b=x", "b") shouldBe 0
	}
})
