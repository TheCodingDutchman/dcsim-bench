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

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.opendc.sdk.model.experiment.ExperimentSpec
import org.opendc.sdk.model.serialization.SdkJson
import java.io.RandomAccessFile
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

/**
 * The parts of the OpenDC server's API that a dispatch uses: projects, workload traces,
 * experiments and their runs, and, for an administrator, executions and the platform's capacity.
 *
 * Copied from the client of opendc-cli and extended to upload traces and to read how the server
 * estimated, packed and retried each run.
 */
class OpendcApi(
    apiUrl: String,
    private val credentials: Credentials,
) {
    private val base = URI(apiUrl.trimEnd('/') + "/")
    private val client = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).followRedirects(HttpClient.Redirect.NORMAL).build()
    private val wire = Json { ignoreUnknownKeys = true }

    /** Creates the project if the caller has none of that name. */
    fun projectNamed(name: String): String {
        val existing = get<List<ProjectSummary>>("api/v1/projects?filter=own").firstOrNull { it.name == name }
        return existing?.id ?: post<ProjectRequest, ProjectSummary>("api/v1/projects", ProjectRequest(name)).id
    }

    fun experimentsIn(projectId: String): List<ExperimentSummary> =
        pages { paging -> "api/v1/experiments?project=${URLEncoder.encode(projectId, StandardCharsets.UTF_8)}&$paging" }

    fun createExperiment(
        projectId: String,
        name: String,
        spec: ExperimentSpec,
    ): ServerExperiment {
        val document = SdkJson.json.encodeToJsonElement(ExperimentSpec.serializer(), spec)
        return post("api/v1/experiments", CreateExperimentRequest(projectId, name, document))
    }

    fun experiment(id: String): ServerExperiment = get("api/v1/experiments/$id")

    fun submit(experimentId: String) {
        post<JsonElement>("api/v1/experiments/$experimentId/submit")
    }

    fun delete(experimentId: String) {
        send(request("api/v1/experiments/$experimentId").DELETE().build())
    }

    fun scenario(
        experimentId: String,
        index: Int,
    ): ScenarioDetail = get("api/v1/experiments/$experimentId/scenarios/$index")

    fun ownedWorkloadTraces(): List<LibraryTrace> = get<List<LibraryTrace>>("api/v1/traces?kind=workload").filter { it.access == OWNED }

    fun uploadWorkloadTrace(
        name: String,
        tables: Map<String, Path>,
    ): LibraryTrace {
        val files = tables.map { (table, file) -> TableFile(table, Files.size(file)) }
        val registered = post<TraceRegistration, RegisteredTrace>("api/v1/traces", TraceRegistration(WORKLOAD, name, files))

        for (slot in registered.uploads) {
            val file = tables.getValue(slot.table)
            if (slot.direct) {
                slot.parts.forEach { putToSignedUrl(file, it) }
            } else {
                putToServer(file, slot.parts.single().url)
            }
        }

        return post("api/v1/traces/${registered.trace.id}/complete")
    }

    fun isAdministrator(): Boolean =
        try {
            capacity()
            true
        } catch (e: ApiFailure) {
            if (e.status != HTTP_FORBIDDEN) {
                throw e
            }
            false
        }

    fun capacity(): Capacity = get("api/v1/admin/capacity")

    fun liveExecutions(): List<Execution> = pages { paging -> "api/v1/admin/executions?$paging" }

    fun execution(id: String): ExecutionDetail = get("api/v1/admin/executions/$id")

    private fun putToServer(
        file: Path,
        path: String,
    ) {
        val upload = request(path).timeout(UPLOAD_TIMEOUT).header("Content-Type", OCTET_STREAM)
        send(upload.PUT(HttpRequest.BodyPublishers.ofFile(file)).build())
    }

    /** A signed URL carries its own permission and accepts no credentials, so the request has none. */
    private fun putToSignedUrl(
        file: Path,
        part: UploadPart,
    ) {
        val bytes = ByteArray(Math.toIntExact(part.length))
        RandomAccessFile(file.toFile(), "r").use { content ->
            content.seek(part.offset)
            content.readFully(bytes)
        }

        val upload = HttpRequest.newBuilder(URI(part.url)).timeout(UPLOAD_TIMEOUT).header("Content-Type", OCTET_STREAM)
        send(upload.PUT(HttpRequest.BodyPublishers.ofByteArray(bytes)).build())
    }

    private inline fun <reified T> pages(path: (paging: String) -> String): List<T> {
        val items = mutableListOf<T>()
        do {
            val page = get<Page<T>>(path("limit=$PAGE_SIZE&offset=${items.size}"))
            items += page.items
        } while (page.items.isNotEmpty() && items.size < page.total)
        return items
    }

    private inline fun <reified T> get(path: String): T = wire.decodeFromString(send(request(path).GET().build()))

    // No content type without a body: the server matches a bodyless request that declares one
    // against what JSON endpoints expect, and refuses it.
    private inline fun <reified T> post(path: String): T = decode(send(request(path).POST(HttpRequest.BodyPublishers.noBody()).build()))

    private inline fun <reified B, reified T> post(
        path: String,
        body: B,
    ): T {
        val document = HttpRequest.BodyPublishers.ofString(wire.encodeToString(body))
        return decode(send(request(path).header("Content-Type", JSON).POST(document).build()))
    }

    private inline fun <reified T> decode(body: String): T = wire.decodeFromString(body.ifBlank { "{}" })

    private fun send(request: HttpRequest): String {
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() !in HTTP_SUCCESS) {
            throw failureOf(response.statusCode(), response.body())
        }
        return response.body()
    }

    private fun request(path: String): HttpRequest.Builder {
        val builder = HttpRequest.newBuilder(base.resolve(path)).header("Accept", JSON).timeout(ANSWER_TIMEOUT)
        return when (credentials) {
            Credentials.Anonymous -> builder
            is Credentials.Bearer -> builder.header("Authorization", "Bearer ${credentials.token}")
        }
    }

    private fun failureOf(
        status: Int,
        body: String,
    ): ApiFailure {
        val problem = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
        val title = problem?.get("title")?.jsonPrimitive?.content ?: "The server answered HTTP $status"
        val issues =
            problem?.get("issues")?.jsonArray.orEmpty().map { issue ->
                val fields = issue.jsonObject
                val path = fields["path"]?.jsonPrimitive?.content.orEmpty()
                val message = fields["message"]?.jsonPrimitive?.content.orEmpty()
                if (path.isEmpty()) message else "$path: $message"
            }
        return ApiFailure(status, title, issues)
    }

    private companion object {
        val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(30)
        val ANSWER_TIMEOUT: Duration = Duration.ofMinutes(2)
        val UPLOAD_TIMEOUT: Duration = Duration.ofHours(1)

        const val PAGE_SIZE = 200
        val HTTP_SUCCESS = 200..299
        const val HTTP_FORBIDDEN = 403
        const val JSON = "application/json"
        const val OCTET_STREAM = "application/octet-stream"
        const val WORKLOAD = "workload"
        const val OWNED = "owned"
    }
}

