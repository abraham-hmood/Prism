package com.prism.launcher.quant

import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The shard-aware half of LittleBit importing.
 *
 * A published checkpoint is a repository, not a file: the Qwen3.8 LittleBit repos name 229 shards in
 * `model.safetensors.index.json` and hold 4,640 tensors across them. These tests use the same layout at a
 * size that fits in a temporary folder, because what can go wrong is not the reading of the weights -- that
 * is the native importer's job -- but the bookkeeping around them: which shards the checkpoint consists of,
 * which are still downloading, what precision and scope the repo records, and whether a folder is a
 * checkpoint at all rather than the full-precision model it was made from.
 */
class LittleBitCheckpointTest {

    private lateinit var root: File

    @BeforeTest
    fun setUp() {
        root = File(System.getProperty("java.io.tmpdir"), "prism-lb-" + System.nanoTime())
        root.mkdirs()
    }

    @AfterTest
    fun tearDown() {
        root.deleteRecursively()
    }

    /** A safetensors file whose header says whether it carries a LittleBit factor. */
    private fun shard(name: String, littleBit: Boolean) {
        val tensor = if (littleBit) "model.language_model.layers.0.mlp.up_proj.U_packed" else
            "model.language_model.layers.0.mlp.up_proj.weight"
        val header = """{"$tensor":{"dtype":"BF16","shape":[1,1],"data_offsets":[0,2]}}""".toByteArray()
        File(root, name).outputStream().use { out ->
            var length = header.size.toLong()
            val little = ByteArray(8)
            for (i in 0 until 8) {
                little[i] = (length and 0xFF).toByte()
                length = length shr 8
            }
            out.write(little)
            out.write(header)
        }
    }

    private fun index(shards: List<String>) {
        val map = shards.joinToString(",") { "\"tensor.$it\":\"$it\"" }
        File(root, "model.safetensors.index.json").writeText("""{"weight_map":{$map}}""")
    }

    private fun metadata(scope: String = "decoder_mlp", bits: Double = 0.1) {
        File(root, "littlebit_test.json").writeText(
            """
            {
              "quantization": {"scope": "$scope", "eff_bit": $bits, "use_itq": true, "itq_n_iter": 50, "min_split_dim": 8},
              "provenance": {"model_id": "orcarouter/Qwen3.8-27B-Uncensored"}
            }
            """.trimIndent()
        )
    }

    @Test
    fun an_unfinished_download_is_named_not_guessed() {
        val names = listOf("model-00000.safetensors", "model-00001.safetensors", "model-00002.safetensors")
        index(names)
        shard(names[0], littleBit = true)
        shard(names[1], littleBit = false)

        val repo = assertNotNull(LittleBitCheckpoint.scan(root), "the folder is a checkpoint repository")
        assertEquals(3, repo.expected.size)
        assertEquals(2, repo.shards.size)
        assertEquals(listOf(names[2]), repo.missing)
        assertTrue(!repo.complete)
        val problem = assertNotNull(repo.problem())
        assertTrue(problem.contains("2 of 3 shards"), problem)
        assertTrue(problem.contains(names[2]), problem)
    }

    @Test
    fun a_complete_repo_reports_the_precision_and_scope_it_was_encoded_at() {
        val names = listOf("model-00000.safetensors", "model-00001.safetensors")
        index(names)
        names.forEach { shard(it, littleBit = it == names[0]) }
        metadata()

        val repo = assertNotNull(LittleBitCheckpoint.scan(root))
        assertTrue(repo.complete)
        assertNull(repo.problem(), "a complete checkpoint applies")
        assertEquals("decoder_mlp", repo.scope)
        assertEquals(0.1, repo.bitsPerWeight, 0.0001)
        assertEquals(50, repo.itqIterations)
        assertEquals("orcarouter/Qwen3.8-27B-Uncensored", repo.baseModel)
        val described = repo.describe()
        assertTrue(described.contains("2 of 2 shards"), described)
        assertTrue(described.contains("0.10 bit"), described)
        assertTrue(described.contains("decoder MLP only"), described)
        assertTrue(described.contains("Joint-ITQ 50"), described)
    }

    @Test
    fun the_full_precision_model_is_refused_with_the_reason() {
        val names = listOf("model-00000.safetensors")
        index(names)
        shard(names[0], littleBit = false)

        val repo = assertNotNull(LittleBitCheckpoint.scan(root))
        assertTrue(repo.complete)
        val problem = assertNotNull(repo.problem())
        assertTrue(problem.contains("FULL-PRECISION"), problem)
    }

    @Test
    fun a_single_file_checkpoint_needs_no_index() {
        shard("littlebit.safetensors", littleBit = true)

        val repo = assertNotNull(LittleBitCheckpoint.scan(root))
        assertTrue(repo.single)
        assertEquals(1, repo.shards.size)
        assertTrue(repo.complete)
        assertNull(repo.problem())
    }
}
