package com.prism.launcher.aether

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Phase 12: the body (`core/body.py`), held to the Python's numbers by AetherPhase12Test.
 *
 * The brainstem and the body over seconds ([Circuit]): the preBotzinger complex breathing, the sinoatrial node beating
 * under sympathetic noradrenaline and vagal acetylcholine, a Windkessel filled beat by beat, the baroreflex (NTS ->
 * CVLM -| RVLM, NTS -> nucleus ambiguus) with inspiration gating the vagal cells (respiratory sinus arrhythmia), the
 * chemoreflex, sudomotor skin conductance. The slow body ([elapse]): glucose and its hormones, meals, hunger, water and
 * thirst, the preoptic temperature controller, the thyroid, melatonin, the ovarian cycle. What the brain gets is the
 * interoceptive [afferents]; what the avatar shows is [avatar].
 */
class AetherBody(name: String = "body", seed: Long? = null, cycle: Boolean? = null) {

    companion object {
        val CHANNELS = listOf("heart", "pressure", "breath", "air", "gut", "hunger", "glucose", "thirst", "temp", "skin", "visceral")
        val MEAL_HOURS = doubleArrayOf(8.0, 13.0, 19.0)
        private val t get() = AetherTuning
        internal fun dec(x: Float) = AetherWiring.decimal(x)

        fun sig(x: Double): Double = if (x < -40.0) 0.0 else 1.0 / (1.0 + exp(-x))
        fun occ(c: Double, kd: Double): Double { val v = max(c, 0.0); return v * (1.0 + kd) / (v + kd) }
        fun clamp(x: Double, lo: Double, hi: Double) = if (x < lo) lo else if (x > hi) hi else x
    }

    /** The brainstem over seconds (`BrainstemCircuit`). State carries over between runs. */
    class Circuit(name: String = "body", seed: Long? = null) {
        private val stream = DevStream(seed ?: t.bodySeed.toLong(), "body/$name")
        var draws = 0L
        var r = 0.1; var a = 0.2; var noise = 0.0
        var lung = 0.0
        var co2 = 40.0
        var phase = 0.0
        var sinceBeat = 0.8
        var eject = 0.0
        var stroke = dec(t.strokeMl)
        var p = 85.0
        var nts = 0.5; var cvlm = 0.5; var rvlm = 0.3; var na = 0.6
        var symp = 0.3; var vagal = 0.6; var vaso = 0.3; var sudo = 0.05
        var noiseS = 0.0
        var time = 0.0

        fun state(): DoubleArray = doubleArrayOf(r, a, noise, lung, co2, phase, sinceBeat, eject, stroke, p, nts, cvlm, rvlm, na,
            symp, vagal, vaso, sudo, noiseS, time, draws.toDouble())

        fun setState(s: DoubleArray) {
            r = s[0]; a = s[1]; noise = s[2]; lung = s[3]; co2 = s[4]; phase = s[5]; sinceBeat = s[6]; eject = s[7]; stroke = s[8]; p = s[9]
            nts = s[10]; cvlm = s[11]; rvlm = s[12]; na = s[13]; symp = s[14]; vagal = s[15]; vaso = s[16]; sudo = s[17]; noiseS = s[18]
            time = s[19]; draws = s[20].toLong()
        }

        private fun gauss(): Double {
            val i = draws++
            var u = 0L
            for (j in 0 until 4) u += stream.u16(4L * i + j)
            return (u / 65536.0 - 2.0) * sqrt(3.0)
        }

        class Trace(val p: MutableList<Double> = ArrayList(), val r: MutableList<Double> = ArrayList(),
                    val lung: MutableList<Double> = ArrayList(), val beat: MutableList<Double> = ArrayList())

        class Measures(val hr: Double, val rr: Double, val map: Double, val co2: Double, val ventilation: Double, val rmssd: Double,
                       val rsa: Double, val scl: Double, val symp: Double, val vagal: Double, val beats: Int, val breaths: Int,
                       val trace: Trace? = null)

