package de.offscribe.android

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The download page links back with offscribe://modell-import; Android must route it to MainActivity. */
@RunWith(AndroidJUnit4::class)
class DeepLinkTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun handlers(link: String) = context.packageManager
        .queryIntentActivities(
            Intent(Intent.ACTION_VIEW, Uri.parse(link)).addCategory(Intent.CATEGORY_BROWSABLE),
            PackageManager.ResolveInfoFlags.of(0),
        )
        .filter { it.activityInfo.packageName == context.packageName }

    @Test
    fun modelImportLinkOpensMainActivity() {
        val found = handlers("offscribe://modell-import")
        assertEquals(1, found.size)
        assertEquals(MainActivity::class.java.name, found.single().activityInfo.name)
    }

    @Test
    fun otherLinksAreNotClaimed() {
        assertTrue(handlers("offscribe://loeschen").isEmpty())
        assertTrue(handlers("https://maxx1337.github.io/offscribe-models/").isEmpty())
    }
}