class ApiFailure(
    val status: Int,
    val title: String,
    val issues: List<String>,
) : RuntimeException((listOf("$title (HTTP $status)") + issues).joinToString("\n  "))

sealed interface Credentials {
    data object Anonymous : Credentials

    data class Bearer(val token: String) : Credentials
}

@Serializable
enum class ExperimentState(val isTerminal: Boolean) {
    @SerialName("draft")
    DRAFT(false),

    @SerialName("queued")
    QUEUED(false),

    @SerialName("running")
    RUNNING(false),

    @SerialName("succeeded")
    SUCCEEDED(true),

    @SerialName("partial")
    PARTIAL(true),

    @SerialName("failed")
    FAILED(true),

    @SerialName("cancelled")
    CANCELLED(true),
}

@Serializable
data class ExperimentSummary(
    val id: String,
    val name: String,
    val state: ExperimentState,
)

@Serializable
data class ServerExperiment(
    val id: String,
    val name: String,
    val state: ExperimentState,
    val spec: JsonElement,
    val estimate: CostEstimate,
    val submittedAt: String? = null,
) {
    fun decodedSpec(): ExperimentSpec = SdkJson.json.decodeFromJsonElement(ExperimentSpec.serializer(), spec)
}

@Serializable
data class CostEstimate(
    val scenarioCount: Int,
    val estimatedSimulationSeconds: Double,
)

