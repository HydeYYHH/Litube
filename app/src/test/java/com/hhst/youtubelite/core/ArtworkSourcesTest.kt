package com.hhst.youtubelite.core

import org.junit.Assert
import org.junit.Assert.assertEquals
import org.junit.Test

class ArtworkSourcesTest {
    @Test fun nearbyCardSizesShareADecodeWithoutLosingRequestedDetail() {
        assertEquals(artworkDecodeDimension(389), artworkDecodeDimension(391))
        for (target in 1..2000) {
            val decoded = artworkDecodeDimension(target)
            Assert.assertTrue(decoded >= target.coerceIn(64, 1600))
            Assert.assertTrue(decoded in 64..1600)
            Assert.assertTrue(decoded - target.coerceIn(64, 1600) < 64)
        }
    }
    @Test fun largeVideoCardsAvoidBloatedHq720AndPreserveServerOptimizedCovers() {
        val tinyMq = "https://i.ytimg.com/vi/GjjK6yD5I9I/mqdefault.jpg?sqp=small&sigh=token"
        // Normal full-width phone cards upgrade tiny mqdefault to hqdefault.webp (~35 KiB), not unparameterized hq720.webp (~180 KiB).
        assertEquals(listOf("https://i.ytimg.com/vi_webp/GjjK6yD5I9I/hqdefault.webp", tinyMq),
            artworkSources(tinyMq, 1170))
        assertEquals(listOf(tinyMq), artworkSources(tinyMq, 640))
        assertEquals(listOf(tinyMq), artworkSources(tinyMq, 128))
        // Server-optimized ?sqp= hqdefault/hq720 covers stay untouched to avoid 7x-9x byte inflation.
        val optimizedHq = "https://i.ytimg.com/vi/GjjK6yD5I9I/hqdefault.jpg?sqp=optimized&rs=token"
        assertEquals(listOf(optimizedHq), artworkSources(optimizedHq, 1170))
        val optimized720 = "https://i.ytimg.com/vi/GjjK6yD5I9I/hq720.jpg?sqp=optimized&rs=token"
        assertEquals(listOf(optimized720), artworkSources(optimized720, 1280))
    }

    @Test fun webpCoversUpgradeModeratelyAndForeignResourcesStayUnchanged() {
        val original = "https://i9.ytimg.com/vi_webp/FEZS601QSVE/hqdefault.webp"
        // Phone cards (~960px) keep hqdefault.webp; >=1200px unparameterized hero views may upgrade to hq720.webp.
        assertEquals(listOf(original), artworkSources(original, 960))
        assertEquals(listOf("https://i9.ytimg.com/vi_webp/FEZS601QSVE/hq720.webp", original),
            artworkSources(original, 1280))
        assertEquals(listOf(original), artworkSources(original, 640))
        for (url in listOf("https://yt3.ggpht.com/avatar", "https://example.com/vi/GjjK6yD5I9I/mqdefault.jpg",
                "https://i.ytimg.com/vi/GjjK6yD5I9I/1.jpg", "bunny", "https://i.ytimg.com:8443/vi/GjjK6yD5I9I/mqdefault.jpg")) {
            assertEquals(listOf(url), artworkSources(url, 1170))
        }
        assertEquals(emptyList<String>(), artworkSources(null, 1170))
    }

    @Test fun googleUserContentThumbnailsUpgradeToRequestedResolutionWithout256pxAvatarFloor() {
        val square = "https://lh3.googleusercontent.com/abc123=w60-h60-l90-rj"
        assertEquals(
            listOf("https://lh3.googleusercontent.com/abc123=w512-h512-l90-rj", square),
            artworkSources(square, 512),
        )
        val wide = "https://lh3.googleusercontent.com/abc123=w120-h68-l90-rj"
        assertEquals(
            listOf("https://lh3.googleusercontent.com/abc123=w512-h290-l90-rj", wide),
            artworkSources(wide, 512),
        )
        val avatar = "https://yt3.ggpht.com/xyz=s60-c-k-c0x00ffffff-no-rj"
        // Small 128px avatars request =s128 instead of inflated =s256 (5x-9x larger).
        assertEquals(
            listOf("https://yt3.ggpht.com/xyz=s128-c-k-c0x00ffffff-no-rj", avatar),
            artworkSources(avatar, 128),
        )
        val alreadyLarge = "https://lh3.googleusercontent.com/abc123=w1200-h1200-l90-rj"
        // Oversized Google images (>1.5x requested px) downscale to avoid wasted download bytes.
        assertEquals(
            listOf("https://lh3.googleusercontent.com/abc123=w512-h512-l90-rj", alreadyLarge),
            artworkSources(alreadyLarge, 512),
        )
        val closeSize = "https://lh3.googleusercontent.com/abc123=w600-h600-l90-rj"
        assertEquals(listOf(closeSize), artworkSources(closeSize, 512))
    }
}
