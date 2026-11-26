package com.prism.launcher.conversion

import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The conversion engine on a checkpoint shaped like a transformer block.
 *
 * These are not plan assertions. Every test opens the bytes the engine wrote and checks the tensor
 * table: the FFN channel count after structured pruning, the q/kv head counts after attention
 * compression, the factor tensors after low-rank factorization, the expert/router tensors after
 * each MoE method, and one compiled mask for every one of Prism's attention mechanisms.
 */
class ConversionEngineTest {

    private lateinit var root: File

    @BeforeTest
    fun setUp() {
        root = File(System.getProperty("java.io.tmpdir"), "prism-conversion-${System.nanoTime()}")
        root.mkdirs()
    }

    @AfterTest
    fun tearDown() {
        root.deleteRecursively()
    }

    // ── Compression ─────────────────────────────────────────────────────────────────────────────

    @Test
    fun `structured pruning shrinks gate up and down together`() {
        val source = modelFile("structured.safetensors")
        val destination = File(root, "structured.out.safetensors")

        val outcome = ConversionEngine.convert(
            source,
            destination,
            ConversionRequest(compression = "structured", modality = "TEXT"),
        )

        val output = read(destination)
        assertEquals(listOf(14, 8), output.shape("model.layers.0.mlp.gate_proj.weight"))
        assertEquals(listOf(14, 8), output.shape("model.layers.0.mlp.up_proj.weight"))
        assertEquals(listOf(8, 14), output.shape("model.layers.0.mlp.down_proj.weight"))
        assertEquals(listOf(14), output.shape("model.layers.0.mlp.gate_proj.bias"))
        assertEquals(listOf(14), output.shape("model.layers.0.mlp.up_proj.bias"))
        assertTrue(outcome.details.any { it.contains("kept 14/16 FFN channels") }, outcome.details.toString())
        assertEquals("tensor-rewrite-v1", output.metadata("prism_conversion"))
        assertTrue(destination.length() > 0)
    }

    @Test
    fun `attention compression removes whole q kv heads and their output columns`() {
        val source = modelFile("attention.safetensors")
        val destination = File(root, "attention.out.safetensors")

        val outcome = ConversionEngine.convert(
            source,
            destination,
            ConversionRequest(compression = "attention", modality = "TEXT"),
        )

        val output = read(destination)
        assertEquals(listOf(14, 8), output.shape("model.layers.0.self_attn.q_proj.weight"))
        assertEquals(listOf(14, 8), output.shape("model.layers.0.self_attn.k_proj.weight"))
        assertEquals(listOf(14, 8), output.shape("model.layers.0.self_attn.v_proj.weight"))
        assertEquals(listOf(8, 14), output.shape("model.layers.0.self_attn.o_proj.weight"))
        assertEquals(listOf(14), output.shape("model.layers.0.self_attn.q_proj.bias"))
        assertTrue(outcome.details.any { it.contains("kept 7/8 q heads") }, outcome.details.toString())
    }

    @Test
    fun `attention compression prunes grouped-query heads by kv group`() {
        val source = modelFile("gqa.safetensors", kvHeads = 4)
        val destination = File(root, "gqa.out.safetensors")

        val outcome = ConversionEngine.convert(
            source,
            destination,
            ConversionRequest(compression = "attention", modality = "TEXT"),
        )

        val output = read(destination)
        assertEquals(listOf(12, 8), output.shape("model.layers.0.self_attn.q_proj.weight"))
        assertEquals(listOf(6, 8), output.shape("model.layers.0.self_attn.k_proj.weight"))
        assertEquals(listOf(6, 8), output.shape("model.layers.0.self_attn.v_proj.weight"))
        assertEquals(listOf(8, 12), output.shape("model.layers.0.self_attn.o_proj.weight"))
        assertTrue(outcome.details.any { it.contains("kept 6/8 q heads") }, outcome.details.toString())
    }