        fun run(seconds: Double, fear: Double = 0.0, stress: Double = 0.0, arousal: Double = 0.0, safety: Double = 0.0, activity: Double = 0.0,
                epi: Double = 0.0, t3: Double = 1.0, drugs: Map<String, Double> = emptyMap(), record: Boolean = false): Measures {
            val dt = dec(t.bodyDtMs) / 1000.0
            val steps = Math.round(seconds / dt).toInt()
            val beats = ArrayList<Double>(); val breaths = ArrayList<Double>()
            val inspBeats = ArrayList<Int>(); val expBeats = ArrayList<Int>()
            var pSum = 0.0; var ventSum = 0.0
            val trace = if (record) Trace() else null
            var inspiring = r > 0.5
            val metab = 1.0 + 0.6 * activity
            val tauR = dec(t.respTauMs) / 1000.0; val tauA = dec(t.respTauAMs) / 1000.0
            fun drug(k: String) = drugs[k] ?: 0.0
            repeat(steps) {
                val g = gauss()
                // Breathing.
                noise += dt / 0.1 * (-noise) + dec(t.respNoise) * sqrt(2.0 * dt / 0.1) * g
                val co2Drive = dec(t.respCo2) * (co2 - dec(t.respCo2Ref))
                val drive = min(dec(t.respI0) + co2Drive + dec(t.respArousal) * (arousal + 0.5 * activity), dec(t.respDriveMax)) + noise
                r += dt / tauR * (-r + sig(dec(t.respW) * r - dec(t.respB) * a + drive))
                a += dt / tauA * (-a + r)
                val tidal = dec(t.tidalL) * (1.0 + dec(t.tidalCo2) * max(co2 - dec(t.respCo2Ref), -10.0) + 0.5 * activity)
                val before = lung
                lung += dt / (dec(t.lungTauMs) / 1000.0) * (-lung + r * tidal)
                val vent = max(lung - before, 0.0) / dt
                ventSum += vent * dt
                val inspired = dec(t.inspiredCo2) * drug("co2")
                co2 += dt * (dec(t.co2Prod) * metab - dec(t.co2Clear) * vent * max(co2 - inspired, 0.0) / 10.0)
                val nowInsp = r > 0.5
                if (nowInsp && !inspiring) breaths += time
                inspiring = nowInsp
                // The brainstem's autonomic populations.
                val baro = clamp(dec(t.baroGain) * (p - dec(t.baroP0)), 0.0, 1.5)
                val tau = dec(t.autTauMs) / 1000.0
                nts += dt / tau * (-nts + sig(dec(t.ntsW) * (baro - 0.6)))
                cvlm += dt / tau * (-cvlm + sig(dec(t.cvlmW) * (nts - 0.5) * 2.0))
                noiseS += dt / 0.5 * (-noiseS) + 0.3 * sqrt(2.0 * dt / 0.5) * g
                val co2Symp = dec(t.rvlmCo2) * max(co2 - dec(t.respCo2Ref), 0.0)
                rvlm += dt / tau * (-rvlm + sig(dec(t.rvlmI0) - dec(t.rvlmCvlm) * cvlm + dec(t.rvlmFear) * fear + dec(t.rvlmStress) * stress +
                    dec(t.rvlmArousal) * arousal + dec(t.rvlmActivity) * activity + co2Symp + noiseS))
                na += dt / tau * (-na + sig(dec(t.naI0) + dec(t.naNts) * nts - dec(t.naInsp) * r - dec(t.naFear) * fear -
                    dec(t.naArousal) * arousal - dec(t.naActivity) * activity + dec(t.naSafety) * safety))
                symp += dt / (dec(t.sympCardiacTauMs) / 1000.0) * (rvlm - symp)
                vagal += dt / (dec(t.vagalTauMs) / 1000.0) * (na - vagal)
                vaso += dt / (dec(t.vasoTauMs) / 1000.0) * (rvlm - vaso)
                sudo += dt / (dec(t.sudoTauMs) / 1000.0) * (sig(dec(t.sudoI0) + dec(t.sudoFear) * fear + dec(t.sudoArousal) * arousal) - sudo)
                // The heart.
                val beta = occ(symp + 0.5 * epi, dec(t.kdBeta1)) * (1.0 - drug("propranolol")) + drug("isoproterenol")
                val m2 = occ(vagal, dec(t.kdM2Heart)) * (1.0 - drug("atropine"))
                val bpm = dec(t.heartIntrinsicBpm) * (1.0 + dec(t.t3Heart) * (t3 - 1.0)) * (1.0 + dec(t.heartBeta) * beta) * (1.0 - dec(t.heartM2) * m2)
                phase += dt * bpm / 60.0
                sinceBeat += dt
                if (phase >= 1.0) {
                    phase -= 1.0
                    beats += time
                    (if (nowInsp) inspBeats else expBeats) += beats.size - 1
                    stroke = dec(t.strokeMl) * (1.0 + dec(t.strokeBeta) * beta) * min(1.0, sinceBeat / 0.6)
                    eject = dec(t.ejectS)
                    sinceBeat = 0.0
                    trace?.beat?.add(time)
                }
                var q = 0.0
                if (eject > 0.0) {
                    q = stroke / dec(t.ejectS)
                    eject -= dt
                }
                val alpha = occ(vaso + 0.3 * epi, 0.4)
                val resist = dec(t.wkR0) * (1.0 + dec(t.wkAlpha) * alpha) * (1.0 + drug("phenylephrine")) * (1.0 - 0.5 * drug("nitroprusside")) *
                    (1.0 - dec(t.isoBeta2) * drug("isoproterenol"))
                p += dt * (q - p / resist) / dec(t.wkC)
                pSum += p * dt
                time += dt
                if (trace != null) { trace.p += p; trace.r += r; trace.lung += lung }
            }
            val span = max(steps * dt, 1e-6)
            val ibi = DoubleArray(max(beats.size - 1, 0)) { beats[it + 1] - beats[it] }
            val hr = if (ibi.isNotEmpty()) 60.0 / (ibi.sum() / ibi.size) else 0.0
            val rmssd = if (ibi.size > 1) {
                var s = 0.0
                for (k in 0 until ibi.size - 1) s += (ibi[k + 1] - ibi[k]) * (ibi[k + 1] - ibi[k])
                sqrt(s / max(ibi.size - 1, 1)) * 1000.0
            } else 0.0
            fun meanHr(idx: List<Int>): Double {
                var s = 0.0; var n = 0
                for (i in idx) if (i > 0 && i <= ibi.size) { s += 60.0 / ibi[i - 1]; n++ }
                return if (n > 0) s / n else hr
            }
            return Measures(hr, 60.0 * breaths.size / span, pSum / span, co2, 60.0 * ventSum / span, rmssd, meanHr(inspBeats) - meanHr(expBeats),
                2.0 + 10.0 * sudo, rvlm, na, beats.size, breaths.size, trace)
        }
    }

