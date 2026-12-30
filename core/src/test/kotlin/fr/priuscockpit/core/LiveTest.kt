package fr.priuscockpit.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Faux adaptateur branché sur une fausse Prius : mêmes trames qu'un ELM327 en CAN 11 bits. */
private class FakeCar(val batching: Boolean = true, val hvEcu: Boolean = true) : ElmTransport {
    var now = 0L
    var ignition = true
    var dead = false
    var garbageEvery = 0
    val log = mutableListOf<String>()
    private var header = "7DF"
    private var count = 0
    private val pids = mapOf(0x03 to "0200", 0x04 to "80", 0x05 to "7D", 0x06 to "82", 0x07 to "99", 0x0C to "1F40", 0x0D to "32", 0x0F to "3C", 0x10 to "03E8", 0x11 to "40", 0x0E to "90")

    override suspend fun exchange(command: String, timeoutMs: Long): String? {
        val r = answer(if (suffix && command.length % 2 == 1 && command.startsWith("21")) command.dropLast(1) else command, timeoutMs)
        log[log.size - 1] = command
        return r
    }

    /** Faux : cet adaptateur refuse le nombre de trames en fin de demande. */
    var suffix = true

    private fun answer(command: String, timeoutMs: Long): String? {
        log += command
        now += 80
        if (dead) { now += timeoutMs; return null }
        if (garbageEvery > 0 && ++count % garbageEvery == 0) return "7E8 10 0\r<RX ERROR\r>"
        if (command == "ATZ") return "\r\rELM327 v2.3\r\r>"
        if (command == "ATI") return "ELM327 v2.3\r\r>"
        if (command == "ATRV") return "13.9V\r\r>"
        if (command.startsWith("ATSH")) { header = command.drop(4); return "OK\r\r>" }
        if (command.startsWith("AT")) return "OK\r\r>"
        if (!ignition) return "UNABLE TO CONNECT\r\r>"
        val ecu = mapOf("7E3" to "7EB", "7E2" to "7EA")[header] ?: "7E8"
        val payload = when {
            header == "7E3" && !hvEcu -> null
            header == "7E3" && command == "21CE" -> "61CE" + "78" + w(-28.0) + (1..14).joinToString("") { w(15.0 + it / 100.0) }
            header == "7E3" && command == "21CF" -> "61CF" + w(24.0) + "C05DA3000800020000".take(16) + w(31.0) + w(33.5) + w(32.0) + "0000"
            header == "7E2" && command == "21C3" -> "61C3" + ByteArray(28).also {
                // MG2 à 1767 tr/min (50 km/h), -20 Nm ; MG1 à 2600 tr/min, -10 Nm
                fun put(i: Int, v: Int) { it[i] = (v shr 8).toByte(); it[i + 1] = v.toByte() }
                put(0, 1767 + 16383); put(2, 480 * 8); put(6, 2600 + 16383); put(8, 490 * 8)
                it[4] = 20; it[17] = 98 // 80 Nm électriques, 120 Nm demandés
                it[24] = 85; it[25] = 86; it[26] = 95; it[27] = 90
            }.joinToString("") { "%02X".format(it) }
            header == "7E2" && command == "21C4" -> "61C4" + "000080" + "00".repeat(9)
            command == "0100" -> "4100181F8001".let { "4100" + mask(pids.keys + 0x20, 0) }
            command == "0120" -> "4120" + mask(emptySet(), 0x20)
            command == "03" -> "43020171" + "3000"
            command == "04" -> "44"
            command.startsWith("01") -> {
                val asked = command.drop(2).chunked(2).map { it.toInt(16) }
                if (asked.size > 1 && !batching) null
                else asked.filter { it in pids }.joinToString("") { "%02X".format(it) + pids[it] }.takeIf { it.isNotEmpty() }?.let { "41$it" }
            }
            else -> null
        } ?: return "NO DATA\r\r>"
        return frames(ecu, payload)
    }

    /** Volant à 30 degrés vers la droite : -20 pas sur 12 bits. */
    override suspend fun listen(command: String, ms: Long): String {
        log += command; now += ms + 60
        if ("529" in log[log.size - 2]) return "52928000005\r>"
        return "025 0F EC 00 00\r0250FEC00002000A4\rSTOPPED\r>"
    }

