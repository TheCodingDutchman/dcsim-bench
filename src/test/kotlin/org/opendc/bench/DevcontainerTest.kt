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

package org.opendc.bench

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/** A devcontainer file cannot include another one, so this test keeps the configuration for Podman in step with the one for Docker. */
class DevcontainerTest {
    private val docker = configuration(".devcontainer/devcontainer.json")
    private val podman = configuration(".devcontainer/podman/devcontainer.json")

    @Test
    fun `the configuration for Podman differs from the one for Docker only in what Podman needs`() {
        val onlyForPodman = setOf("containerUser", "updateRemoteUserUID", "runArgs")
        val namedApart = setOf("name", "build")

        assertEquals(onlyForPodman, podman.keys - docker.keys)
        assertEquals(docker - namedApart, podman - namedApart - onlyForPodman)
    }

    private fun configuration(file: String): JsonObject {
        val withoutComments = Files.readAllLines(Path.of(file)).filterNot { it.trimStart().startsWith("//") }
        return Json.parseToJsonElement(withoutComments.joinToString("\n")).jsonObject
    }
}
