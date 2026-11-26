package com.prism.launcher.malscan

import com.prism.launcher.virtualapp.DexFile

/**
 * A Dalvik disassembler that prints smali.
 *
 * Every opcode and every instruction format in the Dalvik specification is decoded here (including
 * the three payload pseudo-instructions), so a method prints whole rather than stopping at the first
 * thing a narrower decoder did not know. Registers print as `vN` rather than smali's `pN` aliases --
 * the meaning is identical and the alias needs the method's parameter count at every line.
 *
 * Two jobs: printing methods for a person or the AI to read, and [instructions], which the analyzer
 * walks to see what each method calls and which strings it loads.
 */
object Smali {

    /** One decoded instruction. [index] is the pool index it references, or -1. */
    class Instruction(
        val address: Int,
        val opcode: Int,
        val name: String,
        val format: String,
        val units: Int,
        val index: Int,
        val text: String,
    )

    private class Op(val name: String, val format: String, val ref: Ref = Ref.NONE)

    private enum class Ref { NONE, STRING, TYPE, FIELD, METHOD, CALL_SITE, METHOD_HANDLE, PROTO }

    private val OPS = arrayOfNulls<Op>(256).also { t ->
        fun op(code: Int, name: String, format: String, ref: Ref = Ref.NONE) { t[code] = Op(name, format, ref) }
        op(0x00, "nop", "10x")
        op(0x01, "move", "12x"); op(0x02, "move/from16", "22x"); op(0x03, "move/16", "32x")
        op(0x04, "move-wide", "12x"); op(0x05, "move-wide/from16", "22x"); op(0x06, "move-wide/16", "32x")
        op(0x07, "move-object", "12x"); op(0x08, "move-object/from16", "22x"); op(0x09, "move-object/16", "32x")
        op(0x0a, "move-result", "11x"); op(0x0b, "move-result-wide", "11x")
        op(0x0c, "move-result-object", "11x"); op(0x0d, "move-exception", "11x")
        op(0x0e, "return-void", "10x"); op(0x0f, "return", "11x")
        op(0x10, "return-wide", "11x"); op(0x11, "return-object", "11x")
        op(0x12, "const/4", "11n"); op(0x13, "const/16", "21s"); op(0x14, "const", "31i")
        op(0x15, "const/high16", "21h"); op(0x16, "const-wide/16", "21s"); op(0x17, "const-wide/32", "31i")
        op(0x18, "const-wide", "51l"); op(0x19, "const-wide/high16", "21h")
        op(0x1a, "const-string", "21c", Ref.STRING); op(0x1b, "const-string/jumbo", "31c", Ref.STRING)
        op(0x1c, "const-class", "21c", Ref.TYPE)
        op(0x1d, "monitor-enter", "11x"); op(0x1e, "monitor-exit", "11x")
        op(0x1f, "check-cast", "21c", Ref.TYPE); op(0x20, "instance-of", "22c", Ref.TYPE)
        op(0x21, "array-length", "12x"); op(0x22, "new-instance", "21c", Ref.TYPE)
        op(0x23, "new-array", "22c", Ref.TYPE); op(0x24, "filled-new-array", "35c", Ref.TYPE)
        op(0x25, "filled-new-array/range", "3rc", Ref.TYPE); op(0x26, "fill-array-data", "31t")
        op(0x27, "throw", "11x"); op(0x28, "goto", "10t"); op(0x29, "goto/16", "20t"); op(0x2a, "goto/32", "30t")
        op(0x2b, "packed-switch", "31t"); op(0x2c, "sparse-switch", "31t")
        listOf("cmpl-float", "cmpg-float", "cmpl-double", "cmpg-double", "cmp-long")
            .forEachIndexed { i, n -> op(0x2d + i, n, "23x") }
        listOf("if-eq", "if-ne", "if-lt", "if-ge", "if-gt", "if-le")
            .forEachIndexed { i, n -> op(0x32 + i, n, "22t") }
        listOf("if-eqz", "if-nez", "if-ltz", "if-gez", "if-gtz", "if-lez")
            .forEachIndexed { i, n -> op(0x38 + i, n, "21t") }
        val kinds = listOf("", "-wide", "-object", "-boolean", "-byte", "-char", "-short")
        kinds.forEachIndexed { i, k -> op(0x44 + i, "aget$k", "23x"); op(0x4b + i, "aput$k", "23x") }
        kinds.forEachIndexed { i, k -> op(0x52 + i, "iget$k", "22c", Ref.FIELD); op(0x59 + i, "iput$k", "22c", Ref.FIELD) }
        kinds.forEachIndexed { i, k -> op(0x60 + i, "sget$k", "21c", Ref.FIELD); op(0x67 + i, "sput$k", "21c", Ref.FIELD) }
        listOf("invoke-virtual", "invoke-super", "invoke-direct", "invoke-static", "invoke-interface")
            .forEachIndexed { i, n -> op(0x6e + i, n, "35c", Ref.METHOD); op(0x74 + i, "$n/range", "3rc", Ref.METHOD) }
        listOf(
            "neg-int", "not-int", "neg-long", "not-long", "neg-float", "neg-double", "int-to-long",
            "int-to-float", "int-to-double", "long-to-int", "long-to-float", "long-to-double",
            "float-to-int", "float-to-long", "float-to-double", "double-to-int", "double-to-long",
            "double-to-float", "int-to-byte", "int-to-char", "int-to-short",
        ).forEachIndexed { i, n -> op(0x7b + i, n, "12x") }
        val binops = listOf(
            "add-int", "sub-int", "mul-int", "div-int", "rem-int", "and-int", "or-int", "xor-int",
            "shl-int", "shr-int", "ushr-int", "add-long", "sub-long", "mul-long", "div-long", "rem-long",
            "and-long", "or-long", "xor-long", "shl-long", "shr-long", "ushr-long", "add-float",
            "sub-float", "mul-float", "div-float", "rem-float", "add-double", "sub-double", "mul-double",
            "div-double", "rem-double",
        )
        binops.forEachIndexed { i, n -> op(0x90 + i, n, "23x"); op(0xb0 + i, "$n/2addr", "12x") }
        listOf("add-int/lit16", "rsub-int", "mul-int/lit16", "div-int/lit16", "rem-int/lit16",
            "and-int/lit16", "or-int/lit16", "xor-int/lit16")
            .forEachIndexed { i, n -> op(0xd0 + i, n, "22s") }
        listOf("add-int/lit8", "rsub-int/lit8", "mul-int/lit8", "div-int/lit8", "rem-int/lit8",
            "and-int/lit8", "or-int/lit8", "xor-int/lit8", "shl-int/lit8", "shr-int/lit8", "ushr-int/lit8")
            .forEachIndexed { i, n -> op(0xd8 + i, n, "22b") }
        op(0xfa, "invoke-polymorphic", "45cc", Ref.METHOD); op(0xfb, "invoke-polymorphic/range", "4rcc", Ref.METHOD)
        op(0xfc, "invoke-custom", "35c", Ref.CALL_SITE); op(0xfd, "invoke-custom/range", "3rc", Ref.CALL_SITE)
        op(0xfe, "const-method-handle", "21c", Ref.METHOD_HANDLE); op(0xff, "const-method-type", "21c", Ref.PROTO)
    }

