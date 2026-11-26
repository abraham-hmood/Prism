package com.prism.desktop

import com.prism.launcher.PrismSettings
import com.prism.launcher.quant.LittleBitTraining
import com.prism.launcher.quant.PrismQuantizer
import java.io.File

/**
 * LittleBit / LittleBit-2 quantisation-aware training from the console.
 *
 * THE PANEL IS THE WRONG PLACE FOR A JOB THIS LONG. The Quantize page starts the same trainer, but a
 * run measured in hours is one the user leaves, and leaving a window open for it -- or having a page
 * that only reports while it is visible -- is exactly what the other console commands exist to
 * avoid. Both paths call the same [LittleBitTraining] and [PrismQuantizer] code, so a model trained
 * here is the model the page would have produced.
 *
 * ## Two halves, deliberately separate
 *
 * `train` runs [LittleBitTraining.run] and then grafts the checkpoint it wrote onto the base GGUF.
 * `graft` does only the graft, for a checkpoint trained elsewhere (the published LittleBit releases)
 * or for a run whose grafting failed after the training succeeded; retraining to recover from that
 * would throw away hours of work.
 *
 * ## Why the graft is not optional
 *
 * The trainer writes factors, not a model: a safetensors checkpoint of U/V sign bits and scales.
 * [PrismQuantizer.importLittleBit] is what puts those into a GGUF's tensors and marks their type, so
 * a checkpoint on its own is not something any loader can run. That is why `train` reports success
 * only after the graft has finished.
 */
object DesktopLittleBit {

    fun run(args: List<String>) {
        when (args.firstOrNull()?.lowercase()) {
            "train" -> train(args.drop(1))
            "graft" -> graft(args.drop(1))
            else -> usage()
        }
    }

    private fun usage() {
        println("  littlebit train <model.gguf> [--parent DIR] [--distill] [--dataset DIR]")
        println("                  [--steps N] [--seq N] [--bpw B] [--itq N] [--out DIR] [--device cpu]")
        println("  littlebit graft <model.gguf> <checkpoint|folder> [--out FILE]")
        println()
        println("  train distils the model being quantised, so --parent defaults to the full-precision")
        println("  folder found for it; --distill needs no dataset. Both finish by grafting the trained")
        println("  checkpoint onto the base GGUF, because a checkpoint alone is not a runnable model.")
        println()
    }

    private fun train(args: List<String>) {
        val (positional, flags) = split(args)
        val file = positional.firstOrNull()?.let { File(it) } ?: return usage()
        if (!file.isFile) {
            println("  " + file.absolutePath + " is not a file.")
            println()
            return
        }

        val bpw = flags["bpw"]?.toDoubleOrNull() ?: PrismSettings.getLittleBitBpw()
        val itq = flags["itq"]?.toIntOrNull() ?: PrismSettings.getLittleBitItqIterations()
        val dataset = flags["dataset"].orEmpty()
        // A run with neither a dataset nor the flag is a distillation run: that is the mode that
        // needs nothing but the model, and it is the one the panel's checkbox means.
        val distill = flags.containsKey("distill") || dataset.isBlank()
        val output = flags["out"]?.let { File(it) } ?: File(file.parentFile, "littlebit-training")
        val options = LittleBitTraining.Options(
            baseGguf = file.absolutePath,
            outputDirectory = output.absolutePath,
            dataset = dataset,
            distill = distill,
            bpw = bpw,
            itq = itq,
            steps = flags["steps"]?.toIntOrNull() ?: LittleBitTraining.defaultSteps(bpw),
            seq = flags["seq"]?.toIntOrNull() ?: 128,
            device = flags["device"] ?: "cpu",
        )

        println("  source     " + file.absolutePath)
        println("  teacher    " + (flags["parent"] ?: LittleBitTraining.teacherFor(file.absolutePath)).ifBlank { "not found" })
        println("  output     " + output.absolutePath)
        println("  mode       " + if (distill) "distillation from the active model" else "dataset " + dataset)
        println("  budget     " + options.steps + " steps, " + bpw + " bits/weight, ITQ " + itq)
        println()
        println("  " + LittleBitTraining.buildCommand(options).joinToString(" "))
        println()

        // The reader is what makes this usable from a terminal: the trainer's own lines appear as
        // they are printed, and the parsed position adds the elapsed time and ETA the raw line does
        // not. Deduplicated on the step rather than the text, or the one-second ticker would print
        // the same step a minute's worth of times.
        var lastKey = ""
        val outcome = LittleBitTraining.run(
            options = options,
            onLine = { line -> if (line.isNotBlank()) println("  | " + line) },
            onProgress = { progress ->
                val key = progress.phase + "/" + progress.unit + "/" + progress.step + "/" + progress.steps
                if (key != lastKey) {
                    lastKey = key
                    println("  > " + progress.describe())
                }
            },
        )
        println()
        if (!outcome.started) {
            println("  FAILED: " + outcome.message)
            println()
            return
        }

        val checkpoint = File(output, "littlebit.safetensors")
        if (!checkpoint.isFile) {
            println("  Training finished, but " + checkpoint.absolutePath + " was not written.")
            println()
            return
        }
        graft(listOf(file.absolutePath, checkpoint.absolutePath))
    }