    @Test
    fun `low-rank factorization writes real factors and removes the dense matrix`() {
        val source = modelFile("low-rank.safetensors")
        val destination = File(root, "low-rank.out.safetensors")

        ConversionEngine.convert(
            source,
            destination,
            ConversionRequest(compression = "low-rank", modality = "TEXT"),
        )

        val output = read(destination)
        assertFalse(output.names.contains("model.layers.0.self_attn.q_proj.weight"))
        assertEquals(listOf(2, 8), output.shape("model.layers.0.self_attn.q_proj.weight.lora_a"))
        assertEquals(listOf(16, 2), output.shape("model.layers.0.self_attn.q_proj.weight.lora_b"))
        assertEquals(listOf(16), output.shape("model.layers.0.self_attn.q_proj.bias"))
        assertEquals("low-rank", output.metadata("prism_compression"))
        assertTrue(
            output.floats("model.layers.0.self_attn.q_proj.weight.lora_a").any { it != 0f } &&
                output.floats("model.layers.0.self_attn.q_proj.weight.lora_b").any { it != 0f },
            "the factors are empty",
        )
    }

    // ── Forced MoE ─────────────────────────────────────────────────────────────────────────────

    @Test
    fun `all four forced MoE methods write experts and a router`() {
        for (method in listOf("cmoe", "tomoe", "mlpmoe", "g-moeification")) {
            val source = modelFile("moe-$method.safetensors")
            val destination = File(root, "moe-$method.out.safetensors")

            val outcome = ConversionEngine.convert(
                source,
                destination,
                ConversionRequest(moe = method, modality = "TEXT"),
            )

            val output = read(destination)
            assertFalse(
                output.names.contains("model.layers.0.mlp.up_proj.weight"),
                "$method left the dense up projection in place",
            )
            val experts = output.names.filter { it.contains(".moe.experts.") }
            assertTrue(experts.isNotEmpty(), "$method wrote no routed experts")
            val router = output.shape("model.layers.0.mlp.moe.router.weight")
            assertTrue(router.size == 2 && router[0] >= 2, "$method router has shape ${router.toList()}")
            val hasShared = output.names.any { it.contains(".moe.shared.") }
            if (method == "mlpmoe" || method == "tomoe") {
                assertFalse(hasShared, "$method should be entirely routed")
            } else {
                assertTrue(hasShared, "$method should keep a shared expert")
            }
            assertTrue(outcome.details.any { it.contains(method) }, outcome.details.toString())
        }
    }

    // ── Forced attention windows ───────────────────────────────────────────────────────────────

    @Test
    fun `every attention mechanism compiles a mask tensor`() {
        val source = modelFile("masks.safetensors")
        val mechanisms = listOf(
            "sliding-tile", "ditfastattn", "ab-attention", "bsa", "svoo", "calibatt",
            "freeswim", "plain-sw-sinks", "mixture-spans", "swa-adaptation", "shifted-window",
            "diagonal-vertical", "early-attentive", "gaussian", "windowed-sink", "joint-sparse",
            "causal-sw", "wand", "depth-structured", "deformable-local", "region-partition",
            "swin", "pseudo-shift",
        )

        for (mechanism in mechanisms) {
            val destination = File(root, "mask-$mechanism.safetensors")
            val inputs = inputsFor(mechanism, source)
            val outcome = ConversionEngine.convert(
                source,
                destination,
                ConversionRequest(
                    attention = mechanism,
                    attentionInputs = inputs,
                    modality = "IMAGE",
                ),
            )

            val output = read(destination)
            assertEquals(listOf(8, 8), output.shape("model.layers.0.self_attn.prism_attention_mask"))
            assertEquals(
                listOf(8, 8),
                output.shape("model.layers.1.self_attn.prism_attention_mask"),
                "$mechanism did not write a second-layer mask",
            )
            val mask = output.bytes("model.layers.1.self_attn.prism_attention_mask")
            assertTrue(mask.any { it.toInt() == 1 }, "$mechanism produced an empty mask")
            assertTrue(mask.all { it.toInt() == 0 || it.toInt() == 1 }, "$mechanism produced non-binary bytes")
            assertTrue(outcome.details.any { it.contains(mechanism) }, outcome.details.toString())
        }
    }