    private val SIZES = mapOf(
        "10x" to 1, "12x" to 1, "11n" to 1, "11x" to 1, "10t" to 1, "20t" to 2, "22x" to 2, "21t" to 2,
        "21s" to 2, "21h" to 2, "21c" to 2, "23x" to 2, "22b" to 2, "22t" to 2, "22s" to 2, "22c" to 2,
        "32x" to 3, "30t" to 3, "31t" to 3, "31i" to 3, "31c" to 3, "35c" to 3, "3rc" to 3,
        "45cc" to 4, "4rcc" to 4, "51l" to 5,
    )

    /** Decodes a method's whole body. Stops (rather than throwing) at anything malformed. */
    fun instructions(dex: DexFile, code: DexFile.Code): List<Instruction> {
        val units = code.instructions
        val out = ArrayList<Instruction>()
        var pc = 0
        fun u(i: Int): Int = if (i < units.size) units[i].toInt() and 0xFFFF else 0
        while (pc < units.size) {
            val unit = u(pc)
            val opcode = unit and 0xFF
            // Payload pseudo-instructions live in the instruction stream behind a nop.
            if (opcode == 0x00 && unit != 0) {
                val payloadUnits = when (unit) {
                    0x0100 -> u(pc + 1) * 2 + 4
                    0x0200 -> u(pc + 1) * 4 + 2
                    0x0300 -> {
                        val width = u(pc + 1)
                        val size = u(pc + 2).toLong() or (u(pc + 3).toLong() shl 16)
                        ((size * width + 1) / 2 + 4).toInt()
                    }
                    else -> 1
                }
                val kind = when (unit) { 0x0100 -> ".packed-switch"; 0x0200 -> ".sparse-switch"; 0x0300 -> ".array-data"; else -> "nop" }
                out += Instruction(pc, 0, kind, "payload", payloadUnits.coerceAtLeast(1), -1, "$kind  # ${payloadUnits} units")
                pc += payloadUnits.coerceAtLeast(1)
                continue
            }
            val op = OPS[opcode]
            if (op == null) {
                out += Instruction(pc, opcode, "unused-%02x".format(opcode), "10x", 1, -1, "# unused opcode 0x%02x".format(opcode))
                pc += 1
                continue
            }
            val size = SIZES[op.format] ?: 1
            if (pc + size > units.size) break
            val a4 = (unit shr 8) and 0x0F
            val b4 = (unit shr 12) and 0x0F
            val aa = (unit shr 8) and 0xFF
            var index = -1
            val operands: String = when (op.format) {
                "10x" -> ""
                "12x" -> "v$a4, v$b4"
                "11n" -> "v$a4, ${signed4(b4)}"
                "11x" -> "v$aa"
                "10t" -> label(pc + aa.toByte().toInt())
                "20t" -> label(pc + u(pc + 1).toShort().toInt())
                "22x" -> "v$aa, v${u(pc + 1)}"
                "21t" -> "v$aa, ${label(pc + u(pc + 1).toShort().toInt())}"
                "21s" -> "v$aa, ${u(pc + 1).toShort()}"
                "21h" -> if (opcode == 0x15) "v$aa, 0x${Integer.toHexString(u(pc + 1) shl 16)}"
                         else "v$aa, 0x${java.lang.Long.toHexString(u(pc + 1).toLong() shl 48)}L"
                "21c" -> { index = u(pc + 1); "v$aa, ${ref(dex, op.ref, index)}" }
                "23x" -> "v$aa, v${u(pc + 1) and 0xFF}, v${(u(pc + 1) shr 8) and 0xFF}"
                "22b" -> "v$aa, v${u(pc + 1) and 0xFF}, ${((u(pc + 1) shr 8) and 0xFF).toByte()}"
                "22t" -> "v$a4, v$b4, ${label(pc + u(pc + 1).toShort().toInt())}"
                "22s" -> "v$a4, v$b4, ${u(pc + 1).toShort()}"
                "22c" -> { index = u(pc + 1); "v$a4, v$b4, ${ref(dex, op.ref, index)}" }
                "32x" -> "v${u(pc + 1)}, v${u(pc + 2)}"
                "30t" -> label(pc + (u(pc + 1) or (u(pc + 2) shl 16)))
                "31t" -> "v$aa, ${label(pc + (u(pc + 1) or (u(pc + 2) shl 16)))}"
                "31i" -> "v$aa, ${u(pc + 1) or (u(pc + 2) shl 16)}"
                "31c" -> { index = u(pc + 1) or (u(pc + 2) shl 16); "v$aa, ${ref(dex, op.ref, index)}" }
                "35c", "45cc" -> {
                    index = u(pc + 1)
                    val count = b4
                    val regs = listOf(u(pc + 2) and 0xF, (u(pc + 2) shr 4) and 0xF, (u(pc + 2) shr 8) and 0xF, (u(pc + 2) shr 12) and 0xF, a4)
                        .take(count).joinToString(", ") { "v$it" }
                    "{$regs}, ${ref(dex, op.ref, index)}"
                }
                "3rc", "4rcc" -> {
                    index = u(pc + 1)
                    val first = u(pc + 2)
                    val regs = if (aa == 0) "" else "v$first .. v${first + aa - 1}"
                    "{$regs}, ${ref(dex, op.ref, index)}"
                }
                "51l" -> {
                    var value = 0L
                    for (i in 0 until 4) value = value or (u(pc + 1 + i).toLong() shl (16 * i))
                    "v$aa, ${value}L"
                }
                else -> ""
            }
            out += Instruction(pc, opcode, op.name, op.format, size, index, if (operands.isEmpty()) op.name else "${op.name} $operands")
            pc += size
        }
        return out
    }