    private fun w(v: Double) = "%04X".format(((v + 327.68) * 100 + 0.5).toInt())
    private fun mask(p: Set<Int>, base: Int) = (0 until 4).joinToString("") { b -> "%02X".format((0 until 8).sumOf { if (base + b * 8 + it + 1 in p) 0x80 shr it else 0 }) }
    private fun frames(ecu: String, hex: String): String {
        val n = hex.length / 2
        if (n <= 7) return "$ecu%02X".format(n) + hex.padEnd(14, '0') + "\r\r>"
        val out = mutableListOf(ecu + "%04X".format(0x1000 + n) + hex.take(12))
        hex.drop(12).chunked(14).forEachIndexed { i, c -> out += ecu + "%02X".format(0x20 + (i + 1) % 16) + c.padEnd(14, '0') }
        return out.joinToString("\r") + "\r\r>"
    }
}

class LiveTest {
    private fun run(car: FakeCar, cycles: Int, block: (VehicleState, ElmLink) -> Unit) = runBlocking {
        val link = ElmLink(car) { car.now }
        link.initialize()
        val reader = LiveReader(link, { car.now })
        reader.prepare()
        var s = VehicleState(0)
        repeat(cycles) { s = reader.cycle() }
        block(s, link)
    }

    private fun check(s: VehicleState) {
        assertEquals(1998.0, s.rpm!!, 3.0); assertEquals(50.0, s.speed!!, 0.6)
        assertEquals(85.0, s.coolant!!, 0.0); assertEquals(20.0, s.intake!!, 0.0); assertEquals(10.0, s.maf!!, 0.0)
        assertEquals(19.5, s.ltft!!, 0.1); assertEquals(LoopStatus.CLOSED, s.loop); assertEquals(13.9, s.volts12!!, 0.0)
    }

