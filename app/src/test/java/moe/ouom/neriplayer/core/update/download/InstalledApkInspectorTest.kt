package moe.ouom.neriplayer.core.update.download

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class InstalledApkInspectorTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun `installed ABI comes first and other device ABIs stay as fallbacks`() {
        assertEquals(
            listOf("armeabi-v7a", "arm64-v8a", "armeabi"),
            InstalledApkInspector.abiPreference(setOf("armeabi-v7a"), listOf("arm64-v8a", "armeabi-v7a", "armeabi"))
        )
    }

    @Test
    fun `universal or library-free package falls back to the device order`() {
        val device = listOf("x86_64", "arm64-v8a")

        assertEquals(device, InstalledApkInspector.abiPreference(setOf("arm64-v8a", "x86_64", "x86"), device))
        assertEquals(device, InstalledApkInspector.abiPreference(emptySet(), device))
    }

    @Test
    fun `native ABIs are read from library entries only`() {
        val apk = temporary.newFile("app.apk")
        ZipOutputStream(apk.outputStream()).use { zip ->
            listOf("lib/arm64-v8a/libneri.so", "lib/x86_64/libneri.so", "lib/readme.txt", "assets/lib/x86/a.so", "classes.dex")
                .forEach { name ->
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(1)
                    zip.closeEntry()
                }
        }

        assertEquals(setOf("arm64-v8a", "x86_64"), InstalledApkInspector.nativeAbis(apk))
        assertEquals(emptySet<String>(), InstalledApkInspector.nativeAbis(File(temporary.root, "missing.apk")))
    }
}