    /**
     * Walks a method's instructions without printing them: [visit] gets each opcode and the pool index
     * it references (-1 for none). The quick scan reads every method of every app through this, so it
     * builds no strings at all.
     */
    fun walk(code: DexFile.Code, visit: (opcode: Int, index: Int) -> Unit) {
        val units = code.instructions
        var pc = 0
        fun u(i: Int): Int = if (i < units.size) units[i].toInt() and 0xFFFF else 0
        while (pc < units.size) {
            val unit = u(pc)
            val opcode = unit and 0xFF
            if (opcode == 0x00 && unit != 0) {
                val payload = when (unit) {
                    0x0100 -> u(pc + 1) * 2 + 4
                    0x0200 -> u(pc + 1) * 4 + 2
                    0x0300 -> ((u(pc + 2).toLong() or (u(pc + 3).toLong() shl 16)) * u(pc + 1) + 1).div(2).toInt() + 4
                    else -> 1
                }
                pc += payload.coerceAtLeast(1)
                continue
            }
            val op = OPS[opcode]
            val size = if (op == null) 1 else SIZES[op.format] ?: 1
            if (pc + size > units.size) return
            val index = when (op?.format) {
                "21c", "22c", "35c", "3rc", "45cc", "4rcc" -> u(pc + 1)
                "31c" -> u(pc + 1) or (u(pc + 2) shl 16)
                else -> -1
            }
            visit(opcode, index)
            pc += size
        }
    }

