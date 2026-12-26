package com.example

import com.example.domain.QuickCommentsDefaults
import org.junit.Assert.assertEquals
import org.junit.Test

class QuickCommentsTest {

    @Test
    fun `default quick comments include all five requested Persian phrases`() {
        assertEquals(
            listOf(
                "سلام استاد وقتتون بخیر",
                "خسته نباشید استاد",
                "ممنون استاد",
                "صدا و تصویر واضح است",
                "صدا قطع و وصل می‌شود"
            ),
            QuickCommentsDefaults.DEFAULT_COMMENTS
        )
    }

    @Test
    fun `encode and decode round-trip trims blanks and sanitizes separators`() {
        val custom = listOf("  سلام استاد  ", "", "بله\nواضح است", "سپاس\u001Fاستاد")
        val encoded = QuickCommentsDefaults.encode(custom)
        val decoded = QuickCommentsDefaults.decode(encoded)
        assertEquals(listOf("سلام استاد", "بله واضح است", "سپاس استاد"), decoded)
    }

    @Test
    fun `decode returns defaults when null or completely empty`() {
        assertEquals(QuickCommentsDefaults.DEFAULT_COMMENTS, QuickCommentsDefaults.decode(null))
        assertEquals(QuickCommentsDefaults.DEFAULT_COMMENTS, QuickCommentsDefaults.decode("   "))
    }
}