@Serializable
data class ScenarioDetail(val runs: List<ScenarioRun>)

@Serializable
data class ScenarioRun(
    val seed: Long,
    val state: String,
    val attempts: List<RunAttempt>,
)

@Serializable
data class RunAttempt(
    val executionId: String,
    val attempt: Int,
    val outcome: AttemptOutcome,
)

@Serializable
sealed interface AttemptOutcome {
    val label: String

    /** Its execution has not ended yet. */
    @Serializable
    @SerialName("carried")
    data object Carried : AttemptOutcome {
        override val label get() = "carried"
    }

    @Serializable
    @SerialName("succeeded")
    data object Succeeded : AttemptOutcome {
        override val label get() = "succeeded"
    }

    @Serializable
    @SerialName("failed")
    data class Failed(
        val reason: String,
        val message: String = "",
    ) : AttemptOutcome {
        override val label get() = "failed"
    }

    @Serializable
    @SerialName("cancelled")
    data object Cancelled : AttemptOutcome {
        override val label get() = "cancelled"
    }
}

/**
 * One launcher process, with what the server asked the platform for: a core for each run it
 * carries, memory for all of them and the JVM, and a time limit.
 */
@Serializable
data class Execution(
    val id: String,
    val experimentId: String,
    val attempt: Int,
    val cores: Int,
    val memoryRequestMb: Int,
    val timeLimitSeconds: Int,
    val unitCount: Int,
    val estimatedMakespanSeconds: Double,
    val createdAt: String,
    val phase: ExecutionPhase,
)

@Serializable
sealed interface ExecutionPhase {
    @Serializable
    @SerialName("queued")
    data object Queued : ExecutionPhase

    @Serializable
    @SerialName("submitted")
    data class Submitted(val submittedAt: String) : ExecutionPhase

    @Serializable
    @SerialName("running")
    data class Running(val startedAt: String) : ExecutionPhase

    @Serializable
    @SerialName("ended")
    data class Ended(
        val state: String,
        val settledAt: String,
        val reason: String,
        val message: String = "",
    ) : ExecutionPhase
}

@Serializable
data class ExecutionDetail(
    val execution: Execution,
    val units: List<CarriedUnit>,
)

@Serializable
data class CarriedUnit(
    val scenarioIndex: Int,
    val seed: Long,
    val estimatedSeconds: Double,
    val estimatedPeakMemoryMb: Double,
    val outcome: AttemptOutcome,
)

@Serializable
data class Capacity(
    val totalCores: Int,
    val allocatedCores: Int,
    val totalMemoryMb: Double,
    val allocatedMemoryMb: Double,
    val slotCores: Int,
    val slotMemoryMb: Double,
)

@Serializable
data class LibraryTrace(
    val id: String,
    val slug: String,
    val access: String,
)

@Serializable
private data class ProjectSummary(
    val id: String,
    val name: String,
)

@Serializable
private data class ProjectRequest(val name: String)

@Serializable
private data class Page<T>(
    val items: List<T>,
    val total: Long,
)

@Serializable
private data class CreateExperimentRequest(
    val projectId: String,
    val name: String,
    val spec: JsonElement,
)

@Serializable
private data class TraceRegistration(
    val kind: String,
    val name: String,
    val files: List<TableFile>,
)

@Serializable
private data class TableFile(
    val table: String,
    val sizeBytes: Long,
)

@Serializable
private data class RegisteredTrace(
    val trace: LibraryTrace,
    val uploads: List<UploadSlot>,
)

@Serializable
private data class UploadSlot(
    val table: String,
    val parts: List<UploadPart>,
    val direct: Boolean,
)

/** A stretch of a table's file. A relative [url] is a path on the server. */
@Serializable
private data class UploadPart(
    val url: String,
    val offset: Long,
    val length: Long,
)