    fun isInvokeOpcode(opcode: Int): Boolean = opcode in 0x6e..0x72 || opcode in 0x74..0x78 || opcode == 0xfa || opcode == 0xfb

    fun isConstStringOpcode(opcode: Int): Boolean = opcode == 0x1a || opcode == 0x1b

    /** Whether this instruction is a method call, for the analyzer. */
    fun isInvoke(instruction: Instruction): Boolean =
        instruction.opcode in 0x6e..0x72 || instruction.opcode in 0x74..0x78 ||
            instruction.opcode == 0xfa || instruction.opcode == 0xfb

    fun isConstString(instruction: Instruction): Boolean = instruction.opcode == 0x1a || instruction.opcode == 0x1b

    /** One method, printed as smali. */
    fun method(dex: DexFile, owner: DexFile.ClassDef, method: DexFile.EncodedMethod, maxLines: Int = 400): String = buildString {
        append(".method ").append(flags(method.accessFlags)).append(method.ref.name).append(method.descriptor()).append('\n')
        append("    # in ").append(owner.descriptor).append('\n')
        val code = method.code
        if (code == null) {
            append("    # no code (abstract or native)\n")
        } else {
            append("    .registers ").append(code.registers).append('\n')
            val decoded = instructions(dex, code)
            decoded.take(maxLines).forEach { append("    ").append(it.text).append("    # @").append(it.address).append('\n') }
            if (decoded.size > maxLines) append("    # … ${decoded.size - maxLines} more instructions\n")
        }
        append(".end method\n")
    }

    fun methodRefText(ref: DexFile.MethodRef): String =
        ref.definingClass + "->" + ref.name + "(" + ref.proto.parameters.joinToString("") + ")" + ref.proto.returnType

    private fun ref(dex: DexFile, kind: Ref, index: Int): String = runCatching {
        when (kind) {
            Ref.STRING -> "\"" + escape(dex.strings[index]) + "\""
            Ref.TYPE -> dex.typeNames[index]
            Ref.FIELD -> dex.fields[index].let { it.definingClass + "->" + it.name + ":" + it.type }
            Ref.METHOD -> methodRefText(dex.methods[index])
            Ref.CALL_SITE -> "call_site_$index"
            Ref.METHOD_HANDLE -> "method_handle_$index"
            Ref.PROTO -> "proto_$index"
            Ref.NONE -> "#$index"
        }
    }.getOrElse { "<bad index $index>" }

    private fun escape(text: String): String {
        val trimmed = if (text.length > 160) text.substring(0, 160) + "…" else text
        return buildString {
            trimmed.forEach { c ->
                when {
                    c == '"' -> append("\\\"")
                    c == '\\' -> append("\\\\")
                    c == '\n' -> append("\\n")
                    c.code < 0x20 || c.code in 0x7f..0x9f -> append("\\u%04x".format(c.code))
                    else -> append(c)
                }
            }
        }
    }

    private fun signed4(v: Int): Int = if (v and 0x8 != 0) v - 16 else v

    private fun label(address: Int): String = ":addr_$address"

    private fun flags(access: Int): String = buildString {
        if (access and 0x1 != 0) append("public ")
        if (access and 0x2 != 0) append("private ")
        if (access and 0x4 != 0) append("protected ")
        if (access and 0x8 != 0) append("static ")
        if (access and 0x10 != 0) append("final ")
        if (access and 0x20 != 0) append("synchronized ")
        if (access and 0x100 != 0) append("native ")
        if (access and 0x400 != 0) append("abstract ")
        if (access and 0x10000 != 0) append("constructor ")
    }
}
