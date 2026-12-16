package com.maximerollin.aqualog

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FormerAquariumPhotosTest {
    @Test
    fun photosKeptByAnEarlierVersionAreDeletedAndNothingElse() {
        val application =
            InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AquaLogApplication
        val photo = File(application.filesDir, "aquarium-photos/p1.jpg")
        val other = File(application.filesDir, "former-photos-test.txt")
        photo.parentFile!!.mkdirs()
        photo.writeBytes(byteArrayOf(1))
        other.writeText("kept")

        runBlocking { application.deleteFormerAquariumPhotos().join() }

        assertFalse(photo.parentFile!!.exists())
        assertTrue(other.delete())
    }
}
