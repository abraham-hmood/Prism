package com.prism.launcher.circuits

/**
 * A real RV32I core for programmable parts whose type names RISC-V.
 *
 * [RiscVAssembler] turns RISC-V assembly (the base integer instruction set, ABI register names,
 * labels and the usual pseudo-instructions) into machine words; [RiscVMachine] executes them on 32
 * registers and a small RAM. Writes to the display port at [RiscVMachine.OUT_PORT] are the program's
 * output -- what the connected display shows as "what the processor is processing".
 *
 * Supported: LUI AUIPC JAL JALR BEQ BNE BLT BGE BLTU BGEU LB LH LW LBU LHU SB SH SW ADDI SLTI SLTIU
 * XORI ORI ANDI SLLI SRLI SRAI ADD SUB SLL SLT SLTU XOR SRL SRA OR AND ECALL EBREAK FENCE; pseudo
 * NOP LI LA MV NOT NEG J JR RET CALL BEQZ BNEZ BLEZ BGEZ BLTZ BGTZ BGT BLE BGTU BLEU SEQZ SNEZ.
 */
class RiscVProgram(val words: IntArray, val source: List<String>, val labels: Map<String, Int>)

object RiscVAssembler {

    private val abi = mapOf(
        "zero" to 0, "ra" to 1, "sp" to 2, "gp" to 3, "tp" to 4, "t0" to 5, "t1" to 6, "t2" to 7,
        "s0" to 8, "fp" to 8, "s1" to 9, "a0" to 10, "a1" to 11, "a2" to 12, "a3" to 13, "a4" to 14,
        "a5" to 15, "a6" to 16, "a7" to 17, "s2" to 18, "s3" to 19, "s4" to 20, "s5" to 21, "s6" to 22,
        "s7" to 23, "s8" to 24, "s9" to 25, "s10" to 26, "s11" to 27, "t3" to 28, "t4" to 29, "t5" to 30, "t6" to 31,
    )

    fun reg(name: String): Int {
        val n = name.trim().lowercase()
        abi[n]?.let { return it }
        require(n.startsWith("x")) { "Unknown register \"$name\"" }
        return n.substring(1).toIntOrNull()?.takeIf { it in 0..31 } ?: throw IllegalArgumentException("Unknown register \"$name\"")
    }

    private fun clean(line: String): String = line.substringBefore('#').substringBefore("//").substringBefore(';').trim()

    private data class Line(val op: String, val args: List<String>, val text: String)

    /** Expands pseudo-instructions so every line is one real instruction (LI may become two). */
    private fun expand(op: String, a: List<String>, text: String): List<Line> = when (op) {
        "nop" -> listOf(Line("addi", listOf("x0", "x0", "0"), text))
        "mv" -> listOf(Line("addi", listOf(a[0], a[1], "0"), text))
        "not" -> listOf(Line("xori", listOf(a[0], a[1], "-1"), text))
        "neg" -> listOf(Line("sub", listOf(a[0], "x0", a[1]), text))
        "j" -> listOf(Line("jal", listOf("x0", a[0]), text))
        "jr" -> listOf(Line("jalr", listOf("x0", a[0], "0"), text))
        "ret" -> listOf(Line("jalr", listOf("x0", "ra", "0"), text))
        "call" -> listOf(Line("jal", listOf("ra", a[0]), text))
        "beqz" -> listOf(Line("beq", listOf(a[0], "x0", a[1]), text))
        "bnez" -> listOf(Line("bne", listOf(a[0], "x0", a[1]), text))
        "blez" -> listOf(Line("bge", listOf("x0", a[0], a[1]), text))
        "bgez" -> listOf(Line("bge", listOf(a[0], "x0", a[1]), text))
        "bltz" -> listOf(Line("blt", listOf(a[0], "x0", a[1]), text))
        "bgtz" -> listOf(Line("blt", listOf("x0", a[0], a[1]), text))
        "bgt" -> listOf(Line("blt", listOf(a[1], a[0], a[2]), text))
        "ble" -> listOf(Line("bge", listOf(a[1], a[0], a[2]), text))
        "bgtu" -> listOf(Line("bltu", listOf(a[1], a[0], a[2]), text))
        "bleu" -> listOf(Line("bgeu", listOf(a[1], a[0], a[2]), text))
        "seqz" -> listOf(Line("sltiu", listOf(a[0], a[1], "1"), text))
        "snez" -> listOf(Line("sltu", listOf(a[0], "x0", a[1]), text))
        "li", "la" -> {
            val v = if (op == "la") null else parseInt(a[1])
            if (v != null && v in -2048..2047) listOf(Line("addi", listOf(a[0], "x0", a[1]), text))
            else listOf(Line("lui", listOf(a[0], "%hi(${a[1]})"), text), Line("addi", listOf(a[0], a[0], "%lo(${a[1]})"), text))
        }
        else -> listOf(Line(op, a, text))
    }

