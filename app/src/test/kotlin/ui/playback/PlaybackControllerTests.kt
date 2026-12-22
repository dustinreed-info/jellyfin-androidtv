package org.jellyfin.androidtv.ui.playback

import android.os.Handler
import androidx.lifecycle.Lifecycle
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.verify
import org.jellyfin.androidtv.data.compat.StreamInfo
import org.jellyfin.androidtv.data.compat.VideoOptions
import org.jellyfin.androidtv.data.model.DataRefreshService
import org.jellyfin.androidtv.preference.UserPreferences
import org.jellyfin.androidtv.preference.UserSettingPreferences
import org.jellyfin.androidtv.preference.constant.RefreshRateSwitchingBehavior
import org.jellyfin.androidtv.preference.constant.ZoomMode
import org.jellyfin.androidtv.ui.InteractionTrackerViewModel
import org.jellyfin.androidtv.ui.livetv.TvManager
import org.jellyfin.androidtv.util.Utils
import org.jellyfin.androidtv.util.apiclient.ReportingHelper
import org.jellyfin.androidtv.util.apiclient.Response
import org.jellyfin.androidtv.util.profile.createDeviceProfile
import org.jellyfin.preference.Preference
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.model.ServerVersion
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.MediaSourceInfo
import org.jellyfin.sdk.model.api.MediaStream
import org.jellyfin.sdk.model.api.MediaStreamType
import org.jellyfin.sdk.model.api.PlayMethod
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import java.util.UUID

