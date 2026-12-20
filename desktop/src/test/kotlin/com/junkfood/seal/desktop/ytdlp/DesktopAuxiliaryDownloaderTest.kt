package com.junkfood.seal.desktop.ytdlp

import java.nio.file.Files
import java.nio.file.Path
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createTempDirectory
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.assertFalse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking

class DesktopAuxiliaryDownloaderTest {
    @Test
    fun `linux app-private directory does not overlap user PATH bin`() {
        val directory =
            DesktopDependencyPaths.defaultAppPrivateDirectory(
                isWindows = false,
                isMac = false,
                userHome = "/home/tester",
                xdgDataHome = null,
                localAppData = null,
            )

        assertEquals(Path.of("/home/tester/.local/share/Seal/bin"), directory)
    }

    @Test
    fun `linux app-private directory honors absolute XDG data home`() {
        val dataHome =
            Path.of(System.getProperty("java.io.tmpdir"))
                .toAbsolutePath()
                .resolve("seal-xdg-data-test")
        val directory =
            DesktopDependencyPaths.defaultAppPrivateDirectory(
                isWindows = false,
                isMac = false,
                userHome = "/home/tester",
                xdgDataHome = dataHome.toString(),
                localAppData = null,
            )

        assertEquals(dataHome.resolve("Seal/bin"), directory)
    }

    @Test
    fun `windows app-private directory stays below local app data`() {
        val directory =
            DesktopDependencyPaths.defaultAppPrivateDirectory(
                isWindows = true,
                isMac = false,
                userHome = "C:\\Users\\Tester",
                xdgDataHome = null,
                localAppData = "C:\\Users\\Tester\\AppData\\Local",
            )

        assertEquals(Path.of("C:\\Users\\Tester\\AppData\\Local", "Seal", "bin"), directory)
    }

    @Test
    fun `macOS app-private directory stays below application support`() {
        val directory =
            DesktopDependencyPaths.defaultAppPrivateDirectory(
                isWindows = false,
                isMac = true,
                userHome = "/Users/tester",
                xdgDataHome = null,
                localAppData = null,
            )

        assertEquals(Path.of("/Users/tester/Library/Application Support/Seal/bin"), directory)
    }

    @Test
    fun `macOS downloads ffmpeg and ffprobe from architecture-specific archives`() {
        val intel = DesktopAuxiliaryDownloader.getFfmpegDownloads(isWin = false, isMac = true, arch = "x86_64")
        val arm = DesktopAuxiliaryDownloader.getFfmpegDownloads(isWin = false, isMac = true, arch = "aarch64")

        assertEquals(listOf(setOf("ffmpeg"), setOf("ffprobe")), intel.map { it.tools })
        assertTrue(intel.all { "intel" in it.url })
        assertTrue(arm.all { "arm" in it.url })
    }

    @Test
    fun `dependency failures retain a readable cause`() {
        val nested = IOException("network unavailable")

        assertEquals("network unavailable", dependencyFailureMessage(IllegalStateException(nested)))
        assertEquals("IllegalStateException", dependencyFailureMessage(IllegalStateException()))
    }

    @Test
    fun `windows architecture selects matching ffmpeg build`() {
        val x64 = DesktopAuxiliaryDownloader.getFfmpegDownloads(isWin = true, isMac = false, arch = "amd64").single()
        val x86 = DesktopAuxiliaryDownloader.getFfmpegDownloads(isWin = true, isMac = false, arch = "x86").single()
        val arm64 = DesktopAuxiliaryDownloader.getFfmpegDownloads(isWin = true, isMac = false, arch = "arm64").single()

        assertTrue("win64-gpl.zip" in x64.url)
        assertTrue("win32-gpl.zip" in x86.url)
        assertTrue("winarm64-gpl.zip" in arm64.url)
    }