    private fun parseInt(text: String): Int? {
        val t = text.trim().lowercase()
        return when {
            t.startsWith("-0x") -> -(t.substring(3).toLong(16).toInt())
            t.startsWith("0x") -> t.substring(2).toLong(16).toInt()
            t.startsWith("0b") -> t.substring(2).toLong(2).toInt()
            t.startsWith("'") && t.endsWith("'") && t.length == 3 -> t[1].code
            else -> t.toLongOrNull()?.toInt()
        }
    }

    fun assemble(source: String): RiscVProgram {
        val lines = mutableListOf<Line>()
        val labels = HashMap<String, Int>()
        source.lines().forEach { raw ->
            var line = clean(raw)
            while (line.contains(':')) {
                val label = line.substringBefore(':').trim()
                require(label.matches(Regex("[A-Za-z_.][A-Za-z0-9_.]*"))) { "Bad label \"$label\"" }
                labels[label] = lines.size * 4
                line = line.substringAfter(':').trim()
            }
            if (line.isEmpty() || line.startsWith(".")) return@forEach
            val op = line.substringBefore(' ').substringBefore('\t').lowercase()
            val args = line.substring(op.length).split(',').map { it.trim() }.filter { it.isNotEmpty() }
            lines += expand(op, args, line)
        }
        fun value(text: String, pc: Int, relative: Boolean): Int {
            val t = text.trim()
            if (t.startsWith("%hi(")) {
                val v = value(t.removePrefix("%hi(").removeSuffix(")"), pc, false)
                return (v + 0x800) ushr 12
            }
            if (t.startsWith("%lo(")) {
                val v = value(t.removePrefix("%lo(").removeSuffix(")"), pc, false)
                return (v shl 20) shr 20
            }
            parseInt(t)?.let { return it }
            val target = labels[t] ?: throw IllegalArgumentException("Unknown label or number \"$t\"")
            return if (relative) target - pc else target
        }
        val words = IntArray(lines.size)
        lines.forEachIndexed { i, l ->
            val pc = i * 4
            val a = l.args
            fun r(k: Int) = reg(a[k])
            fun imm(k: Int, relative: Boolean = false) = value(a[k], pc, relative)
            fun mem(k: Int): Pair<Int, Int> {
                val m = Regex("(-?[^()]*)\\((\\w+)\\)").find(a[k]) ?: throw IllegalArgumentException("Expected offset(reg) in \"${l.text}\"")
                val off = m.groupValues[1].ifBlank { "0" }
                return value(off, pc, false) to reg(m.groupValues[2])
            }
            words[i] = try {
                when (l.op) {
                    "lui" -> u(0x37, r(0), imm(1))
                    "auipc" -> u(0x17, r(0), imm(1))
                    "jal" -> if (a.size == 1) j(1, imm(0, true)) else j(r(0), imm(1, true))
                    "jalr" -> if (a.size == 2 && a[1].contains('(')) mem(1).let { (o, b) -> iType(0x67, 0, r(0), b, o) } else iType(0x67, 0, r(0), r(1), if (a.size > 2) imm(2) else 0)
                    "beq" -> b(0, r(0), r(1), imm(2, true)); "bne" -> b(1, r(0), r(1), imm(2, true))
                    "blt" -> b(4, r(0), r(1), imm(2, true)); "bge" -> b(5, r(0), r(1), imm(2, true))
                    "bltu" -> b(6, r(0), r(1), imm(2, true)); "bgeu" -> b(7, r(0), r(1), imm(2, true))
                    "lb" -> mem(1).let { (o, base) -> iType(0x03, 0, r(0), base, o) }
                    "lh" -> mem(1).let { (o, base) -> iType(0x03, 1, r(0), base, o) }
                    "lw" -> mem(1).let { (o, base) -> iType(0x03, 2, r(0), base, o) }
                    "lbu" -> mem(1).let { (o, base) -> iType(0x03, 4, r(0), base, o) }
                    "lhu" -> mem(1).let { (o, base) -> iType(0x03, 5, r(0), base, o) }
                    "sb" -> mem(1).let { (o, base) -> s(0, base, r(0), o) }
                    "sh" -> mem(1).let { (o, base) -> s(1, base, r(0), o) }
                    "sw" -> mem(1).let { (o, base) -> s(2, base, r(0), o) }
                    "addi" -> iType(0x13, 0, r(0), r(1), imm(2)); "slti" -> iType(0x13, 2, r(0), r(1), imm(2))
                    "sltiu" -> iType(0x13, 3, r(0), r(1), imm(2)); "xori" -> iType(0x13, 4, r(0), r(1), imm(2))
                    "ori" -> iType(0x13, 6, r(0), r(1), imm(2)); "andi" -> iType(0x13, 7, r(0), r(1), imm(2))
                    "slli" -> iType(0x13, 1, r(0), r(1), imm(2) and 31)
                    "srli" -> iType(0x13, 5, r(0), r(1), imm(2) and 31)
                    "srai" -> iType(0x13, 5, r(0), r(1), (imm(2) and 31) or 0x400)
                    "add" -> rr(0, 0, r(0), r(1), r(2)); "sub" -> rr(0, 0x20, r(0), r(1), r(2))
                    "sll" -> rr(1, 0, r(0), r(1), r(2)); "slt" -> rr(2, 0, r(0), r(1), r(2))
                    "sltu" -> rr(3, 0, r(0), r(1), r(2)); "xor" -> rr(4, 0, r(0), r(1), r(2))
                    "srl" -> rr(5, 0, r(0), r(1), r(2)); "sra" -> rr(5, 0x20, r(0), r(1), r(2))
                    "or" -> rr(6, 0, r(0), r(1), r(2)); "and" -> rr(7, 0, r(0), r(1), r(2))
                    "ecall" -> 0x00000073; "ebreak" -> 0x00100073; "fence" -> 0x0000000F
                    else -> throw IllegalArgumentException("Unknown instruction \"${l.op}\"")
                }
            } catch (e: IndexOutOfBoundsException) {
                throw IllegalArgumentException("Missing operand in \"${l.text}\"")
            }
        }
        return RiscVProgram(words, lines.map { it.text }, labels)
    }

