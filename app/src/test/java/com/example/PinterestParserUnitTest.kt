package com.example

import com.example.data.PinterestRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PinterestParserUnitTest {

    @Test
    fun parsePinterestPinsJson_keepsImagePinsAndFiltersOutVideos() {
        val json = """
            {
              "items": [
                {
                  "id": "101",
                  "title": "Blackwork Dragon Sleeve",
                  "description": "Clean dragon ink reference",
                  "link": "https://www.pinterest.com/pin/101/",
                  "dominant_color": "#111111",
                  "media": {
                    "media_type": "image",
                    "images": {
                      "400x300": { "width": 400, "height": 300, "url": "https://i.pinimg.com/400x300/dragon.jpg" },
                      "600x": { "width": 600, "height": 800, "url": "https://i.pinimg.com/600x/dragon.jpg" },
                      "1200x": { "width": 1200, "height": 1600, "url": "https://i.pinimg.com/1200x/dragon.jpg" }
                    }
                  }
                },
                {
                  "id": "102",
                  "title": "Tattoo Timelapse Video",
                  "media": {
                    "media_type": "video",
                    "cover_image_url": "https://i.pinimg.com/videos/thumbnails/cover.jpg",
                    "video_url": "https://v1.pinimg.com/videos/clip.mp4"
                  }
                },
                {
                  "id": "103",
                  "title": "Mixed Carousel",
                  "media": {
                    "media_type": "multiple_mixed",
                    "items": []
                  }
                },
                {
                  "id": "104",
                  "title": "Video Carousel",
                  "media": {
                    "media_type": "multiple_videos",
                    "items": []
                  }
                },
                {
                  "id": "105",
                  "title": "Fine Line Rose Carousel",
                  "media": {
                    "media_type": "multiple_images",
                    "items": [
                      {
                        "images": {
                          "originals": { "width": 1000, "height": 1000, "url": "https://i.pinimg.com/originals/rose.jpg" },
                          "600x": { "width": 600, "height": 600, "url": "https://i.pinimg.com/600x/rose.jpg" }
                        }
                      }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()

        val result = PinterestRepository.parsePinterestPinsJson(json)
        assertEquals(2, result.imagePins.size)
        assertEquals(3, result.filteredVideoCount)

        val dragon = result.imagePins[0]
        assertEquals("101", dragon.id)
        assertEquals("https://i.pinimg.com/1200x/dragon.jpg", dragon.fullImageUrl)
        assertEquals("https://i.pinimg.com/600x/dragon.jpg", dragon.thumbnailUrl)
        assertEquals(1200, dragon.width)
        assertEquals(1600, dragon.height)
        assertEquals("pinterest.com", dragon.attributionHost)

        val rose = result.imagePins[1]
        assertEquals("105", rose.id)
        assertEquals("https://i.pinimg.com/originals/rose.jpg", rose.fullImageUrl)
        assertEquals("https://i.pinimg.com/600x/rose.jpg", rose.thumbnailUrl)
    }

    @Test
    fun parsePinterestPinsJson_rejectsUntrustedOrCleartextUrls() {
        val json = """
            {
              "items": [
                {
                  "id": "201",
                  "title": "HTTP Pin",
                  "media": {
                    "media_type": "image",
                    "images": {
                      "1200x": { "width": 1200, "height": 1200, "url": "http://i.pinimg.com/1200x/bad.jpg" }
                    }
                  }
                },
                {
                  "id": "202",
                  "title": "Untrusted Host Pin",
                  "media": {
                    "media_type": "image",
                    "images": {
                      "1200x": { "width": 1200, "height": 1200, "url": "https://evil.example.com/steal.png" }
                    }
                  }
                }
              ]
            }
        """.trimIndent()

        val result = PinterestRepository.parsePinterestPinsJson(json)
        assertEquals(0, result.imagePins.size)
    }

    @Test
    fun isAllowedImageUrl_enforcesHttpsPinterestCdn() {
        assertTrue(PinterestRepository.isAllowedImageUrl("https://i.pinimg.com/originals/a/b/c.jpg"))
        assertTrue(PinterestRepository.isAllowedImageUrl("https://s-media-cache-ak0.pinimg.com/736x/test.jpg"))
        assertFalse(PinterestRepository.isAllowedImageUrl("http://i.pinimg.com/736x/test.jpg"))
        assertFalse(PinterestRepository.isAllowedImageUrl("https://127.0.0.1/test.jpg"))
        assertFalse(PinterestRepository.isAllowedImageUrl("https://user:pass@i.pinimg.com/test.jpg"))
        assertFalse(PinterestRepository.isAllowedImageUrl("https://pinimg.com.attacker.com/test.jpg"))
        assertNull(PinterestRepository.sanitizeExternalLink("javascript:alert(1)"))
        assertNull(PinterestRepository.sanitizeExternalLink("http://example.com"))
        assertEquals(
            "https://www.pinterest.com/pin/123/",
            PinterestRepository.sanitizeExternalLink("https://www.pinterest.com/pin/123/")
        )
    }
}