    @Test fun readsTheWholeCar() = run(FakeCar(), 40) { s, link ->
        check(s)
        assertEquals(60.0, s.soc!!, 0.0); assertEquals(14, s.blocks.size); assertEquals(33.5, s.hvTempMax!!, 0.011)
        assertEquals(-28 * 211.05 / 1000, s.hvPower!!, 0.3)
        assertEquals(10 * 3.6 * 1998 / 9549, s.engineKw!!, 0.05)
        assertEquals(DriveMode.ENGINE, s.mode)
        assertEquals(50.2, s.accel!!, 0.1); assertEquals(80.0, s.brakeRegen!!, 0.0); assertEquals(40.0, s.brakePads!!, 0.0)
        assertEquals(30.0, s.steering!!, 0.0); assertEquals(listOf(50.0, 55.0, 45.0, 46.0), s.driveTemps)
        assertEquals("ELM327 v2.3", link.adapter); assertTrue(link.stats.latencyMs in 75..85); assertEquals(0, link.stats.errorPercent)
    }
    @Test fun worksIfFrameCountIsRefused() = run(FakeCar().apply { suffix = false }, 60) { s, _ -> check(s); assertEquals(14, s.blocks.size) }
    /** Vraies réponses de la Prius 2005 du propriétaire, 30/12/2026, sur P, moteur tournant à 1198 tr/min. */
    @Test fun realCarCapture() {
        fun hex(s: String) = s.chunked(2).map { it.toInt(16) }
        fun frames(vararg f: String) = (ElmParser.parse(f.joinToString("\r") + "\r>") as ElmReply.Data).messages.single()
        val all = ProfileLoader.prius2()
        fun of(m: EcuMessage) = all.mapNotNull { p -> p.decode(m)?.let { p.id to it } }.toMap()
        val c3 = of(frames("7EA102761C33FFF0EA9", "7EA21000050D70F4102", "7EA226A04B004A00080", "7EA23783E820080034C", "7EA244541437E007782", "7EA25824C4B01800000"))
        val split = PowerSplit()
        val rpm = split.engineRpm(c3["mg1_rpm"]!!, c3["mg2_rpm"]!!)
        assertEquals(1198.25, rpm, 2.0); assertEquals(0.0, split.speed(c3["mg2_rpm"]!!), 0.0)
        assertEquals(5.4, split.engineKw(c3["mg1_nm"]!!, rpm), 0.2)
        assertEquals(0.0, c3["regen_nm"]!!, 0.0); assertEquals(0.0, c3["master_nm"]!!, 0.0); assertEquals(27.0, c3["motor1"]!!, 0.0)
        val ce = of(frames("7EB102161CE5E794E87", "7EB210B871087068705", "7EB2287088707870787", "7EB2307870287068707", "7EB2487078705870700"))
        assertEquals(47.0, ce["hv_soc"]!!, 0.0); assertEquals(-17.14, ce["hv_current"]!!, 0.01); assertEquals(18.03, ce["hv_block_01"]!!, 0.01)
        val d0 = of(frames("7EB101F61D00E000000", "7EB2101000000008703", "7EB2204870F01181717", "7EB2317161716161617", "7EB2417171718000000"))
        assertEquals(listOf(24, 23, 23, 23, 22, 23, 22, 22, 22, 23, 23, 23, 23, 24), (1..14).map { d0["hv_res_%02d".format(it)]!!.toInt() })
        assertTrue(hex("61C4").size == 2)
    }
    @Test fun rawLogReceivesEverything() = runBlocking {
        val car = FakeCar(); val link = ElmLink(car) { car.now }; link.initialize(); val seen = mutableSetOf<String>()
        val r = LiveReader(link, { car.now }, onRaw = { q, _ -> seen += q }); r.prepare(); repeat(60) { r.cycle() }
        assertTrue(seen.containsAll(listOf("21C3", "21C4", "21CE", "21CF", "01")))
    }
    @Test fun drivingIsReadAlmostContinuously() = runBlocking {
        val car = FakeCar(); val link = ElmLink(car) { car.now }; link.initialize(); val r = LiveReader(link, { car.now }); r.prepare()
        car.log.clear(); val t0 = car.now; repeat(100) { r.cycle() }
        val core = car.log.count { it.startsWith("21C3") }; val rate = core * 1000.0 / (car.now - t0)
        println("lectures conduite : %.1f par seconde a 80 ms".format(rate)); assertTrue(rate > 1.8)
    }
    @Test fun worksWithoutBatching() = run(FakeCar(batching = false), 80) { s, _ -> check(s) }
    @Test fun worksWithoutHybridEcu() = run(FakeCar(hvEcu = false), 60) { s, _ -> check(s); assertNull(s.soc); assertNull(s.hvPower); assertTrue(s.blocks.isEmpty()) }
    @Test fun survivesGarbage() {
        val car = FakeCar()
        run(car, 5) { _, _ -> }
        runBlocking {
            val link = ElmLink(car) { car.now }; link.initialize()
            val r = LiveReader(link, { car.now }); r.prepare(); car.garbageEvery = 4
            var ok = 0
            repeat(200) { if (r.cycle().rpm != null) ok++ }
            assertTrue("$ok", ok > 190); assertTrue(link.stats.errorPercent in 10..40)
        }
    }
    @Test fun ignitionOffIsExplained() = runBlocking {
        val car = FakeCar().apply { ignition = false }
        try { ElmLink(car) { car.now }.initialize(); fail() } catch (e: CarSilentException) { assertEquals(ElmError.UNABLE_TO_CONNECT, e.error) }
    }
    @Test fun deadAdapterIsDetected() = runBlocking {
        val car = FakeCar(); val link = ElmLink(car) { car.now }; link.initialize()
        val r = LiveReader(link, { car.now }); r.prepare(); r.cycle(); car.dead = true
        try { repeat(5) { r.cycle() }; fail() } catch (_: LinkLostException) {}
    }
    @Test fun valuesExpireInsteadOfFreezing() = runBlocking {
        val car = FakeCar(); val link = ElmLink(car) { car.now }; link.initialize()
        val r = LiveReader(link, { car.now }); r.prepare(); assertNotNull(r.cycle().rpm)
        car.ignition = false; car.now += 4_000
        assertNull(r.cycle().rpm)
    }
    @Test fun readingNeverWritesToTheCar() {
        val car = FakeCar(); run(car, 200) { _, _ -> }
        assertTrue(car.log.all { CommandGuard.isReadOnly(it) })
    }
    @Test fun terminalRefusesWrites() = runBlocking {
        val car = FakeCar(); val link = ElmLink(car) { car.now }; link.initialize(); car.log.clear()
        assertTrue(link.terminal("30 81 06 06").startsWith("Refusé")); assertTrue(link.terminal("04").startsWith("Refusé"))
        assertTrue(car.log.isEmpty()); assertFalse(link.needsInit)
        assertEquals("13.9V", link.terminal("at rv")); assertTrue(link.needsInit)
    }
    @Test fun troubleCodes() = runBlocking {
        val car = FakeCar(); val link = ElmLink(car) { car.now }; link.initialize()
        val codes = Dtc.decode((link.read("7DF", "03") as ElmReply.Data).messages, 3)
        assertEquals(listOf("P0171", "P3000"), codes)
        assertTrue(Dtc.describe("P0171").contains("pauvre")); assertEquals("Bloc 3 de la batterie hybride affaibli", Dtc.describe("P3013"))
        assertTrue(link.clearCodes())
        assertEquals(listOf("C0123", "U0100"), Dtc.decode(listOf(EcuMessage(0x7E8, listOf(0x43, 2, 0x41, 0x23, 0xC1, 0x00))), 3))
    }
    @Test fun readiness() {
        val r = Dtc.readiness(listOf(0x41, 1, 0x82, 0x07, 0x65, 0x04))!!
        assertTrue(r.warningLight); assertEquals(2, r.codeCount); assertEquals(listOf("Vapeurs d'essence"), r.notReady); assertEquals(6, r.ready.size)
    }