    @Test
    fun `invalid attention inputs are refused before a file is written`() {
        val source = modelFile("invalid-masks.safetensors")
        val destination = File(root, "invalid-masks.out.safetensors")
        val problems = ConversionEngine.validate(
            ConversionRequest(
                attention = "ab-attention",
                attentionInputs = mapOf(
                    "window_tokens" to "0",
                    "full_attention_every_n_layers" to "0",
                    "block_size" to "0",
                    "top_k_blocks" to "-1",
                    "sink_blocks" to "-1",
                ),
            ),
        )
        assertTrue(problems.size >= 5, "not every invalid field was refused: $problems")

        val error = runCatching {
            ConversionEngine.convert(
                source,
                destination,
                ConversionRequest(
                    attention = "ab-attention",
                    attentionInputs = mapOf(
                        "window_tokens" to "8",
                        "full_attention_every_n_layers" to "2",
                        "block_size" to "0",
                    ),
                ),
            )
        }.exceptionOrNull()
        assertTrue(error is IOException, "an invalid block size was not refused")
        assertFalse(destination.exists(), "a refused conversion still wrote a file")
    }

    @Test
    fun `a non-safetensors checkpoint is refused instead of receiving a plan`() {
        val source = File(root, "model.gguf").apply { writeBytes(ByteArray(64) { it.toByte() }) }
        val destination = File(root, "model.out.safetensors")

        val error = runCatching {
            ConversionEngine.convert(
                source,
                destination,
                ConversionRequest(compression = "structured", modality = "TEXT"),
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IOException)
        assertTrue(error.message.orEmpty().contains("safetensors"), error.message.orEmpty())
        assertFalse(destination.exists(), "the refused checkpoint left an output file")
    }

    // ── Helpers ────────────────────────────────────────────────────────────────────────────────

    private class Spec(val name: String, val shape: List<Int>, val values: FloatArray)

    private class Output(
        val entries: Map<String, Safetensors.Tensor>,
        val file: File,
        val header: Safetensors.Header,
    ) {
        val names: Set<String> get() = entries.keys

        fun shape(name: String): List<Int> =
            entries[name]?.shape?.toList() ?: fail("missing tensor $name")

        fun bytes(name: String): ByteArray {
            val tensor = entries[name] ?: fail("missing tensor $name")
            val all = file.readBytes()
            return all.copyOfRange(tensor.begin.toInt(), tensor.end.toInt())
        }

        fun floats(name: String): FloatArray =
            Safetensors.readAll(file, entries[name] ?: fail("missing tensor $name"))

        fun metadata(key: String): String = header.metadata.optString(key)
    }

    private fun modelFile(name: String, kvHeads: Int = 8): File {
        val file = File(root, name)
        val specs = mutableListOf<Spec>()
        for (layer in 0..1) {
            val prefix = "model.layers.$layer"
            val attention = "$prefix.self_attn"
            specs += matrix("$attention.q_proj.weight", 16, 8, seed = layer * 101 + 1)
            specs += matrix("$attention.k_proj.weight", kvHeads * 2, 8, seed = layer * 101 + 2)
            specs += matrix("$attention.v_proj.weight", kvHeads * 2, 8, seed = layer * 101 + 3)
            specs += matrix("$attention.o_proj.weight", 8, 16, seed = layer * 101 + 4)
            specs += vector("$attention.q_proj.bias", 16, seed = layer * 101 + 5)
            specs += vector("$attention.k_proj.bias", kvHeads * 2, seed = layer * 101 + 6)
            specs += vector("$attention.v_proj.bias", kvHeads * 2, seed = layer * 101 + 7)

            val mlp = "$prefix.mlp"
            specs += matrix("$mlp.gate_proj.weight", 16, 8, seed = layer * 101 + 8)
            specs += matrix("$mlp.up_proj.weight", 16, 8, seed = layer * 101 + 9)
            specs += matrix("$mlp.down_proj.weight", 8, 16, seed = layer * 101 + 10)
            specs += vector("$mlp.gate_proj.bias", 16, seed = layer * 101 + 11)
            specs += vector("$mlp.up_proj.bias", 16, seed = layer * 101 + 12)
            specs += vector("$mlp.down_proj.bias", 8, seed = layer * 101 + 13)
        }
        write(file, specs, mapOf("num_attention_heads" to "8", "format" to "pt"))
        return file
    }

    private fun matrix(name: String, rows: Int, cols: Int, seed: Int): Spec =
        Spec(name, listOf(rows, cols), FloatArray(rows * cols) { index ->
            ((index * 13 + seed * 7) % 29 - 14) / 14f
        })

    private fun vector(name: String, size: Int, seed: Int): Spec =
        Spec(name, listOf(size), FloatArray(size) { index ->
            ((index * 5 + seed * 3) % 17 - 8) / 8f
        })

    private fun write(file: File, specs: List<Spec>, metadata: Map<String, String>) {
        val encoded = specs.map { spec ->
            spec to ByteBuffer.allocate(spec.values.size * 4)
                .order(ByteOrder.LITTLE_ENDIAN)
                .apply { spec.values.forEach { putFloat(it) } }
                .array()
        }
        val header = JSONObject().apply {
            put("__metadata__", JSONObject().apply {
                metadata.forEach { (key, value) -> put(key, value) }
            })
            var offset = 0L
            for ((spec, bytes) in encoded) {
                put(spec.name, JSONObject().apply {
                    put("dtype", "F32")
                    put("shape", JSONArray(spec.shape.map { it.toLong() }))
                    put("data_offsets", JSONArray(listOf(offset, offset + bytes.size)))
                })
                offset += bytes.size
            }
        }
        val text = StringBuilder(header.toString())
        while ((text.length + 8) % 8 != 0) text.append(' ')
        val headerBytes = text.toString().toByteArray(Charsets.UTF_8)
        file.parentFile?.mkdirs()
        file.outputStream().use { out ->
            out.write(
                ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                    .putLong(headerBytes.size.toLong()).array(),
            )
            out.write(headerBytes)
            encoded.forEach { out.write(it.second) }
        }
    }

    private fun read(file: File): Output {
        val header = Safetensors.readHeader(file)
        return Output(header.byName, file, header)
    }

    private fun inputsFor(mechanism: String, teacher: File): Map<String, String> = buildMap {
        put("window_tokens", "8")
        put("full_attention_every_n_layers", "2")
        when (mechanism) {
            "sliding-tile" -> {
                put("tile_size", "4")
                put("tile_stride", "2")
                put("sink_tokens", "2")
            }
            "ditfastattn" -> {
                put("sparsity_threshold", "0.1")
                put("calibration_samples", "2")
                put("residual_cache_steps", "2")
            }
            "ab-attention", "bsa" -> {
                put("block_size", "4")
                put("top_k_blocks", "2")
                put("sink_blocks", "0")
            }
            "svoo" -> {
                put("sparsity_ratio", "0.5")
                put("cluster_count", "2")
                put("calibration_samples", "2")
            }
            "calibatt" -> {
                put("calibration_samples", "2")
                put("sparsity_threshold", "0.1")
                put("sink_tokens", "2")
            }
            "freeswim" -> {
                put("cache_steps", "2")
                put("local_scale", "1")
                put("sink_tokens", "2")
            }
            "plain-sw-sinks", "windowed-sink", "causal-sw" -> put("sink_tokens", "2")
            "mixture-spans" -> {
                put("span_rules", "0.25,0.5")
                put("sink_tokens", "2")
                put("density_target", "0.5")
            }
            "swa-adaptation" -> {
                put("adaptation_layers", "1")
                put("density_target", "0.5")
                put("calibration_samples", "2")
            }
            "shifted-window", "swin" -> put("shift_tokens", "2")
            "diagonal-vertical" -> {
                put("diagonal_stride", "2")
                put("vertical_stride", "2")
            }
            "early-attentive" -> {
                put("sparsity_threshold", "0.1")
                put("warmup_steps", "1")
                put("min_window", "2")
            }
            "gaussian" -> {
                put("sigma", "1")
                put("residual_weight", "0.1")
                put("kernel_radius", "1")
            }
            "joint-sparse" -> {
                put("block_size", "4")
                put("top_k_blocks", "2")
            }
            "wand" -> {
                put("teacher_path", teacher.absolutePath)
                put("distill_steps", "2")
                put("temperature", "2")
            }
            "depth-structured" -> {
                put("window_scales", "1,2")
                put("recurrent_steps", "2")
            }
            "deformable-local" -> {
                put("neighbors", "2")
                put("offset_radius", "1")
            }
            "region-partition" -> {
                put("region_size", "4")
                put("overlap_tokens", "1")
            }
            "pseudo-shift" -> {
                put("shift_tokens", "2")
                put("blend_ratio", "0.5")
            }
        }
    }
}