class PlaybackControllerTests : FunSpec({
	class Fixture(itemType: BaseItemKind = BaseItemKind.MOVIE) {
		/** Callbacks posted with a delay, run manually. */
		val posted = mutableListOf<Runnable>()
		val requests = mutableListOf<VideoOptions>()
		val callback = slot<Response<StreamInfo>>()

		val manager = mockk<PlaybackManager> {
			every { getVideoStreamInfo(any(), any(), any(), capture(callback)) } answers {
				requests += secondArg<VideoOptions>()
				mockk()
			}
		}
		val player = mockk<VideoManager>(relaxed = true) {
			every { isInitialized } returns true
			every { isPlaying } returns true
			every { isSeekable } returns true
			every { duration } returns 1_000_000L
			every { currentPosition } returns 100_000L
			every { seekTo(any()) } answers { firstArg() }
		}
		val fragment = mockk<CustomPlaybackOverlayFragment>(relaxed = true) {
			every { lifecycle.currentState } returns Lifecycle.State.RESUMED
			}.also { it.leanbackOverlayFragment = mockk(relaxed = true) }

		val streams = listOf(
			stream(0, MediaStreamType.VIDEO, null),
			stream(1, MediaStreamType.AUDIO, "eng"),
			stream(2, MediaStreamType.AUDIO, "jpn"),
			stream(3, MediaStreamType.AUDIO, "jpn"),
		)
		val source = mockk<MediaSourceInfo>(relaxed = true) {
			every { id } returns "source"
			every { mediaStreams } returns streams
			every { defaultAudioStreamIndex } returns 1
			every { defaultSubtitleStreamIndex } returns null
			every { supportsTranscoding } returns true
		}
		val items = List(2) {
			mockk<BaseItemDto>(relaxed = true) {
				every { id } returns UUID.randomUUID()
				every { seriesId } returns null
				every { type } returns itemType
				every { mediaSources } returns listOf(source)
				every { mediaStreams } returns streams
				every { runTimeTicks } returns 10_000_000_000L
			}
		}

		val controller: PlaybackController

		init {
			mockkConstructor(Handler::class)
			every { anyConstructed<Handler>().postDelayed(any(), any()) } answers { posted.add(firstArg()) }
			every { anyConstructed<Handler>().post(any()) } answers { posted.add(firstArg()) }
			every { anyConstructed<Handler>().removeCallbacks(any()) } answers { posted.remove(firstArg()) }
			mockkStatic(Utils::class)
			every { Utils.showToast(any(), any<String>()) } returns Unit
			mockkStatic("org.jellyfin.androidtv.util.profile.DeviceProfileKt")
			every { createDeviceProfile(any(), any(), any<ServerVersion>()) } returns mockk()
			mockkStatic("org.jellyfin.androidtv.ui.playback.PlaybackControllerHelperKt")
			every { any<PlaybackController>().applyMediaSegments(any(), any()) } answers { thirdArg<() -> Unit>().invoke() }
			every { any<PlaybackController>().setSubtitleIndex(any(), any()) } returns Unit
			every { any<PlaybackController>().getLiveTvChannel(any(), any()) } returns Unit
			mockkStatic(TvManager::class)
			every { TvManager.setLastLiveTvChannel(any()) } returns Unit

			startKoin {
				modules(module {
					single { manager }
					single { VideoQueueManager() }
					single {
						mockk<UserPreferences> {
							every { get(any<Preference<Any>>()) } answers { firstArg<Preference<Any>>().defaultValue }
							every { get(UserPreferences.playerZoomMode) } returns ZoomMode.FIT
							every { get(UserPreferences.refreshRateSwitchingBehavior) } returns RefreshRateSwitchingBehavior.DISABLED
						}
					}
					single {
						mockk<UserSettingPreferences>(relaxed = true) {
							every { get(UserSettingPreferences.skipForwardLength) } returns 30_000
						}
					}
					single { mockk<SubtitleDelayStore>(relaxed = true) }
					single { mockk<ApiClient>(relaxed = true) }
					single { mockk<DataRefreshService>(relaxed = true) }
					single { mockk<ReportingHelper>(relaxed = true) }
					single { mockk<InteractionTrackerViewModel>(relaxed = true) }
					single { ServerVersion(10, 11, 0) }
				})
			}

			controller = PlaybackController(items, fragment)
			controller.init(player, fragment)
		}

		fun stream(index: Int, type: MediaStreamType, language: String?) = mockk<MediaStream>(relaxed = true) {
			every { this@mockk.index } returns index
			every { this@mockk.type } returns type
			every { this@mockk.language } returns language
		}

		fun respond(method: PlayMethod = PlayMethod.DIRECT_PLAY) = callback.captured.onResponse(StreamInfo().apply {
			mediaUrl = "http://localhost/video"
			mediaSource = source
			playMethod = method
		})

		/** Go through all steps until the video is playing. */
		fun start(position: Long = 0) {
			every { player.getExoPlayerTrack(any(), any()) } returns 1
			every { player.setExoPlayerTrack(any(), any(), any()) } returns true
			controller.play(position)
			respond()
			controller.onPrepared()
			controller.onProgress()
			controller.onProgress()
		}
	}

	afterTest {
		stopKoin()
		unmockkAll()
	}

	test("Playback starts at the requested position without seeking") {
		with(Fixture()) {
			every { player.currentPosition } returns 100_000L
			start(100_000L)

			verify { player.setMediaStreamInfo(any(), any(), 100_000L) }
			posted.toList().forEach { it.run() }
			verify(exactly = 0) { player.seekTo(any()) }
		}
	}

	test("Live TV does not start at the time since the start of the program") {
		with(Fixture(BaseItemKind.TV_CHANNEL)) {
			every { player.currentPosition } returns 0L
			start(100_000L)

			posted.toList().forEach { it.run() }
			verify { player.setMediaStreamInfo(any(), any(), 0L) }
			verify(exactly = 0) { player.seekTo(any()) }
		}
	}

	test("Playback seeks when the player ignored the start position") {
		with(Fixture()) {
			every { player.currentPosition } returns 0L
			start(100_000L)

			posted.toList().forEach { it.run() }
			verify { player.seekTo(100_000L) }
		}
	}

	test("The player closes when the stream can't be requested") {
		with(Fixture()) {
			controller.play(0)
			callback.captured.onError(Exception())

			verify { fragment.closePlayer() }
		}
	}

	test("The last retry does not copy the original streams") {
		with(Fixture()) {
			start()
			controller.onError()
			respond(PlayMethod.TRANSCODE)
			controller.onError()

			requests.map { it.enableDirectPlay } shouldBe listOf(true, false, false)
			requests.map { it.enableDirectStream } shouldBe listOf(true, true, false)
			requests.map { it.allowStreamCopy } shouldBe listOf(true, true, false)
		}
	}

	test("A waiting skip is not used for the next video") {
		with(Fixture()) {
			start()
			controller.fastForward()
			val skip = posted.last()
			controller.next()

			posted.contains(skip) shouldBe false
			respond()
			controller.onPrepared()
			controller.onProgress()
			controller.onProgress()
			skip.run()
			verify(exactly = 0) { player.seekTo(130_000L) }
			controller.currentPosition shouldBe 100_000L
		}
	}

	test("A skip still works while buffering") {
		with(Fixture()) {
			start()
			controller.fastForward()
			every { player.isPlaying } returns false
			posted.last().run()

			verify { player.seekTo(130_000L) }
		}
	}

	test("An audio track the player can't select is requested from the server once") {
		with(Fixture()) {
			every { player.getExoPlayerTrack(any(), any()) } returns -1
			every { player.setExoPlayerTrack(any(), any(), any()) } returns false
			controller.play(0)
			respond()
			controller.onPrepared()

			requests.size shouldBe 2
			requests.last().enableDirectPlay shouldBe false

			respond(PlayMethod.TRANSCODE)
			controller.onPrepared()
			requests.size shouldBe 2
		}
	}

	test("Playback continues when the audio track can't be selected or transcoded") {
		with(Fixture()) {
			every { source.supportsTranscoding } returns false
			every { player.getExoPlayerTrack(any(), any()) } returns -1
			every { player.setExoPlayerTrack(any(), any(), any()) } returns false
			controller.play(0)
			respond()
			controller.onPrepared()

			requests.size shouldBe 1
		}
	}

	test("The selected audio track is kept when the same video restarts") {
		with(Fixture()) {
			start()
			controller.switchAudioStream(3)
			controller.refreshStream()
			requests.last().audioStreamIndex shouldBe 3

			// Another film does not use the choice
			respond()
			controller.onPrepared()
			controller.next()
			requests.last().audioStreamIndex.shouldBeNull()
		}
	}

	test("Pausing or resuming twice does not toggle") {
		with(Fixture()) {
			start()
			controller.setPaused(true)
			controller.setPaused(true)
			controller.isPaused shouldBe true
			verify(exactly = 1) { player.pause() }

			clearMocks(player, answers = false)
			controller.setPaused(false)
			controller.setPaused(false)
			controller.isPaused shouldBe false
			verify(exactly = 0) { player.pause() }
		}
	}
})