    @Test
    fun `zip extraction supports root and nested tool entries`() {
        val root = createTempDirectory("seal-dependency-zip-test")
        val archive = root.resolve("tools.zip")
        val output = root.resolve("output")
        Files.createDirectories(output)
        try {
            ZipOutputStream(Files.newOutputStream(archive)).use { zip ->
                zip.putNextEntry(ZipEntry("ffmpeg"))
                zip.write("ffmpeg-test".toByteArray())
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("package/bin/ffprobe"))
                zip.write("ffprobe-test".toByteArray())
                zip.closeEntry()
            }

            DesktopAuxiliaryDownloader.extractZipAndMoveTools(
                zipFile = archive,
                targetDir = output,
                isWin = false,
                tools = setOf("ffmpeg", "ffprobe"),
            )

            assertTrue(output.resolve("ffmpeg").exists())
            assertTrue(output.resolve("ffprobe").exists())
        } finally {
            Files.walk(root).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach { it.deleteIfExists() }
            }
        }
    }

    @Test
    fun `zip extraction fails when a required tool is absent`() {
        val root = createTempDirectory("seal-dependency-zip-missing-test")
        val archive = root.resolve("tools.zip")
        try {
            ZipOutputStream(Files.newOutputStream(archive)).use { zip ->
                zip.putNextEntry(ZipEntry("ffmpeg"))
                zip.write("ffmpeg-test".toByteArray())
                zip.closeEntry()
            }

            assertFailsWith<IllegalStateException> {
                DesktopAuxiliaryDownloader.extractZipAndMoveTools(
                    zipFile = archive,
                    targetDir = root,
                    isWin = false,
                    tools = setOf("ffmpeg", "ffprobe"),
                )
            }
        } finally {
            Files.walk(root).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach { it.deleteIfExists() }
            }
        }
    }

    @Test
    fun `truncated zip does not replace existing tools or leave staging files`() = withArchive { root, archive ->
        writeZip(archive, "ffmpeg" to "new", "ffprobe" to "new")
        root.resolve("ffmpeg").writeText("old ffmpeg")
        root.resolve("ffprobe").writeText("old ffprobe")
        Files.write(archive, Files.readAllBytes(archive).dropLast(30).toByteArray())

        assertFailsWith<IOException> { installDependencyZip(archive, root, false, setOf("ffmpeg", "ffprobe")) }
        assertEquals("old ffmpeg", root.resolve("ffmpeg").readText())
        assertEquals("old ffprobe", root.resolve("ffprobe").readText())
        assertFalse(Files.list(root).use { files -> files.anyMatch { it.fileName.toString().startsWith("dependency-stage-") } })
    }

    @Test
    fun `crc mismatch rejects payload before replacing any tools`() = withArchive { root, archive ->
        writeZip(archive, "ffmpeg" to "new")
        root.resolve("ffmpeg").writeText("old")
        val bytes = Files.readAllBytes(archive)
        // STORED entry data follows the 30-byte local header and the filename.
        bytes[30 + "ffmpeg".length] = 'X'.code.toByte()
        Files.write(archive, bytes)
        assertFailsWith<IOException> { installDependencyZip(archive, root, false, setOf("ffmpeg")) }
        assertEquals("old", root.resolve("ffmpeg").readText())
    }

    @Test
    fun `missing second tool does not replace first tool`() = withArchive { root, archive ->
        writeZip(archive, "ffmpeg" to "new")
        root.resolve("ffmpeg").writeText("old")
        assertFailsWith<IllegalStateException> { installDependencyZip(archive, root, false, setOf("ffmpeg", "ffprobe")) }
        assertEquals("old", root.resolve("ffmpeg").readText())
    }

    @Test
    fun `transient corrupt transfer retries and persistent failure remains visible`() = runBlocking {
        var attempts = 0
        val retries = mutableListOf<Int>()
        retryDependencyTransfer(0, retries::add) {
            if (++attempts < 3) throw IOException("truncated")
        }
        assertEquals(3, attempts)
        assertEquals(listOf(2, 3), retries)
        attempts = 0
        val error = assertFailsWith<IOException> {
            retryDependencyTransfer(0) { attempts++; throw IOException("still truncated") }
        }
        assertEquals(3, attempts)
        assertEquals("still truncated", error.message)
    }

    @Test
    fun `cancellation and contract errors are never retried`() = runBlocking {
        var attempts = 0
        assertFailsWith<CancellationException> {
            retryDependencyTransfer(0) { attempts++; throw CancellationException() }
        }
        assertEquals(1, attempts)
        assertFailsWith<IllegalStateException> { retryDependencyTransfer(0) { error("missing tool") } }
        Unit
    }

    private fun writeZip(path: Path, vararg files: Pair<String, String>) {
        ZipOutputStream(Files.newOutputStream(path)).use { zip ->
            files.forEach { (name, text) ->
                val bytes = text.toByteArray()
                zip.putNextEntry(ZipEntry(name).apply {
                    method = ZipEntry.STORED
                    size = bytes.size.toLong()
                    crc = CRC32().apply { update(bytes) }.value
                })
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }

    private fun withArchive(test: (Path, Path) -> Unit) {
        val root = createTempDirectory("seal-archive-integrity")
        try { test(root, root.resolve("tools.zip")) } finally { root.toFile().deleteRecursively() }
    }
}