    private fun u(op: Int, rd: Int, imm: Int) = (imm shl 12) or (rd shl 7) or op
    private fun iType(op: Int, f3: Int, rd: Int, rs1: Int, imm: Int) = ((imm and 0xFFF) shl 20) or (rs1 shl 15) or (f3 shl 12) or (rd shl 7) or op
    private fun rr(f3: Int, f7: Int, rd: Int, rs1: Int, rs2: Int) = (f7 shl 25) or (rs2 shl 20) or (rs1 shl 15) or (f3 shl 12) or (rd shl 7) or 0x33
    private fun s(f3: Int, rs1: Int, rs2: Int, imm: Int) =
        (((imm shr 5) and 0x7F) shl 25) or (rs2 shl 20) or (rs1 shl 15) or (f3 shl 12) or ((imm and 0x1F) shl 7) or 0x23
    private fun b(f3: Int, rs1: Int, rs2: Int, imm: Int) =
        (((imm shr 12) and 1) shl 31) or (((imm shr 5) and 0x3F) shl 25) or (rs2 shl 20) or (rs1 shl 15) or (f3 shl 12) or
            (((imm shr 1) and 0xF) shl 8) or (((imm shr 11) and 1) shl 7) or 0x63
    private fun j(rd: Int, imm: Int) =
        (((imm shr 20) and 1) shl 31) or (((imm shr 1) and 0x3FF) shl 21) or (((imm shr 11) and 1) shl 20) or
            (((imm shr 12) and 0xFF) shl 12) or (rd shl 7) or 0x6F
}

class RiscVMachine(val program: RiscVProgram, ramBytes: Int = 4096) {
    companion object {
        /** A store to this address is the program's output (what the display shows). */
        const val OUT_PORT = 0x10000000
        const val HISTORY = 16
    }