    val circuit = Circuit(name, seed)
    val cycle: Boolean = cycle ?: t.cycle
    var glucose = dec(t.gluBasal); var insulin = 1.0; var glucagon = 0.0
    var glycogen = dec(t.glycogenG); var fat = 15.0
    var stomach = 0.0; var gut = 0.0
    var ghrelin = 0.3
    var water = 0.0
    var avp = 0.2
    var coreT = dec(t.tempSet)
    var tsh = 1.0; var t3 = 1.0
    var melatonin = 0.0
    var epi = 0.0
    var follicle = 0.1; var e2 = dec(t.e2Base); var p4 = 0.0; var fsh = 0.6
    var lutealAge = -1.0
    var surgeHold = 0.0; var surgeLeft = 0.0
    var cycleDay = dec(t.cycleStartDay)
    var timeS = 0.0
    var sinceMealS = 3 * 3600.0
    var hunger = 0.3; var thirst = 0.1
    var meals = 0; var drinks = 0
    var vitals: Circuit.Measures = Circuit.Measures(65.0, 14.0, 90.0, 40.0, 6.0, 40.0, 5.0, 2.5, 0.3, 0.6, 0, 0)
    /** The brain's last commands, for the insula's efference copy. */
    var commands: Map<String, Double> = mapOf("fear" to 0.0, "stress" to 0.0, "arousal" to 0.0, "safety" to 0.0, "activity" to 0.0)

