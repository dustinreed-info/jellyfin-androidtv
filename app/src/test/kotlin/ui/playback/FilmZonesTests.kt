package org.jellyfin.androidtv.ui.playback

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.ints.shouldBeInRange
import io.kotest.matchers.shouldBe

class FilmZonesTests : FunSpec({
	fun FilmZones.picture(luma: (row: Int, x: Int) -> Int, u: Int = 128, v: Int = 128) = ByteArray(byteCount()) { i ->
		val row = i / rowLength()
		val x = i % rowLength()
		(if (row < offsets.size / 2) luma(row, x) else if (x % 2 == 0) u else v).toByte()
	}

	fun FilmZones.colors(rows: ByteArray, film: FilmZones.Colors = FilmZones.Colors.PQ) = IntArray(FilmZones.COUNT).also { reduce(rows, film, it) }

	test("A 4K picture has 960 byte rows and chroma after 576 rows") {
		val zones = FilmZones(3840, 2160)
		zones.rowLength() shouldBe 960
		zones.offsets.first() shouldBe 3 * 960
		zones.offsets[72] shouldBe (576 + 1) * 960
		(zones.offsets.last() + zones.rowLength() <= 1024 * 576 * 3 / 2) shouldBe true
	}

	test("Slightly smaller films keep the aligned layout") {
		val zones = FilmZones(3832, 2068)
		zones.rowLength() shouldBe 960
		zones.offsets[72] shouldBe (576 + 517 / 144 / 2) * 960
	}

	test("HD films use the same layout with rows of 512 bytes") {
		val zones = FilmZones(1920, 1080)
		zones.rowLength() shouldBe 512
		zones.offsets[72] shouldBe 320 * 512
		FilmZones(1280, 720).offsets[72] shouldBe 192 * 320
		FilmZones(1920, 800).offsets[72] shouldBe 256 * 512
	}

	test("Very small pictures are left alone") {
		FilmZones.fits(512, 288) shouldBe true
		FilmZones.fits(480, 360) shouldBe false
		FilmZones.fits(640, 272) shouldBe false
	}

	test("Ordinary video keeps its values") {
		val zones = FilmZones(1920, 1080)
		zones.colors(zones.picture({ _, _ -> 235 }), FilmZones.Colors.BT709)[0] shouldBe 0xffffff
		zones.colors(zones.picture({ _, _ -> 126 }), FilmZones.Colors.BT709)[0] shouldBe 0x808080
		// Pure red, ITU-R BT.709 and BT.601
		zones.colors(zones.picture({ _, _ -> 63 }, u = 102, v = 240), FilmZones.Colors.BT709)[0] shouldBe 0xff0100
		val red = zones.colors(zones.picture({ _, _ -> 81 }, u = 90, v = 240), FilmZones.Colors.BT601)[0]
		(red shr 16) shouldBeInRange 252..255
		(red and 0xffff) shouldBe 0
	}

	test("Black stays black and white stays neutral") {
		val zones = FilmZones(3840, 2160)
		zones.colors(zones.picture({ _, _ -> 16 })).all { it == 0 } shouldBe true
		// 143 is about 203 nits, ordinary white in HDR films
		val white = zones.colors(zones.picture({ _, _ -> 143 }))[0]
		(white and 255) shouldBeInRange 180..200
		(white shr 16 and 255) - (white and 255) shouldBeInRange -1..1
		(white shr 8 and 255) - (white and 255) shouldBeInRange -1..1
	}

	test("Colors keep their place and their hue") {
		val zones = FilmZones(3840, 2160)
		val corner = zones.colors(zones.picture({ row, x -> if (row < 4 && x < 30) 143 else 16 }))
		(corner[0] and 255) shouldBeInRange 180..200
		corner[1] shouldBe 0
		corner[FilmZones.WIDTH] shouldBe 0
		val red = zones.colors(zones.picture({ _, _ -> 90 }, u = 110, v = 180))[0]
		((red shr 16) > 2 * (red shr 8 and 255)) shouldBe true
		((red shr 16) > 2 * (red and 255)) shouldBe true
	}
})
