package com.erictran.sleepsounds

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Copies nights and dreams to and from a zip file, one folder each. Dreams are under `dreams/`. */
object Backup {
    private val nightId = Regex("""\d{4}-\d{2}-\d{2}_\d{6}""")
    private val fileName = Regex("""[A-Za-z0-9_][A-Za-z0-9_.\-]*""")

    private const val DREAMS = "dreams"

    data class Count(val nights: Int, val dreams: Int)

    /** Writes every dream, and every night except the one being recorded. */
    fun export(root: File, dreams: File, activeId: String?, out: OutputStream): Count {
        val nights = folders(root).filter { it.name != activeId }
        val told = folders(dreams)
        ZipOutputStream(out.buffered()).use { zip ->
            // The audio is compressed already, so do not spend time on squeezing it further.
            zip.setLevel(Deflater.BEST_SPEED)
            for ((folder, prefix) in nights.map { it to "" } + told.map { it to "$DREAMS/" }) {
                for (file in folder.listFiles().orEmpty().filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".tmp") }) {
                    zip.putNextEntry(ZipEntry("$prefix${folder.name}/${file.name}"))
                    file.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
        }
        return Count(nights.size, told.size)
    }

    private fun folders(root: File) = root.listFiles { f -> f.isDirectory && nightId.matches(f.name) }.orEmpty().sortedBy { it.name }

    /**
     * Adds the nights and dreams in a backup that are not on the phone yet and returns how many
     * that was. Those already here are left as they are.
     */
    fun restore(root: File, dreams: File, input: InputStream): Count {
        // Unpacked next to the nights first, so that a broken backup leaves nothing half-restored.
        val staging = File(root.parentFile, "restore").apply { deleteRecursively() }
        try {
            ZipInputStream(input.buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory) continue
                    val isDream = entry.name.startsWith("$DREAMS/")
                    val path = entry.name.removePrefix("$DREAMS/").split('/')
                    // Anything else is not from this app, or is trying to escape the folder.
                    if (path.size != 2 || !nightId.matches(path[0]) || !fileName.matches(path[1])) continue
                    val target = File(File(staging, if (isDream) "$DREAMS/${path[0]}" else path[0]).apply { mkdirs() }, path[1])
                    target.outputStream().use { zip.copyTo(it) }
                }
            }
            val nights = folders(staging)
            val told = folders(File(staging, DREAMS))
            if (nights.isEmpty() && told.isEmpty()) throw IOException("This file is not a Sleep Sounds backup.")
            return Count(moveMissing(nights, root), moveMissing(told, dreams))
        } finally {
            staging.deleteRecursively()
        }
    }

    private fun moveMissing(folders: List<File>, to: File): Int {
        to.mkdirs()
        return folders.count { folder ->
            val target = File(to, folder.name)
            !target.exists() && folder.renameTo(target)
        }
    }
}