    fun state(): DoubleArray = doubleArrayOf(glucose, insulin, glucagon, glycogen, fat, stomach, gut, ghrelin, water, avp, coreT, tsh, t3,
        melatonin, epi, follicle, e2, p4, fsh, lutealAge, surgeHold, surgeLeft, cycleDay, timeS, sinceMealS, hunger, thirst,
        meals.toDouble(), drinks.toDouble()) + circuit.state()

    fun setState(s: DoubleArray) {
        glucose = s[0]; insulin = s[1]; glucagon = s[2]; glycogen = s[3]; fat = s[4]; stomach = s[5]; gut = s[6]; ghrelin = s[7]; water = s[8]
        avp = s[9]; coreT = s[10]; tsh = s[11]; t3 = s[12]; melatonin = s[13]; epi = s[14]; follicle = s[15]; e2 = s[16]; p4 = s[17]; fsh = s[18]
        lutealAge = s[19]; surgeHold = s[20]; surgeLeft = s[21]; cycleDay = s[22]; timeS = s[23]; sinceMealS = s[24]; hunger = s[25]; thirst = s[26]
        meals = s[27].toInt(); drinks = s[28].toInt()
        circuit.setState(s.copyOfRange(29, s.size))
    }

    /** The body over a window of seconds under the brain's commands (`feel`). */
    fun feel(seconds: Double = dec(t.bodySeconds), fear: Double = 0.0, stress: Double = 0.0, arousal: Double = 0.0, safety: Double = 0.0,
             activity: Double = 0.0, drugs: Map<String, Double> = emptyMap(), record: Boolean = false): Circuit.Measures {
        commands = mapOf("fear" to fear, "stress" to stress, "arousal" to arousal, "safety" to safety, "activity" to activity)
        val v = circuit.run(seconds, fear, stress, arousal, safety, activity, epi, t3, drugs, record)
        vitals = v
        return v
    }

    /** The preoptic area's temperature set point (`set_point`). */
    fun setPoint(clockX: Double): Double = dec(t.tempSet) + dec(t.tempCirc) * clockX + dec(t.tempProg) * p4 - dec(t.tempMel) * melatonin

    /** [seconds] of the slow body (`elapse`); [cortisol] as a ratio to basal. Returns what she did ("ate", "drank", ...). */
    fun elapse(seconds: Double, awake: Boolean = true, activity: Double = 1.0, clockX: Double = 0.0, hour: Double = 12.0, lux: Double? = null,
               cortisol: Double = 1.0, food: Boolean = true, water: Boolean = true, ambient: Double? = null): List<String> {
        val events = ArrayList<String>()
        var remaining = seconds
        val amb = ambient ?: dec(t.ambientC)
        val step = dec(t.bodyStepS)
        while (remaining > 1e-9) {
            val s = min(step, remaining)
            remaining -= s
            val h = (hour + (seconds - remaining - s) / 3600.0) % 24.0
            val light = lux ?: (if (awake) 300.0 else 0.0)
            events += step(s, awake, activity, clockX, h, light, cortisol, food, water, amb)
        }
        return events
    }

