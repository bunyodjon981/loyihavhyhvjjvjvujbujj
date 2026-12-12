package com.example

import com.example.data.remote.InstagramUrlParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExampleUnitTest {

    @Test
    fun `extractUsername parses plain username and @username`() {
        assertEquals("cristiano", InstagramUrlParser.extractUsername("cristiano"))
        assertEquals("cristiano", InstagramUrlParser.extractUsername(" @Cristiano "))
    }

    @Test
    fun `extractUsername parses full instagram profile urls`() {
        assertEquals(
            "natgeo",
            InstagramUrlParser.extractUsername("https://www.instagram.com/natgeo/?igsh=xyz123"),
        )
        assertEquals(
            "nasa",
            InstagramUrlParser.extractUsername("instagram.com/nasa/"),
        )
    }

    @Test
    fun `extractUsername rejects non-profile reserved paths`() {
        assertNull(InstagramUrlParser.extractUsername("https://www.instagram.com/reel/abc123/"))
        assertNull(InstagramUrlParser.extractUsername("https://www.instagram.com/p/xyz999/"))
        assertNull(InstagramUrlParser.extractUsername("   "))
    }
}