    @Test fun sprint() {
        val t = SprintTimer(0.0, 100.0)
        for (i in 0..20) t.add(i * 500L, if (i < 4) 0.0 else (i - 3) * 7.0) // 14 km/h par seconde
        assertEquals(100 / 14.0, t.best!!, 0.01)
        val a = SprintTimer(80.0, 120.0)
        listOf(70.0, 90.0, 100.0, 80.0, 90.0, 110.0, 130.0).forEachIndexed { i, v -> a.add(i * 1000L, v) }
        assertEquals(2.5, a.last!!, 0.01)
    }
    @Test fun launchControlFullRun() {
        val sim = PriusSimulator(); val l = LaunchTracker(); val phases = mutableListOf(l.phase); var result: LaunchResult? = null
        for (i in 0..300) assertEquals(LaunchPhase.IDLE, l.update(sim.step(0.1, i * 100L), sim.g.total))
        sim.startLaunch()
        for (i in 301..600) {
            val p = l.update(sim.step(0.1, i * 100L), sim.g.total)
            if (p != phases.last()) phases += p
            l.result?.let { result = it }
        }
        assertEquals(listOf(LaunchPhase.IDLE, LaunchPhase.ARMED, LaunchPhase.RUNNING, LaunchPhase.DONE, LaunchPhase.IDLE), phases)
        assertEquals(10.9, result!!.to100!!, 0.2); assertEquals(3.2, result!!.to50!!, 0.2)
        assertTrue(result!!.holdRpm in 2300..2600)
    }
    private fun launch(vararg steps: Triple<Int, Double, Double>): LaunchTracker {
        val l = LaunchTracker(); var t = 0L
        for ((n, rpm, v) in steps) repeat(n) { l.update(VehicleState(t, rpm = rpm, speed = v), 0.1); t += 100 }
        return l
    }
    @Test fun launchArmsFromRealPedals() {
        val l = LaunchTracker()
        for (i in 0..6) l.update(VehicleState(i * 100L, rpm = 1100.0, speed = 0.0, accel = 60.0, brakeRegen = 0.0, brakePads = 200.0), 0.0)
        assertEquals(LaunchPhase.ARMED, l.phase)
    }
    @Test fun padThresholdIsLearnedFromBraking() {
        val b = BrakeBlend()
        fun brake(v: Double, vararg nm: Pair<Double, Double>) = nm.count { b.add(VehicleState(0, speed = v, brakeRegen = it.first, brakePads = it.second)) }
        assertEquals(1, brake(60.0, 0.0 to 0.0, 40.0 to 0.0, 90.0 to 0.0, 90.0 to 20.0, 90.0 to 60.0)) // un seul passage par freinage
        assertNull(b.threshold)
        brake(60.0, 40.0 to 0.0, 100.0 to 15.0); brake(80.0, 40.0 to 4.0, 80.0 to 15.0)
        brake(12.0, 40.0 to 0.0, 20.0 to 90.0) // trop lent : ignoré
        assertEquals(3, b.samples.size); assertEquals(115 / 5.12, b.threshold!!, 1.5)
    }
    @Test fun gForceRelearnsWhenPhoneIsMovedAtStop() {
        val e = GForceEstimator(samples = 30)
        repeat(30) { e.add(0.0, 9.81, 0.0, 0.02, true) } // debout
        assertEquals(0.0, e.add(0.0, 9.81, 0.0, 0.02, true)!!.total, 0.001)
        var seen: GVector? = GVector(); var hidden = false
        repeat(90) { seen = e.add(0.0, 1.0, 9.76, 0.02, true); if (seen == null) hidden = true } // posé à plat
        assertEquals(0.0, seen!!.total, 0.001)
        repeat(100) { seen = e.add(0.0, 1.0 - 0.0, 9.76, 0.02, false) }
        assertEquals(0.0, seen!!.total, 0.001)
        // En roulant, une accélération qui dure n'est jamais apprise comme position de repos.
        repeat(300) { seen = e.add(2.94, 1.0, 9.76, 0.02, false) }
        assertEquals(0.3, seen!!.lat, 0.01)
    }
    @Test fun gForceWaitsForStillness() {
        val e = GForceEstimator(samples = 30)
        repeat(100) { i -> assertNull(e.add(if (i % 2 == 0) 3.0 else -3.0, 9.3, 0.0, 0.02, true)) }
    }
    @Test fun chargeBarsFollowToyotaScreen() {
        assertEquals(5, ChargeBars().update(52.5)); assertEquals(6, ChargeBars().update(60.0)); assertEquals(1, ChargeBars().update(40.0)); assertEquals(8, ChargeBars().update(80.0))
        val b = ChargeBars(); b.update(60.0)
        assertEquals(6, b.update(66.0)); assertEquals(7, b.update(66.5)); assertEquals(7, b.update(64.0)); assertEquals(6, b.update(63.0))
        assertEquals(3, b.update(49.0))
    }
    @Test fun glideMovesContinuously() {
        val g = Glide(); g.step(0.0, 0.016); repeat(25) { g.step(0.0, 0.016) }
        val seen = (1..25).map { g.step(90.0, 0.016) }
        assertTrue(seen.zipWithNext().all { (a, b) -> b > a && b - a < 8 }); repeat(5) { g.step(90.0, 0.016) }; assertEquals(90.0, g.value, 0.0)
    }
    @Test fun steeringSign() {
        assertEquals(-666.0, LiveReader.steeringAngle(0x01, 0xBC), 0.0); assertEquals(660.0, LiveReader.steeringAngle(0x0E, 0x48), 0.0)
        assertEquals(0.0, LiveReader.steeringAngle(0, 0), 0.0)
    }
    @Test fun launchIgnoresNormalIdle() = assertEquals(LaunchPhase.IDLE, launch(Triple(100, 1350.0, 0.0)).phase)
    @Test fun launchIgnoresNormalStart() = assertEquals(LaunchPhase.IDLE, launch(Triple(5, 0.0, 0.0), Triple(5, 1500.0, 10.0), Triple(9, 3500.0, 30.0)).phase)
    @Test fun launchCancelledWhenPedalReleased() = assertEquals(LaunchPhase.IDLE, launch(Triple(20, 2500.0, 0.0), Triple(20, 1000.0, 0.0)).phase)
    @Test fun launchSurvivesRpmDip() = assertEquals(LaunchPhase.RUNNING, launch(Triple(20, 2500.0, 0.0), Triple(5, 1200.0, 0.0), Triple(3, 3000.0, 12.0)).phase)
    @Test fun launchStopsIfDataIsLost() {
        val l = launch(Triple(20, 2500.0, 0.0)); assertEquals(LaunchPhase.ARMED, l.phase)
        l.update(VehicleState(3_000), 0.0); assertEquals(LaunchPhase.IDLE, l.phase)
    }
    @Test fun tripRoundTrip() {
        val sim = PriusSimulator(); val rec = TripRecorder(); val rows = mutableListOf<List<Double?>>()
        for (i in 0..600) { val s = sim.step(0.1, i * 100L); rec.add(s); if (i % 10 == 0) rows += listOf(i / 10.0) + Track.entries.map { it.read(s) } }
        rows += listOf(61.0) + Track.entries.map { null }
        val a = TripLog.of(1_700_000_000_000, true, rec.summary(), rows)
        val b = TripLog.fromJson(a.toJson())!!
        assertEquals(a.distanceKm, b.distanceKm, 0.001); assertEquals(a.rows.size, b.rows.size); assertNull(b.column(Track.SPEED).last())
        assertEquals(a.rows.size + 1, a.toCsv().lines().size); assertTrue(a.toCsv().lines()[1].startsWith("0,00;"))
        assertNull(TripLog.fromJson("{abîmé"))
    }
    @Test fun fills() {
        val f = listOf(Fill(1, 244_500, 25.0, 11.0, 30.0), Fill(0, 243_840, 30.0, 12.0, null))
        val s = FuelLog.stats(FuelLog.fromJson(FuelLog.toJson(f)))
        assertNull(s[0].litresPer100); assertEquals(36 / 6.6, s[1].litresPer100!!, 1e-9); assertEquals(30 / 6.6, s[1].eurosPer100!!, 1e-9)
        assertTrue(FuelLog.fromJson("nul").isEmpty())
    }
}