    private fun step(s: Double, awake: Boolean, activity: Double, clockX: Double, hour: Double, lux: Double, cortisol: Double,
                     food: Boolean, drink: Boolean, ambient: Double): List<String> {
        val events = ArrayList<String>()
        val act = if (awake) activity else 0.0
        val symp = vitals.symp
        val epiTarget = dec(t.epiGain) * max(0.0, symp - 0.3) + 0.5 * (commands["fear"] ?: 0.0)
        epi += (1.0 - exp(-s / dec(t.epiTauS))) * (epiTarget - epi)
        val bmr = dec(t.bmrKcalDay) / 86400.0 * (1.0 + dec(t.t3Bmr) * (t3 - 1.0)) * (if (awake) 1.0 else dec(t.bmrSleep))
        var spend = bmr + dec(t.activityKcalDay) / 86400.0 * act
        val e = coreT - setPoint(clockX)
        val shiver = dec(t.shiverKw) * clamp(-dec(t.shiverGain) * (e + 0.2), 0.0, 1.0)
        val sweat = clamp(dec(t.sweatGain) * (e - 0.2), 0.0, 1.0)
        spend += shiver / 4.184
        val empty = stomach * (1.0 - exp(-s / dec(t.gutTauS)))
        stomach -= empty
        gut += empty
        val absorbed = gut * (1.0 - exp(-s / dec(t.absorbTauS)))
        gut -= absorbed
        val ra = absorbed * dec(t.mealCarbFrac) / 4.0 * 1000.0 / s
        val insT = max(0.1, 1.0 + dec(t.insulinGain) * (glucose - dec(t.gluBasal)) - 0.5 * epi)
        insulin += (1.0 - exp(-s / dec(t.insulinTauS))) * (insT - insulin)
        val gcgT = dec(t.glucagonGain) * max(0.0, dec(t.gluBasal) - glucose) + 0.3 * epi
        glucagon += (1.0 - exp(-s / dec(t.glucagonTauS))) * (gcgT - glucagon)
        val uptake = dec(t.gluBrainMgS) + dec(t.gluTissueMgS) * insulin * glucose / dec(t.gluBasal) * (1.0 + act)
        var hgp = dec(t.hgpMgS) * max(0.0, 1.0 - dec(t.hgpInsulin) * (insulin - 1.0)) *
            (1.0 + dec(t.hgpGlucagon) * glucagon + dec(t.hgpEpi) * epi + dec(t.hgpCort) * max(cortisol - 1.0, 0.0))
        if (glycogen < 10.0) hgp *= 0.3 + 0.07 * glycogen
        glycogen = clamp(glycogen + s * (0.4 * ra * min(insulin, 2.0) - 0.6 * hgp) / 1000.0, 0.0, 120.0)
        glucose = clamp(glucose + s * (ra + hgp - uptake) / (180.0 * dec(t.gluVolL)), 1.5, 20.0)
        fat = max(2.0, fat + (absorbed - spend * s) / 7700.0)
        val full = stomach / dec(t.mealKcal)
        val tau = if (full > 0.2) dec(t.ghrelinFallH) else dec(t.ghrelinRiseH)
        ghrelin += (1.0 - exp(-s / (tau * 3600.0))) * ((if (full > 0.2) 0.0 else 1.0) - ghrelin)
        var anticipation = Double.NEGATIVE_INFINITY
        for (m in MEAL_HOURS) { val z = (hour - (m - 0.5)) / 0.75; anticipation = max(anticipation, exp(-(z * z))) }
        val leptin = fat / 15.0
        hunger = sig(4.0 * (ghrelin + dec(t.ghrelinCirc) * anticipation - 0.25 * leptin - dec(t.satietyGut) * full -
            0.4 * (glucose - dec(t.gluBasal))) - 2.0)
        sinceMealS += s
        if (awake && food && hunger > dec(t.hungerEat)) {
            stomach += dec(t.mealKcal)
            water = max(0.0, water - 0.3)
            sinceMealS = 0.0
            meals++
            events += "ate"
        }
        val loss = (dec(t.waterLossLH) * (1.0 - 0.4 * avp) + dec(t.sweatLH) * sweat) / 3600.0 * s
        water += loss
        val osm = dec(t.osmSet) + dec(t.osmPerL) * water
        avp = clamp(dec(t.osmAvpGain) * (osm - 285.0), 0.0, 1.0)
        thirst = clamp(dec(t.thirstGain) * (osm - dec(t.osmSet) + 1.0), 0.0, 1.0)
        if (awake && drink && thirst > dec(t.thirstDrink)) {
            water = max(0.0, water - dec(t.drinkL))
            drinks++
            events += "drank"
        }
        val dilate = clamp(0.5 + dec(t.vasoGain) * e, 0.0, 1.0)
        val kSkin = dec(t.skinK) + (dec(t.skinKDilated) - dec(t.skinK)) * dilate
        val produce = spend * 4.184
        val lose = kSkin * (coreT - ambient) + 0.3 * sweat
        coreT += s * (produce - lose) / dec(t.heatCapKjK)
        val cold = max(0.0, (dec(t.ambientC) - ambient) / 10.0) + max(0.0, -e)
        val trh = clamp(1.0 + dec(t.trhCold) * cold - dec(t.trhCort) * (cortisol - 1.0), 0.2, 2.0)
        tsh += (1.0 - exp(-s / (dec(t.tshTauH) * 3600.0))) * (trh / max(t3, 0.2) - tsh)
        t3 += (1.0 - exp(-s / (dec(t.t3TauD) * 86400.0))) * (tsh - t3)
        val night = sig(-6.0 * (clockX + 0.2))
        melatonin += (1.0 - exp(-s / dec(t.melTauS))) * (night * (1.0 - lux / (lux + dec(t.melLuxHalf))) - melatonin)
        if (cycle) events += cycleStep(s)
        timeS += s
        return events
    }