    private fun graft(args: List<String>) {
        val (positional, flags) = split(args)
        val base = positional.getOrNull(0)?.let { File(it) }
        val checkpoint = positional.getOrNull(1)?.let { File(it) }
        if (base == null || checkpoint == null) return usage()
        if (!base.isFile) {
            println("  " + base.absolutePath + " is not a file.")
            println()
            return
        }

        // A folder is what a published release looks like (229 shards, in the Qwen3.8 case), and
        // what the trainer's output folder looks like when only its checkpoint is wanted.
        val shards = if (checkpoint.isDirectory) {
            listOf(File(checkpoint, "littlebit.safetensors")).filter { it.isFile }
                .ifEmpty {
                    checkpoint.listFiles { entry -> entry.isFile && entry.name.endsWith(".safetensors", true) }
                        ?.sortedBy { it.name }
                        .orEmpty()
                }
        } else {
            listOf(checkpoint)
        }
        if (shards.isEmpty()) {
            println("  No .safetensors checkpoint in " + checkpoint.absolutePath)
            println()
            return
        }

        val destination = flags["out"]?.let { File(it) }
            ?: File(base.parentFile, base.nameWithoutExtension + "-LittleBit-trained.gguf")
        println("  base       " + base.absolutePath)
        println("  checkpoint " + shards.joinToString(", ") { it.name })
        println("  output     " + destination.absolutePath)
        println()

        val started = System.currentTimeMillis()
        val problem = PrismQuantizer.importLittleBit(base, shards, destination)
        if (problem != null) {
            println("  FAILED: " + problem)
            println()
            return
        }
        println("  done       " + (System.currentTimeMillis() - started) / 1000 + " s")
        println("  result     " + destination.absolutePath)
        println("  size       " + (destination.length() / (1024 * 1024)) + " MB")

        // Listed in the models page, the same way the panel registers what it writes.
        val path = destination.absolutePath
        PrismSettings.removeImportedModel(path)
        PrismSettings.addImportedModel(
            PrismSettings.ImportedModel(
                path = path,
                displayName = destination.nameWithoutExtension + " (LittleBit trained)",
                type = PrismSettings.MODEL_TYPE_TEXT,
            )
        )
        println()
    }

    /** `--flag value` pairs and the positional arguments, in the order they were given. */
    private fun split(args: List<String>): Pair<List<String>, Map<String, String>> {
        val positional = ArrayList<String>()
        val flags = HashMap<String, String>()
        var index = 0
        while (index < args.size) {
            val arg = args[index]
            if (arg.startsWith("--")) {
                val name = arg.removePrefix("--")
                val next = args.getOrNull(index + 1)
                if (next != null && !next.startsWith("--")) {
                    flags[name] = next
                    index += 2
                } else {
                    flags[name] = "true"
                    index += 1
                }
            } else {
                positional += arg
                index += 1
            }
        }
        return positional to flags
    }
}
