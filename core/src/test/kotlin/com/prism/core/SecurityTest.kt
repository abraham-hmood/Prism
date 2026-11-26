package com.prism.core

import com.prism.launcher.malscan.Category
import com.prism.launcher.malscan.Finding
import com.prism.launcher.malscan.MalScanScoring
import com.prism.launcher.malscan.Mvt
import com.prism.launcher.malscan.Severity
import com.prism.launcher.malscan.Verdict
import com.prism.launcher.meshchat.MeshChatIdentity
import com.prism.launcher.security.PqCrypto
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The security layer: crypto primitives, the mesh seal between two simulated devices, MVT parsing and
 * MalScan scoring. Nothing here reads or writes Prism's real data folder: the seal endpoints carry
 * their own in-memory keys and strict mode is set in memory.
 */
class SecurityTest {

    // ── Primitives ─────────────────────────────────────────────────────────────

    @Test
    fun hybridPrimitivesAgree() {
        val a = PqCrypto.xGenerate()
        val b = PqCrypto.xGenerate()
        assertContentEquals(PqCrypto.xAgree(a.privateKey, b.publicKey), PqCrypto.xAgree(b.privateKey, a.publicKey))

        val kem = PqCrypto.kemGenerate()
        val enc = PqCrypto.kemEncapsulate(kem.publicKey)
        assertContentEquals(enc.secret, PqCrypto.kemDecapsulate(kem.privateKey, enc.ciphertext))
        assertEquals(PqCrypto.KYBER_PUBLIC_LEN, kem.publicKey.size)
        assertEquals(PqCrypto.KYBER_CIPHERTEXT_LEN, enc.ciphertext.size)

        // Seeded Kyber keys are reproducible -- MeshChat identities depend on it.
        val seed = ByteArray(64) { it.toByte() }
        assertContentEquals(PqCrypto.kemGenerate(seed).publicKey, PqCrypto.kemGenerate(seed).publicKey)

        val signer = PqCrypto.signGenerate()
        val sig = PqCrypto.sign(signer.privateKey, "hello".toByteArray())
        assertTrue(PqCrypto.verify(signer.publicKey, "hello".toByteArray(), sig))
        assertTrue(!PqCrypto.verify(signer.publicKey, "hellp".toByteArray(), sig))

        val key = PqCrypto.randomBytes(32)
        val sealed = PqCrypto.sealRandom(key, "secret".toByteArray(), "aad".toByteArray())
        assertEquals("secret", String(PqCrypto.openRandom(key, sealed, "aad".toByteArray())!!))
        assertNull(PqCrypto.openRandom(key, sealed, "other".toByteArray()))
        sealed[sealed.size - 1] = (sealed[sealed.size - 1].toInt() xor 1).toByte()
        assertNull(PqCrypto.openRandom(key, sealed, "aad".toByteArray()))
    }

    @Test
    fun argon2IsDeterministicAndSaltSensitive() {
        val one = PqCrypto.argon2id("pw".toByteArray(), ByteArray(16), memoryKiB = 1024, iterations = 1)
        val two = PqCrypto.argon2id("pw".toByteArray(), ByteArray(16), memoryKiB = 1024, iterations = 1)
        val salted = PqCrypto.argon2id("pw".toByteArray(), ByteArray(16) { 1 }, memoryKiB = 1024, iterations = 1)
        assertContentEquals(one, two)
        assertTrue(!one.contentEquals(salted))
    }

    @Test
    fun safetyNumbersMatchOnBothSides() {
        val a = PqCrypto.randomBytes(32)
        val b = PqCrypto.randomBytes(32)
        assertEquals(MeshChatIdentity.safetyNumber(a, b), MeshChatIdentity.safetyNumber(b, a))
        assertEquals(12, MeshChatIdentity.safetyNumber(a, b).split(' ').size)
    }

    // ── The mesh seal ──────────────────────────────────────────────────────────

    private class Wire {
        val queue = ArrayDeque<Triple<String, Byte, ByteArray>>()   // (to, opcode, body)
        fun sender(to: String) = MeshSeal.RawSender { _, _, opcode, body -> queue.addLast(Triple(to, opcode, body)) }
    }

