/*
 * Copyright (c) 2026 AtLarge Research
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */

package org.opendc.bench.experiments.dispatch

import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import mu.KotlinLogging
import org.opendc.bench.grid.PointWorkload
import org.opendc.bench.synthetic.writeTrace
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.HexFormat

private val logger = KotlinLogging.logger {}

/**
 * The workload traces of a dispatch, in the caller's library on the server.
 *
 * A trace goes into the library under the name of its files and a digest of their content, so a
 * trace the library holds already is found rather than sent again, and a changed trace is never
 * taken for the one before. A synthetic trace is generated under [work] for as long as it takes to
 * digest and upload it.
 *
 * The [ledger] keeps the slug of each trace, so a dispatch that runs again need not generate or
 * read its traces anew while the library still holds them. It is also the only way a synthetic
 * trace is found again: parquet-mr orders the encodings in a file's footer by identity hash, so a
 * trace generated in another JVM has the same rows but other bytes, and another digest.
 *
 * @property stored The directory the paths of the stored traces are relative to.
 */
class TraceLibrary(
    private val api: OpendcApi,
    private val stored: Path,
    private val work: Path,
    private val ledger: Path,
) {
    private val owned: List<String> by lazy { api.ownedWorkloadTraces().map { it.slug } }

    private val slugs: MutableMap<String, String> by lazy { readLedger().filterValues { it in owned }.toMutableMap() }

    /** Uploads the trace's files unless the library holds them already. */
    fun slugOf(workload: PointWorkload): String {
        val files = filesOf(workload)
        slugs[files]?.let { return it }

        val slug = upload(workload)
        slugs[files] = slug
        writeLedger()

        return slug
    }

    private fun upload(workload: PointWorkload): String {
        val trace = workload.synthetic
        if (trace == null) {
            val dir = stored.resolve(workload.path)
            return uploadUnlessHeld(workload.name, dir.toAbsolutePath().normalize().fileName.toString(), dir)
        }

        val dir = work.resolve(trace.filesName)
        try {
            val started = System.nanoTime()
            writeTrace(trace, dir)
            logger.info { "${workload.name}: generated in ${secondsSince(started)} s" }

            return uploadUnlessHeld(workload.name, trace.filesName, dir)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    private fun uploadUnlessHeld(
        trace: String,
        key: String,
        dir: Path,
    ): String {
        val tables = TABLES.associateWith { dir.resolve("$it.parquet") }
        val name = nameOf(key, tables.values)

        val held = owned.firstOrNull { it.endsWith("/$name") }
        if (held != null) {
            logger.info { "$trace: in the library as $held" }
            return held
        }

        val started = System.nanoTime()
        val slug = api.uploadWorkloadTrace(name, tables).slug
        val mib = tables.values.sumOf { Files.size(it) } / BYTES_PER_MIB
        logger.info { "$trace: uploaded as $slug, ${"%.1f".format(mib)} MiB in ${secondsSince(started)} s" }

        return slug
    }

    private fun filesOf(workload: PointWorkload): String =
        if (workload.synthetic != null) {
            "generated/${workload.path}"
        } else {
            "stored/${stored.resolve(
                workload.path,
            ).toAbsolutePath().normalize()}"
        }

    private fun readLedger(): Map<String, String> =
        if (Files.exists(ledger)) LEDGER_JSON.decodeFromString(LEDGER_FORMAT, Files.readString(ledger)) else emptyMap()

    private fun writeLedger() {
        Files.createDirectories(ledger.toAbsolutePath().parent)

        val staging = ledger.resolveSibling("${ledger.fileName}.tmp")
        Files.writeString(staging, LEDGER_JSON.encodeToString(LEDGER_FORMAT, slugs.toSortedMap()))
        Files.move(staging, ledger, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    companion object {
        private val TABLES = listOf("tasks", "fragments")
        private const val NAME_CAP = 100
        private const val DIGEST_LENGTH = 12
        private const val NANOS_PER_SECOND = 1e9
        private const val BYTES_PER_MIB = 1024.0 * 1024.0

        private val LEDGER_FORMAT = MapSerializer(String.serializer(), String.serializer())
        private val LEDGER_JSON = Json { prettyPrint = true }

        /** [key] as far as a library name allows it, then a digest of the names and contents of [files]. */
        fun nameOf(
            key: String,
            files: Collection<Path>,
        ): String {
            val digest = MessageDigest.getInstance("SHA-256")
            for (file in files) {
                digest.update(file.fileName.toString().toByteArray())
                digest.update(contentDigest(file))
            }

            val hex = HexFormat.of().formatHex(digest.digest()).take(DIGEST_LENGTH)
            val stem = key.lowercase().replace(Regex("[^a-z0-9._]+"), "-").trim('-', '.', '_').take(NAME_CAP - DIGEST_LENGTH - 1)

            return if (stem.isEmpty()) hex else "$stem-$hex"
        }

        private fun contentDigest(file: Path): ByteArray {
            val digest = MessageDigest.getInstance("SHA-256")
            Files.newInputStream(file).use { input ->
                val buffer = ByteArray(1 shl 16)
                var read = input.read(buffer)
                while (read >= 0) {
                    digest.update(buffer, 0, read)
                    read = input.read(buffer)
                }
            }
            return digest.digest()
        }

        private fun secondsSince(startedNanos: Long): String = "%.1f".format((System.nanoTime() - startedNanos) / NANOS_PER_SECOND)
    }
}