    val x = IntArray(32)
    var pc = 0
        private set
    var steps = 0L
        private set
    var halted = false
        private set
    val ram = ByteArray(ramBytes)
    val outputs = ArrayDeque<Int>()
    var outputCount = 0L
        private set
    var lastInstruction = ""
        private set

    init { x[2] = ramBytes - 16 }

    private fun load(addr: Int, size: Int, signed: Boolean): Int {
        val a = addr and (ram.size - 1)
        var v = 0
        for (i in 0 until size) v = v or ((ram[(a + i) and (ram.size - 1)].toInt() and 0xFF) shl (8 * i))
        return if (signed && size < 4) (v shl (32 - 8 * size)) shr (32 - 8 * size) else v
    }

    private fun store(addr: Int, size: Int, value: Int) {
        if (addr == OUT_PORT) {
            outputs.addLast(value)
            if (outputs.size > HISTORY) outputs.removeFirst()
            outputCount++
            return
        }
        val a = addr and (ram.size - 1)
        for (i in 0 until size) ram[(a + i) and (ram.size - 1)] = (value ushr (8 * i)).toByte()
    }

    /** Runs one instruction. Falling off the end of the program halts. */
    fun step() {
        if (halted) return
        val index = pc ushr 2
        if (pc and 3 != 0 || index >= program.words.size) { halted = true; return }
        val ins = program.words[index]
        lastInstruction = program.source.getOrElse(index) { "" }
        val op = ins and 0x7F
        val rd = (ins ushr 7) and 31
        val f3 = (ins ushr 12) and 7
        val rs1 = (ins ushr 15) and 31
        val rs2 = (ins ushr 20) and 31
        val f7 = ins ushr 25
        val immI = ins shr 20
        val immS = ((ins shr 25) shl 5) or ((ins ushr 7) and 31)
        val immB = ((ins shr 31) shl 12) or (((ins ushr 7) and 1) shl 11) or (((ins ushr 25) and 0x3F) shl 5) or (((ins ushr 8) and 0xF) shl 1)
        val immU = ins and 0xFFFFF000.toInt()
        val immJ = ((ins shr 31) shl 20) or (((ins ushr 12) and 0xFF) shl 12) or (((ins ushr 20) and 1) shl 11) or (((ins ushr 21) and 0x3FF) shl 1)
        val a = x[rs1]
        val bv = x[rs2]
        var next = pc + 4
        var result: Int? = null
        when (op) {
            0x37 -> result = immU
            0x17 -> result = pc + immU
            0x6F -> { result = pc + 4; next = pc + immJ }
            0x67 -> { result = pc + 4; next = (a + immI) and -2 }
            0x63 -> {
                val taken = when (f3) {
                    0 -> a == bv; 1 -> a != bv; 4 -> a < bv; 5 -> a >= bv
                    6 -> Integer.compareUnsigned(a, bv) < 0; 7 -> Integer.compareUnsigned(a, bv) >= 0
                    else -> false
                }
                if (taken) next = pc + immB
            }
            0x03 -> result = when (f3) {
                0 -> load(a + immI, 1, true); 1 -> load(a + immI, 2, true); 2 -> load(a + immI, 4, false)
                4 -> load(a + immI, 1, false); 5 -> load(a + immI, 2, false); else -> 0
            }
            0x23 -> store(a + immS, when (f3) { 0 -> 1; 1 -> 2; else -> 4 }, bv)
            0x13 -> result = when (f3) {
                0 -> a + immI; 2 -> if (a < immI) 1 else 0; 3 -> if (Integer.compareUnsigned(a, immI) < 0) 1 else 0
                4 -> a xor immI; 6 -> a or immI; 7 -> a and immI
                1 -> a shl (immI and 31)
                5 -> if ((immI shr 10) and 1 == 1) a shr (immI and 31) else a ushr (immI and 31)
                else -> 0
            }
            0x33 -> result = when (f3) {
                0 -> if (f7 == 0x20) a - bv else a + bv
                1 -> a shl (bv and 31); 2 -> if (a < bv) 1 else 0
                3 -> if (Integer.compareUnsigned(a, bv) < 0) 1 else 0
                4 -> a xor bv; 5 -> if (f7 == 0x20) a shr (bv and 31) else a ushr (bv and 31)
                6 -> a or bv; 7 -> a and bv; else -> 0
            }
            0x73 -> if (immI == 1) halted = true // EBREAK stops; ECALL is a no-op here.
            0x0F -> Unit
            else -> halted = true
        }
        if (result != null && rd != 0) x[rd] = result
        pc = next
        steps++
    }