    @Test
    fun twoDevicesHandshakeAndExchangeSealedPackets() {
        MeshSeal.strict = { true }
        val alice = MeshSeal.endpointForTest()
        val bob = MeshSeal.endpointForTest()
        val wire = Wire()
        val toBob = wire.sender("bob")
        val toAlice = wire.sender("alice")
        val delivered = ArrayList<Pair<String, Pair<Byte, ByteArray>>>()
        val sealedSeen = ArrayList<ByteArray>()

        fun pump() {
            var guard = 0
            while (wire.queue.isNotEmpty() && guard++ < 50) {
                val (to, opcode, body) = wire.queue.removeFirst()
                if (opcode == MeshSeal.OP_SEALED) sealedSeen += body
                val result = if (to == "bob") bob.inbound("10.0.0.1", 8081, opcode, body, toAlice)
                             else alice.inbound("10.0.0.2", 8081, opcode, body, toBob)
                if (result != null) delivered += to to result
            }
        }

        // Alice sends a feature packet with no session: it is held, a handshake runs, then it arrives sealed.
        alice.outbound("10.0.0.2", 8081, 0x32, "hello bob".toByteArray(), toBob)
        assertEquals(MeshSeal.OP_HELLO, wire.queue.first().second)
        pump()
        assertEquals(1, delivered.size)
        assertEquals("bob", delivered[0].first)
        assertEquals(0x32.toByte(), delivered[0].second.first)
        assertEquals("hello bob", String(delivered[0].second.second))
        assertTrue(alice.isSecured("10.0.0.2") && bob.isSecured("10.0.0.1"))
        assertEquals(alice.peerFingerprint("10.0.0.2")?.length, bob.peerFingerprint("10.0.0.1")?.length)

        // Bob answers on the same session, no new handshake.
        bob.outbound("10.0.0.1", 8081, 0x33, "hi alice".toByteArray(), toAlice)
        assertEquals(MeshSeal.OP_SEALED, wire.queue.first().second)
        pump()
        assertEquals("hi alice", String(delivered.last().second.second))

        // A replayed packet is refused.
        val replay = sealedSeen.first()
        assertNull(bob.inbound("10.0.0.1", 8081, MeshSeal.OP_SEALED, replay, toAlice))
        assertTrue(bob.droppedReplays >= 1)

        // A tampered packet is refused.
        alice.outbound("10.0.0.2", 8081, 0x32, "again".toByteArray(), toBob)
        val (_, _, body) = wire.queue.removeFirst()
        body[body.size - 3] = (body[body.size - 3].toInt() xor 0x40).toByte()
        assertNull(bob.inbound("10.0.0.1", 8081, MeshSeal.OP_SEALED, body, toAlice))

        // An unencrypted feature packet is dropped in strict mode; a heartbeat is not.
        assertNull(bob.inbound("10.0.0.1", 8081, 0x32, "forged".toByteArray(), toAlice))
        assertNotNull(bob.inbound("10.0.0.1", 8081, 0x01, "{}".toByteArray(), toAlice))
        assertTrue(bob.droppedPlaintext >= 1)
    }

    @Test
    fun simultaneousHandshakesSettleOnOneSession() {
        MeshSeal.strict = { true }
        val a = MeshSeal.endpointForTest()
        val b = MeshSeal.endpointForTest()
        val wire = Wire()
        val toB = wire.sender("b")
        val toA = wire.sender("a")
        val got = ArrayList<String>()
        a.outbound("2", 1, 0x40, "from a".toByteArray(), toB)
        b.outbound("1", 1, 0x41, "from b".toByteArray(), toA)
        var guard = 0
        while (wire.queue.isNotEmpty() && guard++ < 60) {
            val (to, op, body) = wire.queue.removeFirst()
            val r = if (to == "b") b.inbound("1", 1, op, body, toA) else a.inbound("2", 1, op, body, toB)
            if (r != null) got += String(r.second)
        }
        // Whoever lost the tie-break re-handshakes on its own queue; both messages must arrive.
        assertTrue("from a" in got && "from b" in got, "both sides delivered: $got")
    }

    // ── MVT ────────────────────────────────────────────────────────────────────

    @Test
    fun mvtIndexAndStixParse() {
        val yaml = """
            indicators:
              -
                type: github
                name: NSO Group Pegasus Indicators of Compromise
                github:
                  owner: AmnestyTech
                  repo: investigations
                  branch: master
                  path: 2021-07-18_nso/pegasus.stix2
              -
                type: github
                name: Predator
                github:
                  owner: mvt-project
                  repo: mvt-indicators
                  branch: main
                  path: intellexa_predator/predator.stix2
        """.trimIndent()
        val sources = Mvt.parseIndex(yaml)
        assertEquals(2, sources.size)
        assertEquals("https://raw.githubusercontent.com/AmnestyTech/investigations/master/2021-07-18_nso/pegasus.stix2", sources[0].url)

        val stix = """{"type":"bundle","objects":[
            {"type":"malware","name":"Pegasus"},
            {"type":"indicator","pattern":"[domain-name:value = 'evil-example.com']"},
            {"type":"indicator","pattern":"[app:id = 'com.bad.spy']"},
            {"type":"indicator","pattern":"[process:name = 'bh']"}]}"""
        val iocs = Mvt.parseStix(stix, "test")
        assertEquals(3, iocs.size)
        assertTrue(iocs.all { it.campaign == "Pegasus" })

        val findings = Mvt.analyze(
            mapOf(
                "packages" to "package:/data/app/~~x/com.bad.spy-1/base.apk=com.bad.spy  installer=null uid:10200",
                "settings_global" to "package_verifier_enable=0\nadb_enabled=0",
                "processes" to "USER PID PPID NAME\nroot 123 1 bh",
                "logcat" to "I/net: connecting to cdn.evil-example.com:443",
                "selinux" to "Enforcing",
            ),
            iocs,
        )
        assertTrue(findings.any { it.title.contains("com.bad.spy") && it.severity == Severity.CRITICAL })
        assertTrue(findings.any { it.title.contains("process") && it.severity == Severity.CRITICAL })
        assertTrue(findings.any { it.title.contains("evil-example.com") }, findings.joinToString { it.title })
        assertTrue(findings.any { it.title.contains("Play Protect is turned off") })
    }

    // ── Scoring ────────────────────────────────────────────────────────────────

    @Test
    fun scoringUsesRulesNotTheAi() {
        fun f(s: Severity, c: Category = Category.API) = Finding(c, s, "t", "d")
        assertEquals(Verdict.CLEAN, MalScanScoring.verdict(listOf(f(Severity.LOW))))
        assertEquals(Verdict.SUSPICIOUS, MalScanScoring.verdict(listOf(f(Severity.HIGH))))
        assertEquals(Verdict.MALICIOUS, MalScanScoring.verdict(listOf(f(Severity.CRITICAL))))
        assertEquals(Verdict.KNOWN_MALWARE, MalScanScoring.verdict(listOf(f(Severity.CRITICAL, Category.INTEL))))
    }
}
