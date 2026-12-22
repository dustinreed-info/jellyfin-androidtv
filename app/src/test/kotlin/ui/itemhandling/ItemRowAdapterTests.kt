package org.jellyfin.androidtv.ui.itemhandling

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class ItemRowAdapterTests : FunSpec({
	fun merge(current: List<String>, loaded: List<String>, offset: Int, total: Int) =
		mergeItems(current, loaded, offset, total) { it.lowercase() }

	test("mergeItems adds pages") {
		merge(emptyList(), listOf("a", "b"), 0, 4) shouldBe listOf("a", "b")
		merge(listOf("a", "b"), listOf("c", "d"), 2, 4) shouldBe listOf("a", "b", "c", "d")
	}

	test("mergeItems keeps the next pages when refreshing the first one") {
		merge(listOf("a", "b", "c", "d"), listOf("A", "B"), 0, 4) shouldBe listOf("A", "B", "c", "d")
	}

	test("mergeItems does not duplicate items that moved to an earlier page") {
		merge(listOf("a", "b", "c", "d"), listOf("b", "c"), 0, 3) shouldBe listOf("b", "c", "d")
	}

	test("mergeItems removes items when the list got shorter") {
		merge(listOf("a", "b", "c", "d"), listOf("a", "b"), 0, 3) shouldBe listOf("a", "b", "c")
		merge(listOf("a", "b", "c", "d"), listOf("a"), 0, 1) shouldBe listOf("a")
		merge(listOf("a", "b"), emptyList(), 0, 0) shouldBe emptyList()
	}

	test("mergeItems does not keep items when the total is unknown") {
		merge(listOf("a", "b", "c"), listOf("x"), 0, 0) shouldBe listOf("x")
	}

	test("mergeItems works when items were removed after loading") {
		merge(listOf("a"), listOf("c", "d"), 2, 4) shouldBe listOf("a", "c", "d")
	}

	test("mergeItems keeps items without a key") {
		mergeItems(listOf("a", "b", "c"), listOf("x"), 0, 3) { null } shouldBe listOf("x", "b", "c")
	}

	test("findInsertIndex restores the original order") {
		val order = listOf("a", "b", "c", "d")

		findInsertIndex(listOf("a", "c", "d"), order, "b") shouldBe 1
		findInsertIndex(listOf("b", "c", "d"), order, "a") shouldBe 0
		findInsertIndex(listOf("a", "b", "c"), order, "d") shouldBe 3
		findInsertIndex(listOf("a", "d"), order, "c") shouldBe 1
		findInsertIndex(emptyList(), order, "b") shouldBe 0
	}

	test("findInsertIndex ignores rows that are not in the order") {
		val order = listOf("a", "b", "c")

		// Rows like "now playing" are added at the start
		findInsertIndex(listOf("playing", "b"), order, "a") shouldBe 1
		findInsertIndex(listOf("playing", "a", "c"), order, "b") shouldBe 2
		findInsertIndex(listOf("empty"), order, "a") shouldBe 1
	}
})
