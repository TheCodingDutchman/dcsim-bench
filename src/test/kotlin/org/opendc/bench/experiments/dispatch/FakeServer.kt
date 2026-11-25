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

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.opendc.sdk.model.experiment.ExperimentSpec
import org.opendc.sdk.model.experiment.expand
import org.opendc.sdk.model.serialization.SdkJson
import java.net.InetSocketAddress
import java.util.UUID

/**
 * The parts of an OpenDC server's API that a dispatch uses, answered in the shapes the real server
 * answers in. Time passes one step each time a project's experiments are listed: a submitted
 * experiment is queued, then running, then ended.
 */
class FakeServer(
    private val token: String? = null,
    private val signedUploads: Boolean = false,
    private val administrator: Boolean = true,
    private val refuses: Set<String> = emptySet(),
    private val outOfMemoryAttempts: Int = 0,
) : AutoCloseable {
    private class Trace(val id: String, val slug: String, val sizes: Map<String, Long>) {
        val bytes = sizes.mapValues { ByteArray(it.value.toInt()) }
        val received = sizes.mapValues { 0L }.toMutableMap()
        var finished = false
    }

    private class Experiment(val id: String, val projectId: String, val name: String, val spec: JsonElement) {
        val scenarios = SdkJson.json.decodeFromJsonElement(ExperimentSpec.serializer(), spec).expand()
        var state = "draft"
        val executions = mutableListOf<String>()
    }

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val projects = mutableMapOf<String, String>()
    private val traces = mutableMapOf<String, Trace>()
    private val experiments = linkedMapOf<String, Experiment>()

    val url: String get() = "http://127.0.0.1:${server.address.port}"

    var created = 0
    val held: List<String> get() = experiments.values.map { it.name }
    val uploaded: List<String> get() = traces.values.filter { it.finished }.map { it.slug }

    init {
        server.createContext("/") { exchange ->
            try {
                handle(exchange)
            } catch (e: Exception) {
                answer(exchange, 500, problem(500, e.toString()))
            }
        }
        server.start()
    }

    override fun close() = server.stop(0)

    private fun handle(exchange: HttpExchange) {
        val method = exchange.requestMethod
        val path = exchange.requestURI.path
        val query = exchange.requestURI.query.orEmpty()
        val credentials = exchange.requestHeaders.getFirst("Authorization")

        val signedUrlPart = Regex("/storage/([^/]+)/([^/]+)/(\\d+)").matchEntire(path)
        if (signedUrlPart != null) {
            if (credentials != null) {
                return answer(exchange, 403, problem(403, "signed URLs take no credentials"))
            }
            val (id, table, offset) = signedUrlPart.destructured
            val bytes = exchange.requestBody.readBytes()
            val trace = traces.getValue(id)
            bytes.copyInto(trace.bytes.getValue(table), offset.toInt())
            trace.received[table] = trace.received.getValue(table) + bytes.size
            return answer(exchange, 200, "")
        }

        if (token != null && credentials != "Bearer $token") {
            return answer(exchange, 401, problem(401, "Sign in"))
        }

        val api = path.removePrefix("/api/v1/")
        when {
            method == "GET" && api == "projects" -> answer(exchange, 200, projectList())
            method == "POST" && api == "projects" -> {
                val id = UUID.randomUUID().toString()
                projects[id] = body(exchange).jsonObject.string("name")
                answer(
                    exchange,
                    201,
                    buildJsonObject {
                        put("id", id)
                        put("name", projects.getValue(id))
                    },
                )
            }

            method == "GET" && api == "traces" -> answer(exchange, 200, traceList())
            method == "POST" && api == "traces" -> answer(exchange, 201, register(body(exchange).jsonObject))
            method == "PUT" && api.matches(Regex("traces/[^/]+/tables/[^/]+")) -> {
                val (_, id, _, table) = api.split("/")
                val trace = traces.getValue(id)
                val bytes = exchange.requestBody.readBytes()
                bytes.copyInto(trace.bytes.getValue(table))
                trace.received[table] = bytes.size.toLong()
                answer(exchange, 204, "")
            }
            method == "POST" && api.matches(Regex("traces/[^/]+/complete")) -> {
                val trace = traces.getValue(api.split("/")[1])
                if (trace.received != trace.sizes) {
                    return answer(exchange, 409, problem(409, "The bytes for some tables never arrived"))
                }
                trace.finished = true
                answer(exchange, 200, traceJson(trace))
            }

            method == "GET" && api == "experiments" -> answer(exchange, 200, experimentPage(query))
            method == "POST" && api == "experiments" -> {
                val request = body(exchange).jsonObject
                val experiment =
                    Experiment(UUID.randomUUID().toString(), request.string("projectId"), request.string("name"), request.getValue("spec"))
                experiments[experiment.id] = experiment
                created += 1
                answer(exchange, 201, experimentJson(experiment))
            }
            method == "GET" && api.matches(Regex("experiments/[^/]+")) -> {
                val experiment = experiments[api.split("/")[1]] ?: return answer(exchange, 404, problem(404, "Experiment not found"))
                answer(exchange, 200, experimentJson(experiment))
            }
            method == "DELETE" && api.matches(Regex("experiments/[^/]+")) -> {
                experiments.remove(api.split("/")[1])
                answer(exchange, 204, "")
            }
            method == "POST" && api.matches(Regex("experiments/[^/]+/submit")) -> submit(exchange, experiments.getValue(api.split("/")[1]))
            method == "GET" && api.matches(Regex("experiments/[^/]+/scenarios/\\d+")) -> {
                val (_, id, _, index) = api.split("/")
                answer(exchange, 200, scenarioJson(experiments.getValue(id), index.toInt()))
            }

            api.startsWith("admin/") && !administrator -> answer(exchange, 403, problem(403, "Administrators only"))
            method == "GET" && api == "admin/capacity" -> answer(exchange, 200, capacityJson())
            method == "GET" && api == "admin/executions" -> answer(exchange, 200, livePage())
            method == "GET" && api.matches(Regex("admin/executions/[^/]+")) -> answer(exchange, 200, executionDetail(api.split("/")[2]))

            else -> answer(exchange, 404, problem(404, "No $method $path here"))
        }
    }

    private fun register(request: JsonObject): JsonElement {
        val sizes =
            request.getValue("files").jsonArray.map {
                it.jsonObject
            }.associate { it.string("table") to it.getValue("sizeBytes").jsonPrimitive.long }
        val trace = Trace(UUID.randomUUID().toString(), "me/${request.string("name")}", sizes)
        traces[trace.id] = trace

        return buildJsonObject {
            put("trace", traceJson(trace))
            putJsonArray("uploads") {
                for ((table, size) in sizes) {
                    add(
                        buildJsonObject {
                            put("table", table)
                            put("direct", signedUploads)
                            putJsonArray("parts") {
                                if (signedUploads) {
                                    val half = size / 2
                                    add(part("$url/storage/${trace.id}/$table/0", 0, half))
                                    add(part("$url/storage/${trace.id}/$table/$half", half, size - half))
                                } else {
                                    add(part("api/v1/traces/${trace.id}/tables/$table", 0, size))
                                }
                            }
                        },
                    )
                }
            }
        }
    }

    private fun part(
        url: String,
        offset: Long,
        length: Long,
    ) = buildJsonObject {
        put("url", url)
        put("offset", offset)
        put("length", length)
    }

    private fun submit(
        exchange: HttpExchange,
        experiment: Experiment,
    ) {
        if (experiment.name in refuses) {
            return answer(exchange, 400, problem(400, "Some scenarios cannot run on this deployment", "Scenario 0 needs about 99999 MB"))
        }

        experiment.state = "queued"
        repeat(outOfMemoryAttempts + 1) { experiment.executions += UUID.randomUUID().toString() }
        answer(exchange, 200, experimentJson(experiment))
    }

    private fun projectList() =
        JsonArray(
            projects.map { (id, name) ->
                buildJsonObject {
                    put("id", id)
                    put("name", name)
                }
            },
        )

    private fun traceList() = JsonArray(traces.values.filter { it.finished }.map(::traceJson))

    private fun traceJson(trace: Trace) =
        buildJsonObject {
            put("id", trace.id)
            put("slug", trace.slug)
            put("kind", "workload")
            put("access", "owned")
            put("sizeBytes", trace.sizes.values.sum())
        }

    private fun experimentPage(query: String): JsonElement {
        val parameters = query.split("&").associate { it.substringBefore("=") to it.substringAfter("=") }
        val listed = experiments.values.filter { it.projectId == parameters.getValue("project") }

        val page = listed.drop(parameters.getValue("offset").toInt()).take(parameters.getValue("limit").toInt())
        val answer =
            buildJsonObject {
                put("items", JsonArray(page.map(::experimentJson)))
                put("total", listed.size)
            }

        for (experiment in listed) {
            experiment.state =
                when (experiment.state) {
                    "queued" -> "running"
                    "running" -> "succeeded"
                    else -> experiment.state
                }
        }
        return answer
    }

    private fun experimentJson(experiment: Experiment) =
        buildJsonObject {
            put("id", experiment.id)
            put("projectId", experiment.projectId)
            put("name", experiment.name)
            put("state", experiment.state)
            put("scenarioCount", experiment.scenarios.distinctBy { it.id }.size)
            put("spec", experiment.spec)
            put("specHash", "hash")
            putJsonObject("estimate") {
                put("scenarioCount", experiment.scenarios.distinctBy { it.id }.size)
                put("estimatedSimulationSeconds", experiment.scenarios.size * 2.5)
                put("estimatedBudgetSeconds", experiment.scenarios.size * 2.5)
            }
            if (experiment.state != "draft") {
                put("submittedAt", "2026-11-24T10:00:00Z")
            }
        }

    private fun scenarioJson(
        experiment: Experiment,
        index: Int,
    ) = buildJsonObject {
        putJsonObject("status") { put("scenarioIndex", index) }
        putJsonArray("runs") {
            for (scenario in experiment.scenarios.filter { it.id == index }) {
                add(
                    buildJsonObject {
                        put("seed", scenario.seed)
                        put("state", if (experiment.state == "succeeded") "succeeded" else "running")
                        putJsonArray("attempts") {
                            experiment.executions.forEachIndexed { attempt, execution ->
                                add(
                                    buildJsonObject {
                                        put("executionId", execution)
                                        put("attempt", attempt + 1)
                                        put("outcome", outcome(experiment, attempt))
                                    },
                                )
                            }
                        }
                        put("files", buildJsonArray {})
                    },
                )
            }
        }
    }

    private fun outcome(
        experiment: Experiment,
        attempt: Int,
    ) = buildJsonObject {
        when {
            attempt < experiment.executions.lastIndex -> {
                put("type", "failed")
                put("reason", "oom")
                put("message", "ran out of heap, at 64 MB")
            }
            experiment.state == "succeeded" -> put("type", "succeeded")
            else -> put("type", "carried")
        }
    }

    private fun capacityJson() =
        buildJsonObject {
            put("dispatcher", "local")
            put("totalCores", 4)
            put("allocatedCores", experiments.values.count { it.state == "running" } * 2)
            put("totalMemoryMb", 8192.0)
            put("allocatedMemoryMb", experiments.values.count { it.state == "running" } * 512.0)
            put("slotCores", 4)
            put("slotMemoryMb", 8192.0)
            putJsonObject("slotTimeCap") { put("type", "unlimited") }
        }

    private fun livePage(): JsonElement {
        val live = experiments.values.filter { it.state == "running" }.map { executionJson(it, it.executions.lastIndex) }
        return buildJsonObject {
            put("items", JsonArray(live))
            put("total", live.size)
        }
    }

    private fun executionDetail(id: String): JsonElement {
        val experiment = experiments.values.first { id in it.executions }
        val attempt = experiment.executions.indexOf(id)

        return buildJsonObject {
            put("execution", executionJson(experiment, attempt))
            putJsonArray("units") {
                for (scenario in experiment.scenarios) {
                    add(
                        buildJsonObject {
                            put("scenarioIndex", scenario.id)
                            put("seed", scenario.seed)
                            put("estimatedSeconds", 3.0)
                            put("estimatedPeakMemoryMb", 100.0 * (1 shl attempt))
                            put("outcome", outcome(experiment, attempt))
                        },
                    )
                }
            }
            put("retryableUnits", 0)
        }
    }

    private fun executionJson(
        experiment: Experiment,
        attempt: Int,
    ) = buildJsonObject {
        put("id", experiment.executions[attempt])
        put("experimentId", experiment.id)
        put("experimentName", experiment.name)
        put("attempt", attempt + 1)
        put("cores", experiment.scenarios.size)
        put("memoryRequestMb", 256 + experiment.scenarios.size * 100 * (1 shl attempt))
        put("timeLimitSeconds", 40)
        put("unitCount", experiment.scenarios.size)
        put("estimatedMakespanSeconds", 3.0)
        put("createdAt", "2026-11-24T10:00:0${attempt}Z")
        putJsonObject("phase") {
            val ended = attempt < experiment.executions.lastIndex || experiment.state == "succeeded"
            if (ended) {
                put("type", "ended")
                put("state", if (attempt < experiment.executions.lastIndex) "failed" else "succeeded")
                put("settledAt", "2026-11-24T10:01:0${attempt}Z")
                put("reason", if (attempt < experiment.executions.lastIndex) "oom" else "ok")
                put("message", "")
            } else {
                put("type", "running")
                put("startedAt", "2026-11-24T10:00:3${attempt}Z")
                put("elapsedSeconds", 1.0)
                put("straggler", false)
            }
        }
    }

    private fun problem(
        status: Int,
        title: String,
        vararg issues: String,
    ) = buildJsonObject {
        put("status", status)
        put("title", title)
        putJsonArray("issues") {
            issues.forEach {
                add(
                    buildJsonObject {
                        put("path", "")
                        put("message", it)
                    },
                )
            }
        }
    }

    private fun body(exchange: HttpExchange): JsonElement =
        SdkJson.json.parseToJsonElement(
            exchange.requestBody.readBytes().decodeToString(),
        )

    private fun answer(
        exchange: HttpExchange,
        status: Int,
        body: Any,
    ) {
        val bytes = body.toString().toByteArray()
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    private fun JsonObject.string(key: String): String = getValue(key).jsonPrimitive.content
}