    private fun cycleStep(s: Double): List<String> {
        val events = ArrayList<String>()
        val days = s / 86400.0
        val hours = s / 3600.0
        val fshT = clamp(1.0 - dec(t.fshE2) * (e2 - dec(t.e2Base)) - dec(t.fshP4) * p4, 0.0, 1.0)
        fsh += (1.0 - exp(-days / dec(t.fshTauD))) * (fshT - fsh)
        if (lutealAge < 0.0) {
            val drive = max(0.0, (fsh - dec(t.folFshMin)) / (1.0 - dec(t.folFshMin))) + 1.5 * follicle
            follicle = clamp(follicle + days * dec(t.folGrowthD) * drive, 0.0, 1.0)
            e2 = dec(t.e2Base) + dec(t.e2Fol) * follicle * follicle
            p4 = 0.0
            if (surgeLeft > 0.0) {
                surgeLeft -= hours
                if (surgeLeft <= 0.0) {
                    follicle = 0.0
                    lutealAge = 0.0
                    surgeHold = 0.0
                    events += "ovulated"
                }
            } else if (e2 > dec(t.surgeE2)) {
                surgeHold += hours
                if (surgeHold >= dec(t.surgeHoldH)) surgeLeft = dec(t.surgeH)
            } else {
                surgeHold = 0.0
            }
        } else {
            lutealAge += days
            val shape = sin(PI * clamp(lutealAge / dec(t.lutealD), 0.0, 1.0))
            p4 = shape
            e2 = dec(t.e2Base) + 0.45 * shape
            if (lutealAge >= dec(t.lutealD)) {
                lutealAge = -1.0
                p4 = 0.0
                cycleDay = 0.0
                follicle = 0.1
                events += "menses"
            }
        }
        cycleDay += days
        return events
    }

    /** The interoceptive channels ([CHANNELS]), each about 0 at rest. */
    fun afferents(clockX: Double = 0.0): DoubleArray {
        val v = vitals
        return doubleArrayOf((v.hr - 65.0) / 30.0, (v.map - 90.0) / 20.0, (v.rr - 14.0) / 8.0, (v.co2 - 40.0) / 5.0, stomach / dec(t.mealKcal),
            hunger, (glucose - dec(t.gluBasal)) / 2.0, thirst, (coreT - setPoint(clockX)) / 0.5, (v.scl - 2.5) / 5.0, epi)
    }

    /** What the avatar shows: breaths a minute and their depth, slump (0 upright .. 1 slumped), flush, arousal. */
    class Avatar(val breathRate: Double, val breathDepth: Double, val slump: Double, val flush: Double, val arousal: Double)

    fun avatar(fatigue: Double = 0.0): Avatar {
        val v = vitals
        val arousal = clamp(0.5 * (v.hr - 65.0) / 30.0 + 0.5 * (v.scl - 2.5) / 5.0, 0.0, 1.0)
        return Avatar(
            breathRate = clamp(v.rr, 6.0, 40.0),
            breathDepth = clamp(0.5 + 0.03 * (v.ventilation - 6.0), 0.3, 1.5),
            slump = clamp(dec(t.avatarSlumpFatigue) * fatigue - 0.5 * arousal, 0.0, 1.0),
            flush = clamp(dec(t.avatarFlushGain) * max(0.0, coreT - 37.2) + 0.5 * (commands["fear"] ?: 0.0) * epi, 0.0, 1.0),
            arousal = arousal,
        )
    }

}
