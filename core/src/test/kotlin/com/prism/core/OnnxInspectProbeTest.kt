package com.prism.core

import ai.onnxruntime.NodeInfo
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import kotlin.test.Test

/**
 * Prints every input and output of each `.onnx` file under PRISM_ONNX_INSPECT (a folder), with
 * shapes and types, plus custom metadata. A research probe: it only reads; skipped without the env.
 */
class OnnxInspectProbeTest {
    @Test
    fun inspect() {
        val root = System.getenv("PRISM_ONNX_INSPECT")?.let(::File)?.takeIf { it.isDirectory } ?: return
        val env = OrtEnvironment.getEnvironment()
        root.walkTopDown().filter { it.isFile && it.name.endsWith(".onnx") }.sortedBy { it.path }.forEach { file ->
            println("=== ${file.relativeTo(root)} (${file.length() / 1_048_576} MB)")
            runCatching {
                env.createSession(file.absolutePath, OrtSession.SessionOptions().apply {
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.NO_OPT)
                }).use { s ->
                    fun show(kind: String, m: Map<String, NodeInfo>) = m.forEach { (k, v) -> println("  $kind $k : ${v.info}") }
                    show("in ", s.inputInfo)
                    show("out", s.outputInfo)
                    s.metadata.customMetadata.forEach { (k, v) -> println("  meta $k = ${v.take(300)}") }
                }
            }.onFailure { println("  FAILED: ${it.message?.take(400)}") }
        }
    }
}