    fun run(count: Long) { var n = count; while (n-- > 0 && !halted) step() }
}

/**
 * Programs advance with the simulation clock: a frame asks for "the state after N instructions",
 * and the machine continues from the previous frame instead of re-running from reset. A program
 * that halts restarts, so a finished computation loops on the display.
 */
object RiscVRuntime {
    private class Entry(val source: String, var machine: RiscVMachine, val program: RiscVProgram) {
        /** Clock steps at which the current run started (programs that halt start again). */
        var base = 0L
    }
    private val cache = HashMap<String, Entry>()
    private val failures = HashMap<String, Pair<String, String>>()

    fun stateAt(key: String, source: String, steps: Long): RiscVMachine? = synchronized(cache) {
        failures[key]?.let { (failed, _) -> if (failed == source) return null }
        var entry = cache[key]
        if (entry == null || entry.source != source) {
            val program = runCatching { RiscVAssembler.assemble(source) }.getOrElse {
                failures[key] = source to (it.message ?: "assembly failed")
                cache.remove(key)
                return null
            }
            failures.remove(key)
            entry = Entry(source, RiscVMachine(program), program).also { it.base = steps }
            cache[key] = entry
        }
        var local = steps - entry.base
        if (local < entry.machine.steps) {
            // The clock went back (a new session): start over.
            entry.machine = RiscVMachine(entry.program)
            entry.base = steps
            local = 0
        }
        val target = local.coerceAtMost(entry.machine.steps + 200_000)
        entry.machine.run(target - entry.machine.steps)
        if (entry.machine.halted && local > entry.machine.steps + 40) {
            // Finished a while ago: keep the last frame up briefly, then run the program again.
            entry.machine = RiscVMachine(entry.program)
            entry.base = steps
        }
        entry.machine
    }

    fun error(key: String, source: String): String? = failures[key]?.takeIf { it.first == source }?.second
}

/** The programs the RISC-V examples run. Each result is stored to the display port. */
object RiscVPrograms {
    const val FIBONACCI = """# Fibonacci on an RV32I core.
# Every result is stored to the display port, which the AMOLED shows.
        li   s0, 0x10000000     # display port
        li   a0, 0              # F(n)
        li   a1, 1              # F(n+1)
        li   t0, 30             # how many to compute
loop:   sw   a0, 0(s0)          # show F(n)
        add  a2, a0, a1         # F(n+2) = F(n) + F(n+1)
        mv   a0, a1
        mv   a1, a2
        addi t0, t0, -1
        bnez t0, loop
        ebreak
"""

    const val PRIMES = """# Primes by trial division on an RV32I core (no M extension:
# the remainder is found by repeated subtraction, all in the ALU).
        li   s0, 0x10000000     # display port
        li   a0, 2              # candidate
        li   t1, 100            # search up to here
next:   li   a1, 2              # trial divisor
test:   bge  a1, a0, prime      # no divisor below the candidate: prime
        mv   a2, a0
rem:    blt  a2, a1, remdone    # a2 = a0 mod a1
        sub  a2, a2, a1
        j    rem
remdone: beqz a2, notprime
        addi a1, a1, 1
        j    test
prime:  sw   a0, 0(s0)          # show the prime
notprime: addi a0, a0, 1
        blt  a0, t1, next
        ebreak
"""

    const val SQUARES = """# Squares with a shift-and-add multiplier on an RV32I core:
# the ALU's adder and shifter do the multiplication bit by bit.
        li   s0, 0x10000000     # display port
        li   a0, 1              # n
        li   t1, 25             # stop before this
square: mv   a1, a0             # multiplicand
        mv   a2, a0             # multiplier
        li   a3, 0              # product
mul:    andi t0, a2, 1
        beqz t0, skip
        add  a3, a3, a1         # add when this multiplier bit is 1
skip:   slli a1, a1, 1
        srli a2, a2, 1
        bnez a2, mul
        sw   a3, 0(s0)          # show n*n
        addi a0, a0, 1
        blt  a0, t1, square
        ebreak
"""
}
