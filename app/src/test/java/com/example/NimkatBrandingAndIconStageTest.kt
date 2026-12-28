package com.example

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.example.domain.LogFilter
import com.example.domain.SafeLogSanitizer
import com.example.domain.DiagnosticSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NimkatBrandingAndIconStageTest {

    private fun projectRoot(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        return if (File(cwd, "metadata.json").exists()) cwd else cwd.parentFile ?: cwd
    }

    private fun readPngDimensions(file: File): Pair<Int, Int> {
        val bytes = file.readBytes()
        assertTrue("${file.path} is too small to be a valid PNG", bytes.size > 24)
        val pngMagic = byteArrayOf(
            0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(),
            0x0D, 0x0A, 0x1A, 0x0A
        )
        assertTrue("${file.path} missing PNG header", pngMagic.indices.all { bytes[it] == pngMagic[it] })
        val width = ByteBuffer.wrap(bytes, 16, 4).int
        val height = ByteBuffer.wrap(bytes, 20, 4).int
        return width to height
    }

    @Test
    fun `display name resources and package identity match Nimkat without version bump`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("نیمکت", context.getString(R.string.app_name))
        assertEquals("نیمکت فعال است", context.getString(R.string.notification_default_title))
        assertFalse(context.getString(R.string.notification_default_title).contains("دستیار کلاس"))

        val pmInfo = context.packageManager.getPackageInfo(context.packageName, 0)
        assertEquals("com.aistudio.uilmsassistant.kvrqmx", context.packageName)
        assertEquals(18L, pmInfo.longVersionCode)
        assertEquals("1.4", pmInfo.versionName)
    }

    @Test
    fun `metadata json keeps name in sync and preserves majorCapabilities`() {
        val metadataFile = File(projectRoot(), "metadata.json")
        assertTrue("metadata.json must exist", metadataFile.exists())
        val content = metadataFile.readText()
        assertTrue(content.contains("\"name\": \"نیمکت\""))
        assertTrue(content.contains("MAJOR_CAPABILITY_SERVER_SIDE_GEMINI_API"))
        assertFalse(content.contains("دستیار کلاس LMS"))
    }

    @Test
    fun `manifest declares Nimkat label and launcher icons`() {
        val manifestFile = File(projectRoot(), "app/src/main/AndroidManifest.xml")
        assertTrue("AndroidManifest.xml must exist", manifestFile.exists())
        val content = manifestFile.readText()
        assertTrue(content.contains("android:icon=\"@mipmap/ic_launcher\""))
        assertTrue(content.contains("android:roundIcon=\"@mipmap/ic_launcher_round\""))
        assertTrue(content.contains("android:label=\"@string/app_name\""))
    }

    @Test
    fun `all mipmap densities have valid square and round PNGs with exact sizes and no webp`() {
        val resDir = File(projectRoot(), "app/src/main/res")
        val expected = mapOf(
            "mipmap-mdpi" to 48,
            "mipmap-hdpi" to 72,
            "mipmap-xhdpi" to 96,
            "mipmap-xxhdpi" to 144,
            "mipmap-xxxhdpi" to 192
        )

        expected.forEach { (folder, size) ->
            val dir = File(resDir, folder)
            assertTrue("$folder must exist", dir.isDirectory)
            val webps = dir.listFiles { f -> f.extension.equals("webp", ignoreCase = true) }.orEmpty()
            assertTrue("$folder should not contain stale webp icons", webps.isEmpty())

            listOf("ic_launcher.png", "ic_launcher_round.png").forEach { name ->
                val file = File(dir, name)
                assertTrue("${file.path} must exist", file.exists())
                assertEquals("${file.path} dimensions", size to size, readPngDimensions(file))
            }
        }

        // Source file must remain intact in project root
        val sourceIcon = File(projectRoot(), "nimkat-icon.png")
        assertTrue("nimkat-icon.png must remain in project root", sourceIcon.exists())
        assertEquals(1024 to 1024, readPngDimensions(sourceIcon))
    }

    @Test
    fun `adaptive icon wrappers reference background foreground and dedicated monochrome silhouette`() {
        val resDir = File(projectRoot(), "app/src/main/res")
        listOf("mipmap-anydpi-v26/ic_launcher.xml", "mipmap-anydpi-v26/ic_launcher_round.xml").forEach { rel ->
            val xml = File(resDir, rel).readText()
            assertTrue("$rel must reference ic_launcher_background", xml.contains("@drawable/ic_launcher_background"))
            assertTrue("$rel must reference ic_launcher_foreground", xml.contains("@drawable/ic_launcher_foreground"))
            assertTrue("$rel must reference ic_launcher_monochrome", xml.contains("@drawable/ic_launcher_monochrome"))
        }

        val bgXml = File(resDir, "drawable/ic_launcher_background.xml").readText()
        assertTrue(bgXml.contains("#FFFFFF"))

        val fgXml = File(resDir, "drawable/ic_launcher_foreground.xml").readText()
        assertTrue(fgXml.contains("@drawable/ic_nimkat_foreground"))
        assertTrue(fgXml.contains("66dp"))

        val monoXml = File(resDir, "drawable/ic_launcher_monochrome.xml").readText()
        assertTrue(monoXml.contains("@drawable/ic_nimkat_monochrome"))
        assertTrue(monoXml.contains("66dp"))

        assertFalse(
            "Unused legacy launcher icon should be removed",
            File(resDir, "drawable/app_launcher_icon_1798233159024.jpg").exists()
        )

        val fgPng = File(resDir, "drawable/ic_nimkat_foreground.png")
        val monoPng = File(resDir, "drawable/ic_nimkat_monochrome.png")
        assertEquals(432 to 432, readPngDimensions(fgPng))
        assertEquals(432 to 432, readPngDimensions(monoPng))

        val monoBitmap = BitmapFactory.decodeFile(monoPng.absolutePath)
        assertNotNull("ic_nimkat_monochrome.png must decode cleanly", monoBitmap)
        monoBitmap!!
        // Corners and interior background must be transparent (not a solid black circle)
        assertEquals("Top-left corner must be transparent", 0, Color.alpha(monoBitmap.getPixel(4, 4)))
        assertEquals("Interior sage region must be transparent", 0, Color.alpha(monoBitmap.getPixel(216, 210)))
        assertEquals("White floral region must be transparent", 0, Color.alpha(monoBitmap.getPixel(125, 220)))
        // Bench silhouette must be opaque
        assertTrue("Bench silhouette must be opaque", Color.alpha(monoBitmap.getPixel(216, 308)) > 200)
    }

    @Test
    fun `user visible copy and report headers use Nimkat branding`() {
        val logText = SafeLogSanitizer.buildSafeCopyableLogsText(emptyList(), LogFilter.ALL)
        assertTrue(logText.startsWith("گزارش امن نیمکت"))
        assertFalse(logText.contains("دستیار کلاس LMS"))

        val diagText = DiagnosticSnapshot(stageFa = "بررسی").buildCopyableText()
        assertTrue(diagText.startsWith("گزارش تشخیصی نیمکت"))
        assertFalse(diagText.contains("دستیار کلاس LMS"))

        val mainSources = File(projectRoot(), "app/src/main")
            .walkTopDown()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "xml") }
            .toList()
        val stale = mainSources.filter { it.readText().contains("دستیار کلاس LMS") }
        assertTrue("No stale display name left in app/src/main: ${stale.map { it.path }}", stale.isEmpty())

        val scheduleScreen = File(projectRoot(), "app/src/main/java/com/example/ui/ScheduleScreen.kt").readText()
        assertTrue(scheduleScreen.contains("text = \"نیمکت\""))
    }
}
