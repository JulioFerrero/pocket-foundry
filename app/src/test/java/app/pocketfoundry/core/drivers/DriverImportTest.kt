package app.pocketfoundry.core.drivers

import app.pocketfoundry.core.system.MIB
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.sha256
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DriverImportTest {
    @get:Rule val temp = TemporaryFolder()

    private fun library(text: String, at: Int = 100, size: Int = at + text.length + 100): File =
        temp.newFile().apply { writeBytes(ByteArray(size).also { text.toByteArray().copyInto(it, at) }) }

    @Test fun `the id is kind, version and the hash's first 8 characters, lowercased`() {
        assertEquals("panvk-26.3.0-devel-01234567", DriverImport.driverId("PanVK", "26.3.0-devel", "0123456789abcdef"))
    }

    @Test fun `other characters in the version become a dash`() {
        assertEquals("turnip-25.1.0-git-1a2b--ffffffff",
                     DriverImport.driverId("Turnip", "25.1.0 (git-1A2B)", "ffffffffff"))
    }

    @Test fun `a version can't add folders to the id`() {
        assertEquals("vulkan-..-..-x-abc", DriverImport.driverId("Vulkan", "../../x", "abc"))
    }

    @Test fun `the Mesa version is read from the library`() {
        assertEquals("25.1.0-devel", DriverImport.mesaVersion(library("Mesa 25.1.0-devel (git-abc)")))
    }

    @Test fun `the first Mesa version wins`() {
        assertEquals("24.0.0", DriverImport.mesaVersion(library("Mesa 24.0.0\u0000Mesa 25.0.0")))
    }

    @Test fun `a library without a Mesa version has none`() {
        assertNull(DriverImport.mesaVersion(library("Mesa 25.1 and Mesa")))
        assertNull(DriverImport.mesaVersion(temp.newFile()))
    }

    @Test fun `a version split by the 1 MiB read is still found`() {
        assertEquals("24.3.1", DriverImport.mesaVersion(library("Mesa 24.3.1", at = MIB - 5)))
    }

    @Test fun `a version at the very end of the file is found`() {
        assertEquals("24.0.0", DriverImport.mesaVersion(library("Mesa 24.0.0", size = 100 + "Mesa 24.0.0".length)))
    }

    @Test fun `a version whose suffix the 1 MiB read cuts is still whole`() {
        assertEquals("26.3.0-devel", DriverImport.mesaVersion(library("Mesa 26.3.0-devel", at = MIB - 14)))
    }

    private fun tarBytes(vararg entries: Pair<String, String>, links: Map<String, String> = emptyMap()) =
        ByteArrayOutputStream().also { bytes ->
            TarArchiveOutputStream(bytes).use { tar ->
                for ((name, text) in entries) {
                    tar.putArchiveEntry(TarArchiveEntry(name).apply { size = text.length.toLong() })
                    tar.write(text.toByteArray())
                    tar.closeArchiveEntry()
                }
                for ((name, target) in links) {
                    tar.putArchiveEntry(TarArchiveEntry(name, TarArchiveEntry.LF_SYMLINK).apply { linkName = target })
                    tar.closeArchiveEntry()
                }
            }
        }.toByteArray()

    private fun tar(vararg entries: Pair<String, String>, links: Map<String, String> = emptyMap()) =
        BufferedInputStream(tarBytes(*entries, links = links).inputStream())

    @Test fun `a driver's ICD and libraries come out of the archive, and nothing else`() {
        val staging = temp.newFolder()
        val manifest = """{"ICD": {"library_path": "/usr/lib/libvulkan_freedreno.so", "api_version": "1.3.289"}}"""
        val (icd, libraries) = DriverImport.unpack(tar("usr/lib/libvulkan_freedreno.so" to "driver", "README" to "x",
                                                       "usr/share/vulkan/icd.d/freedreno_icd.aarch64.json" to manifest),
                                                   staging, "turnip.tar.gz")
        assertEquals("1.3.289", icd?.getString("api_version"))
        assertEquals(listOf("libvulkan_freedreno.so"), libraries.map { it.name })
    }

    @Test fun `each link of a chain becomes a copy of the file at its end, whatever order the links come in`() {
        // Mesa's OpenGL: libGL.so -> libGL.so.1 -> libGL.so.1.7.0.
        val staging = temp.newFolder()
        val (_, libraries) = DriverImport.unpack(tar("lib/libGL.so.1.7.0" to "gl",
                                                     links = mapOf("lib/libGL.so" to "libGL.so.1",
                                                                   "lib/libGL.so.1" to "libGL.so.1.7.0")),
                                                 staging, null)
        assertEquals(setOf("libGL.so", "libGL.so.1", "libGL.so.1.7.0"), libraries.map { it.name }.toSet())
        for (file in libraries) assertEquals(file.name, "gl", file.readText())
    }

    @Test fun `links that go round in a circle are left out`() {
        val staging = temp.newFolder()
        val (_, libraries) = DriverImport.unpack(tar("libvulkan_x.so" to "driver",
                                                     links = mapOf("liba.so" to "libb.so", "libb.so" to "liba.so")),
                                                 staging, null)
        assertEquals(listOf("libvulkan_x.so"), libraries.map { it.name })
    }

    /** Names kept as they are, leading slash and all, as a hostile archive would have them. */
    private fun hostileTar(vararg entries: Pair<String, String>, links: Map<String, String> = emptyMap()) =
        BufferedInputStream(ByteArrayOutputStream().also { bytes ->
            TarArchiveOutputStream(bytes).use { tar ->
                for ((name, text) in entries) {
                    tar.putArchiveEntry(TarArchiveEntry(name, true).apply { size = text.length.toLong() })
                    tar.write(text.toByteArray())
                    tar.closeArchiveEntry()
                }
                for ((name, target) in links) {
                    val link = TarArchiveEntry(name, TarArchiveEntry.LF_SYMLINK, true).apply { linkName = target }
                    tar.putArchiveEntry(link)
                    tar.closeArchiveEntry()
                }
            }
        }.toByteArray().inputStream())

    private fun zip(vararg entries: Pair<String, String>) = BufferedInputStream(ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { zip ->
            for ((name, text) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
    }.toByteArray().inputStream())

    /** Staging sits beside the driver folders and the app's other files. */
    private fun staging() = File(temp.newFolder(), "driver.importing").apply { mkdirs() }

    private fun assertOnlyStaging(staging: File, libraries: List<File>) {
        assertEquals(listOf(staging.name), staging.parentFile.list()!!.toList())
        assertTrue(libraries.all { it.parentFile == staging })
    }

    @Test fun `a tar's entries named out of staging or from the root land in staging`() {
        val staging = staging()
        val (_, libraries) = DriverImport.unpack(hostileTar("../../libup.so" to "a", "/usr/lib/libroot.so" to "b",
                                                            "lib/../../libdots.so" to "c"), staging, null)
        assertEquals(setOf("libup.so", "libroot.so", "libdots.so"), libraries.map { it.name }.toSet())
        assertOnlyStaging(staging, libraries)
    }

    @Test fun `a zip's entries named out of staging land in staging`() {
        val staging = staging()
        val (_, libraries) = DriverImport.unpack(zip("../../libvulkan_up.so" to "a", "/libvulkan_root.so" to "b"),
                                                 staging, "driver.zip")
        assertEquals(setOf("libvulkan_up.so", "libvulkan_root.so"), libraries.map { it.name }.toSet())
        assertOnlyStaging(staging, libraries)
    }

    @Test fun `a link to a library in another folder of the archive is a copy of it`() {
        val staging = staging()
        val link = mapOf("lib64/libvulkan_x.so" to "../lib/libvulkan_real.so")
        val (_, libraries) = DriverImport.unpack(tar("lib/libvulkan_real.so" to "driver", links = link), staging, null)
        assertEquals("driver", libraries.single { it.name == "libvulkan_x.so" }.readText())
    }

    @Test fun `a link never copies a file from outside staging`() {
        val staging = staging()
        File(staging.parentFile, "secret.so").writeText("secret")
        val (_, libraries) = DriverImport.unpack(hostileTar("libvulkan_x.so" to "driver",
                                                            links = mapOf("libsteal.so" to "../secret.so",
                                                                          "/libroot.so" to "/data/secret.so")),
                                                 staging, null)
        assertEquals(listOf("libvulkan_x.so"), libraries.map { it.name })
        assertTrue(staging.listFiles()!!.none { it.readText() == "secret" })
    }

    @Test fun `a download that doesn't match its catalog entry throws, and the installed build stays`() {
        val paths = Paths(temp.newFolder(), temp.root)
        val driver = "usr/lib/libvulkan_freedreno.so"
        val archive = temp.newFile().apply { writeBytes(tarBytes(driver to "new")) }
        val entry = Catalog.Entry(JSONObject("""{"id": "turnip", "name": "Turnip", "kind": "vulkan",
            "file": {"url": "https://example.com/turnip.tar", "sha256": "${archive.sha256()}", "size": 1}}"""))
        val installed = File(DriverImport.folder(paths, "turnip").apply { mkdirs() }, "libvulkan_freedreno.so")
        installed.writeText("old")
        val tampered = temp.newFile().apply { writeBytes(tarBytes(driver to "bad")) }
        assertThrows(IOException::class.java) { DriverImport.install(paths, entry, tampered) }
        assertEquals("old", installed.readText())
        assertFalse(paths.driverStaging.exists())
        DriverImport.install(paths, entry, archive)
        assertEquals("new", installed.readText())
        assertEquals("turnip", DriverImport.downloaded(paths, "turnip")?.id)
        assertTrue(DriverImport.icd(paths, "turnip").readText().contains(installed.path))
    }

    private val loadAddress = 0x10000L

    private fun elf(needed: List<String>, machine: Int = 183, dynamic: Boolean = true, strtab: Long? = null): File {
        val strings = ByteArrayOutputStream().apply { write(0) }
        val offsets = needed.map { strings.size().toLong().also { _ -> strings.write(it.toByteArray() + 0.toByte()) } }
        val segments = if (dynamic) 2 else 1
        val dynOffset = 64 + 56 * segments
        val dynSize = 16 * (needed.size + 2)
        val strOffset = dynOffset + dynSize
        val size = strOffset + strings.size()
        val bytes = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply {
            put(byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 2, 1))
            putShort(18, machine.toShort())
            putLong(32, 64)
            putShort(54, 56)
            putShort(56, segments.toShort())
            segment(64, type = 1, offset = 0, size = size.toLong())
            if (dynamic) segment(120, type = 2, offset = dynOffset.toLong(), size = dynSize.toLong())
            position(dynOffset)
            for (at in offsets) putLong(1).putLong(at)
            putLong(5).putLong(strtab ?: (loadAddress + strOffset))
            putLong(0).putLong(0)
            put(strings.toByteArray())
        }.array()
        return temp.newFile().apply { writeBytes(bytes) }
    }

    private fun ByteBuffer.segment(at: Int, type: Int, offset: Long, size: Long) {
        putInt(at, type).putLong(at + 8, offset).putLong(at + 16, loadAddress + offset).putLong(at + 32, size)
    }

    @Test fun `lists the needed libraries in order`() {
        assertEquals(listOf("libc.so.6", "libm.so.6", "libz.so.1"),
                     Elf.neededLibraries(elf(listOf("libc.so.6", "libm.so.6", "libz.so.1"))))
    }

    @Test fun `a library without needed entries needs nothing`() {
        assertEquals(emptyList<String>(), Elf.neededLibraries(elf(emptyList())))
    }

    @Test fun `a library without a dynamic segment needs nothing`() {
        assertEquals(emptyList<String>(), Elf.neededLibraries(elf(listOf("libc.so.6"), dynamic = false)))
    }

    @Test fun `a library for another CPU is refused`() {
        val e = assertThrows(IOException::class.java) { Elf.neededLibraries(elf(listOf("libc.so.6"), machine = 62)) }
        assertEquals("That driver isn't an arm64 library", e.message)
    }

    @Test fun `a file that isn't ELF is refused`() {
        val file = temp.newFile().apply { writeText("x".repeat(64)) }
        assertThrows(IOException::class.java) { Elf.neededLibraries(file) }
    }

    @Test fun `a file shorter than the ELF header is refused`() {
        val file = temp.newFile().apply { writeBytes(byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte())) }
        assertThrows(IOException::class.java) { Elf.neededLibraries(file) }
    }

    @Test fun `a string table outside every loaded segment is an IOException`() {
        assertThrows(IOException::class.java) {
            Elf.neededLibraries(elf(listOf("libc.so.6"), strtab = 0x900000))
        }
    }

    @Test fun `isElf sees the magic and leaves the stream where it was`() {
        val stream = BufferedInputStream(elf(listOf("libc.so.6")).inputStream())
        assertTrue(Elf.isElf(stream))
        assertEquals(0x7F, stream.read())
    }

    @Test fun `isElf is false for other data and for short streams`() {
        assertFalse(Elf.isElf(BufferedInputStream(ByteArrayInputStream(byteArrayOf(0x50, 0x4B, 3, 4, 0)))))
        assertFalse(Elf.isElf(BufferedInputStream(ByteArrayInputStream(byteArrayOf(0x7F, 'E'.code.toByte())))))
        assertFalse(Elf.isElf(BufferedInputStream(ByteArrayInputStream(ByteArray(0)))))
    }
}
