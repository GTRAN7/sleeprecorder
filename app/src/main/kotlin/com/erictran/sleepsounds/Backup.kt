package com.erictran.sleepsounds

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Copies nights to and from a zip file with one folder per night. */
object Backup {
    private val nightId = Regex("""\d{4}-\d{2}-\d{2}_\d{6}""")
    private val fileName = Regex("""[A-Za-z0-9_][A-Za-z0-9_.\-]*""")

    /** Writes every night except the one being recorded and returns how many there were. */
    fun export(root: File, activeId: String?, out: OutputStream): Int {
        val nights = root.listFiles { f -> f.isDirectory && f.name != activeId && nightId.matches(f.name) }.orEmpty().sortedBy { it.name }
        ZipOutputStream(out.buffered()).use { zip ->
            // The audio is compressed already, so do not spend time on squeezing it further.
            zip.setLevel(Deflater.BEST_SPEED)
            for (night in nights) {
                for (file in night.listFiles().orEmpty().filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".tmp") }) {
                    zip.putNextEntry(ZipEntry("${night.name}/${file.name}"))
                    file.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
        }
        return nights.size
    }

    /**
     * Adds the nights in a backup that are not on the phone yet and returns how many that was.
     * Nights already here are left as they are.
     */
    fun restore(root: File, input: InputStream): Int {
        // Unpacked next to the nights first, so that a broken backup leaves nothing half-restored.
        val staging = File(root.parentFile, "restore").apply { deleteRecursively() }
        try {
            ZipInputStream(input.buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory) continue
                    val path = entry.name.split('/')
                    // Anything else is not from this app, or is trying to escape the folder.
                    if (path.size != 2 || !nightId.matches(path[0]) || !fileName.matches(path[1])) continue
                    val target = File(File(staging, path[0]).apply { mkdirs() }, path[1])
                    target.outputStream().use { zip.copyTo(it) }
                }
            }
            val found = staging.listFiles().orEmpty()
            if (found.isEmpty()) throw IOException("This file is not a Sleep Sounds backup.")
            root.mkdirs()
            return found.count { night ->
                val target = File(root, night.name)
                !target.exists() && night.renameTo(target)
            }
        } finally {
            staging.deleteRecursively()
        }
    }
}
