package org.jellyfin.androidtv.util.apiclient

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import org.jellyfin.androidtv.ui.itemhandling.BaseItemDtoBaseRowItem
import org.jellyfin.androidtv.util.ImageHelper
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ImageType
import org.jellyfin.sdk.model.api.MediaType
import java.util.UUID
import org.jellyfin.androidtv.constant.ImageType as RowImageType

class JellyfinImageTests : FunSpec({
	val series = UUID.randomUUID()

	fun item(type: BaseItemKind) = BaseItemDto(id = UUID.randomUUID(), type = type, mediaType = MediaType.VIDEO)
	val episode = item(BaseItemKind.EPISODE).copy(seriesId = series)
	val withSeriesArtwork = episode.copy(
		seriesPrimaryImageTag = "poster",
		seriesThumbImageTag = "thumb",
		parentBackdropItemId = series,
		parentBackdropImageTags = listOf("backdrop"),
	)

	fun card(item: BaseItemDto, preferParentThumb: Boolean = false) =
		BaseItemDtoBaseRowItem(item, preferParentThumb = preferParentThumb).getImage(RowImageType.POSTER)?.tag

	test("a card shows the image of the episode when it has one") {
		card(withSeriesArtwork.copy(imageTags = mapOf(ImageType.PRIMARY to "still"))) shouldBe "still"
	}

	test("a card shows artwork of the series when the episode has no image") {
		card(withSeriesArtwork) shouldBe "thumb"
		card(withSeriesArtwork, preferParentThumb = true) shouldBe "thumb"
		card(withSeriesArtwork.copy(seriesThumbImageTag = null)) shouldBe "backdrop"
		card(withSeriesArtwork.copy(seriesThumbImageTag = null), preferParentThumb = true) shouldBe "backdrop"
		card(episode.copy(seriesPrimaryImageTag = "poster")) shouldBe "poster"
	}

	test("a card has no image when nothing is available") {
		card(episode) shouldBe null
		card(item(BaseItemKind.FOLDER).copy(backdropImageTags = listOf("backdrop"))) shouldBe null
	}

	test("a movie without a poster shows its other artwork") {
		val movie = item(BaseItemKind.MOVIE).copy(backdropImageTags = listOf("backdrop"))
		card(movie) shouldBe "backdrop"
		card(movie.copy(imageTags = mapOf(ImageType.THUMB to "thumb"))) shouldBe "thumb"
		card(movie.copy(imageTags = mapOf(ImageType.PRIMARY to "poster"))) shouldBe "poster"
	}

	test("the space for the image fits the artwork that is shown") {
		val helper = ImageHelper(mockk())
		helper.getImageAspectRatio(withSeriesArtwork, false) shouldBe ImageHelper.ASPECT_RATIO_16_9
		helper.getImageAspectRatio(withSeriesArtwork.copy(seriesThumbImageTag = null), false) shouldBe ImageHelper.ASPECT_RATIO_16_9
		helper.getImageAspectRatio(episode.copy(seriesPrimaryImageTag = "poster"), false) shouldBe ImageHelper.ASPECT_RATIO_2_3
		helper.getImageAspectRatio(episode, false) shouldBe ImageHelper.ASPECT_RATIO_7_9
		helper.getImageAspectRatio(withSeriesArtwork.copy(primaryImageAspectRatio = 1.5), false) shouldBe 1.5
	}

	test("the series thumb uses its own blurhash") {
		withSeriesArtwork.copy(imageBlurHashes = mapOf(ImageType.THUMB to mapOf("thumb" to "hash"))).seriesThumbImage?.blurHash shouldBe "hash"
	}
})
