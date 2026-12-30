package fr.priuscockpit.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreTest {
    private fun data(raw: String) = (ElmParser.parse(raw) as ElmReply.Data).messages
    private fun error(raw: String) = (ElmParser.parse(raw) as ElmReply.Failure).error
    private fun hex(s: String) = s.chunked(2).map { it.toInt(16) }

    /** Découpe un message comme le ferait le calculateur, pour tester le réassemblage. */
    private fun frames(ecu: String, payload: List<Int>): String {
        fun List<Int>.h() = joinToString("") { "%02X".format(it) }
        val out = mutableListOf(ecu + "%04X".format(0x1000 + payload.size) + payload.take(6).h())
        payload.drop(6).chunked(7).forEachIndexed { i, c ->
            out += ecu + "%02X".format(0x20 + (i + 1) % 16) + (c + List(7 - c.size) { 0 }).h()
        }
        return out.joinToString("\r") + "\r\r>"
    }

    @Test fun rpmAndSpeed() {
        val d = data("7E804410C1AF8\r\r>").single()
        assertEquals(0x7E8, d.ecu)
        assertEquals(1726.0, StdPid.decodeMode01(d.data)[StdPid.RPM]!!, 0.0)
        assertEquals(50.0, StdPid.decodeMode01(data("7E8 03 41 0D 32 >").single().data)[StdPid.SPEED]!!, 0.0)
    }
    @Test fun batchedPids() {
        val v = StdPid.decodeMode01(hex("410C1AF80D320578"))
        assertEquals(setOf(StdPid.RPM, StdPid.SPEED, StdPid.COOLANT), v.keys)
        assertEquals(80.0, v[StdPid.COOLANT]!!, 0.0)
    }
    @Test fun truncatedBatchKeepsWhatIsComplete() =
        assertEquals(setOf(StdPid.SPEED), StdPid.decodeMode01(hex("410D320C1A")).keys)
    @Test fun supportedBitmask() {
        val s = StdPid.supported(hex("4100BE1FA813"))
        assertTrue(s.containsAll(listOf(0x01, 0x05, 0x0C, 0x0D, 0x20)))
        assertFalse(0x02 in s)
    }
    @Test fun elmErrorsNeverThrow() {
        assertEquals(ElmError.NO_DATA, error("NO DATA\r\r>"))
        assertEquals(ElmError.UNABLE_TO_CONNECT, error("SEARCHING...\rUNABLE TO CONNECT\r>"))
        assertEquals(ElmError.STOPPED, error("7E803410D32\rSTOPPED\r>"))
        assertEquals(ElmError.UNKNOWN_COMMAND, error("?\r>"))
        assertEquals(ElmError.EMPTY, error("\r>"))
        assertEquals(ElmError.INCOMPLETE, error("7E8104900\r>"))
        for (s in listOf("7E8", "7E80", "7E800", "7E810", "ZZZ", "7E830", "7E8FF")) ElmParser.parse(s)
        assertEquals(ElmReply.Text("12.4V"), ElmParser.parse("12.4V\r\r>"))
    }
    @Test fun isoTpReassembly() {
        val payload = hex("61CE") + (0..38).toList()
        assertEquals(payload, data(frames("7EB", payload)).single().data)
    }
    @Test fun isoTpMissingFrameIsRejected() {
        val lines = frames("7EB", hex("61CE") + (0..38).toList()).split("\r").toMutableList()
        lines.removeAt(2)
        assertEquals(ElmError.INCOMPLETE, error(lines.joinToString("\r")))
    }
    @Test fun twoEcusInterleaved() {
        val m = data("7E8064100BE3FA813\r7EA06410080000001\r>")
        assertEquals(listOf(0x7E8, 0x7EA), m.map { it.ecu })
    }

    /** Trame 21CF réelle publiée sur PriusChat (Prius 2). */
    @Test fun prius2RealCapture() {
        val m = EcuMessage(0x7EB, hex("61CF848980C55DA300080000847B84A4847B0000"))
        val v = ProfileLoader.prius2().associate { it.id to it.decode(m) }
        assertEquals(11.61, v["hv_intake"]!!, 0.01)
        assertEquals(11.47, v["hv_tb1"]!!, 0.01)
        assertEquals(11.88, v["hv_tb2"]!!, 0.01)
        assertEquals(0.0, v["hv_fan_volts"]!!, 0.01)
        assertEquals(0.0, v["hv_fan_level"]!!, 0.0)
        assertNull(v["hv_soc"])
    }
    @Test fun prius2Blocks() {
        fun w(x: Double) = ((x + 327.68) * 100 + 0.5).toInt().let { listOf(it shr 8, it and 255) }
        val m = EcuMessage(0x7EB, hex("61CE") + listOf(120) + w(-10.45) + (1..14).flatMap { w(15.0 + it / 100.0) })
        val v = ProfileLoader.prius2().associate { it.id to it.decode(m) }
        assertEquals(60.0, v["hv_soc"]!!, 0.0)
        assertEquals(-10.45, v["hv_current"]!!, 0.011)
        assertEquals(15.14, v["hv_block_14"]!!, 0.011)
    }
    @Test fun unverifiedPidsStayFlagged() {
        val v = ProfileLoader.prius2().associate { it.id to it.validated }
        assertTrue(v.getValue("hv_soc")); assertFalse(v.getValue("regen_nm")); assertFalse(v.getValue("master_nm"))
    }
    @Test fun formulas() {
        assertEquals(14.0, Formula("2+3*4").eval(emptyList())!!, 0.0)
        assertEquals(-3.0, Formula("(A-B)*-1").eval(listOf(5, 2))!!, 0.0)
        assertNull(Formula("AA").eval(listOf(1)))
    }
    @Test fun guardBlocksWrites() {
        for (c in listOf("010C", "21 CE", "ATZ", "at sh 7e3", "ATCRA7EB", "ATMA", "0902", "ATST32", "21C36")) assertTrue(c, CommandGuard.isReadOnly(c))
        for (c in listOf("04", "041", "308106061", "30810606", "2E1234", "3101", "1101", "27", "ATPP0ESV7A", "ATSH123", "ATCEA", "", "XYZ")) assertFalse(c, CommandGuard.isReadOnly(c))
    }

    private fun s(t: Int, v: Double?, rpm: Double? = 0.0) = VehicleState(t * 1000L, rpm = rpm, speed = v)

    @Test fun tripExcludesStops() {
        val r = TripRecorder()
        for (t in 0..60) r.add(s(t, 36.0))
        for (t in 61..120) r.add(s(t, 0.0))
        val x = r.summary()
        assertEquals(36.0, x.avgMovingKmh!!, 0.01)
        assertEquals(18.0, x.avgTotalKmh!!, 0.2)
        assertEquals(36.0, x.minMovingKmh!!, 0.0)
        assertEquals(60.0, x.movingS, 0.0); assertEquals(60.0, x.stoppedS, 0.0)
        assertEquals(100.0, x.evShare!!, 1.0)
    }
    @Test fun tripThresholdIsStrict() {
        val r = TripRecorder(movingAbove = 2.0)
        listOf(0.0, 1.0, 2.0, 3.0, 40.0, 0.0).forEachIndexed { i, v -> r.add(s(i, v)) }
        assertEquals(3.0, r.summary().minMovingKmh!!, 0.0)
        assertEquals(40.0, r.summary().maxKmh!!, 0.0)
    }
    @Test fun tripGapIsNotCountedAsDistance() {
        val r = TripRecorder()
        r.add(s(0, 100.0)); r.add(s(1, 100.0)); r.add(s(61, 100.0)); r.add(s(62, null)); r.add(s(63, 100.0))
        assertEquals(100.0 / 3600, r.summary().distanceKm, 1e-9)
        assertEquals(62.0, r.summary().gapS, 0.0)
    }
    @Test fun engineStartsAndIdle() {
        val r = TripRecorder()
        listOf(0.0, 900.0, 900.0, 0.0, 0.0, 1200.0).forEachIndexed { i, rpm -> r.add(s(i, 0.0, rpm)) }
        assertEquals(2, r.summary().engineStarts); assertEquals(3.0, r.summary().idleS, 0.0)
    }
    @Test fun recoveredEnergyIgnoresEngineCharging() {
        val r = TripRecorder()
        fun x(t: Int, kw: Double, load: Double) = VehicleState(t * 1000L, rpm = 1500.0, speed = 50.0, load = load, hvPower = kw)
        r.add(x(0, 0.0, 0.0)); for (t in 1..36) r.add(x(t, -10.0, 0.0)); for (t in 37..72) r.add(x(t, -10.0, 60.0)); for (t in 73..108) r.add(x(t, 5.0, 60.0))
        assertEquals(0.1, r.summary().recoveredKwh, 1e-9); assertEquals(0.05, r.summary().suppliedKwh, 1e-9)
    }
    @Test fun emptyTrip() { assertNull(TripRecorder().summary().avgMovingKmh); assertNull(TripRecorder().summary().minMovingKmh) }

    @Test fun e85Theory() {
        assertEquals(0.0, FuelTrimMonitor.expectedExtraFuel(0.0, 0.85, 0.05), 1e-9)
        val low = FuelTrimMonitor.expectedExtraFuel(0.7, 0.65); val high = FuelTrimMonitor.expectedExtraFuel(0.7, 0.85)
        println("70 pct E85 + SP95-E10 : +%.1f a +%.1f %%".format(low, high))
        assertTrue(low in 15.0..22.0 && high in 22.0..28.0)
    }
    @Test fun e85Levels() {
        assertEquals(AlertLevel.OK, FuelTrimMonitor.level(22.0, 20.0))
        assertEquals(AlertLevel.ORANGE, FuelTrimMonitor.level(25.0, 20.0))
        assertEquals(AlertLevel.RED, FuelTrimMonitor.level(30.0, 28.0))
        assertEquals(AlertLevel.RED, FuelTrimMonitor.level(16.0, 5.0))
        assertNull(FuelTrimMonitor.usual(listOf(1.0, 2.0)))
        assertEquals(20.0, FuelTrimMonitor.usual(listOf(30.0, 20.0, 19.0))!!, 0.0)
    }
    @Test fun reliableReadingNeedsEverything() {
        val m = FuelTrimMonitor()
        fun st(t: Int, c: Double, l: LoopStatus) = VehicleState(t * 1000L, rpm = 1500.0, speed = 70.0, coolant = c, ltft = 20.0, stft = 1.0, loop = l)
        for (t in 0..12) m.add(st(t, 86.0, LoopStatus.CLOSED))
        assertTrue(m.missing().toString(), m.missing().isEmpty())
        m.add(st(13, 60.0, LoopStatus.OPEN_COLD)); assertEquals(2, m.missing().size)
    }
    @Test fun alertSpokenOnce() {
        val g = AlertGate(10_000)
        assertTrue(g.shouldAnnounce("x", true, 0)); assertFalse(g.shouldAnnounce("x", true, 20_000))
        g.shouldAnnounce("x", false, 21_000); assertTrue(g.shouldAnnounce("x", true, 40_000))
    }
    @Test fun simulatorStaysPlausible() {
        val sim = PriusSimulator(); val r = TripRecorder(); val f = FuelTrimMonitor(); val modes = mutableSetOf<DriveMode>()
        var reliable = 0; var last: VehicleState? = null
        for (i in 0..9000) {
            val x = sim.step(0.1, i * 100L); r.add(x); f.add(x); modes += x.mode; last = x
            if (f.missing().isEmpty()) reliable++
            assertTrue(x.rpm!! in 0.0..5000.0 && x.speed!! in 0.0..111.0 && x.soc!! in 40.0..80.0)
            assertTrue(x.blocks.all { b -> b in 13.0..18.5 })
        }
        println("simulateur : $modes, fiable=${reliable / 10}s, ${r.summary()}, fin=$last")
        assertEquals(DriveMode.entries.toSet(), modes); assertTrue(reliable > 50)
        sim.overheat = true; var y = last!!
        for (i in 1..600) y = sim.step(0.1, 900_000L + i * 100)
        assertTrue(y.hvTempMax!! > 42)
    }
    @Test fun zones() {
        val z = ZoneTracker()
        fun x(kw: Double, v: Double = 50.0) = VehicleState(0, rpm = 0.0, speed = v, load = 0.0, hvPower = kw)
        assertEquals(DriveZone.READY, z.update(x(0.0, 0.0)))
        assertEquals(DriveZone.CHARGE, z.update(x(-8.0)))
        assertEquals(DriveZone.ECO, z.update(x(17.0)))
        assertEquals(DriveZone.POWER, z.update(x(21.0)))
        assertEquals(DriveZone.POWER, z.update(x(17.0))) // reste stable entre les deux seuils
        assertEquals(DriveZone.ECO, z.update(x(14.0)))
        val sim = PriusSimulator(); val t = ZoneTracker()
        val seen = (0..2340).map { t.update(sim.step(0.1, it * 100L)) }
        println(seen.groupingBy { it }.eachCount())
        assertEquals(DriveZone.entries.toSet(), seen.toSet())
    }
    /** Téléphone debout, incliné, puis à plat : les G doivent rester ceux de la voiture. */
    @Test fun gForceCorrectsTilt() {
        for (deg in listOf(0.0, 20.0, 45.0, 90.0)) {
            val a = Math.toRadians(deg); val c = Math.cos(a); val n = Math.sin(a)
            // « Haut » et « devant » de la voiture, exprimés dans les axes de l'écran
            val up = listOf(0.0, c, n); val fw = listOf(0.0, n, -c)
            fun read(long: Double, lat: Double) = List(3) { 9.80665 * (up[it] + long * fw[it] + if (it == 0) lat else 0.0) }
            val e = GForceEstimator(samples = 10)
            repeat(10) { val v = read(0.0, 0.0); e.add(v[0], v[1], v[2], 0.02, true) }
            var g = GVector()
            repeat(200) { val v = read(-0.4, 0.2); g = e.add(v[0], v[1], v[2], 0.02, false)!! }
            assertEquals("inclinaison $deg", -0.4, g.long, 0.001); assertEquals(0.2, g.lat, 0.001)
        }
    }
    @Test fun consumption() {
        assertNull(FuelTrimMonitor.litresPer100(10.0, 1500.0, 0.0, 0.7))
        assertEquals(0.0, FuelTrimMonitor.litresPer100(0.0, 0.0, 50.0, 0.7)!!, 0.0)
        assertEquals(3.79, FuelTrimMonitor.litresPer100(10.0, 1500.0, 90.0, 0.0)!!, 0.05) // 10 g/s à 90 km/h
        assertTrue(FuelTrimMonitor.litresPer100(10.0, 1500.0, 90.0, 0.7)!! > 4.4)
    }
    @Test fun smootherConverges() {
        val s = Smoother(0.1); repeat(120) { s.step(100.0, 1 / 60.0) }
        assertEquals(100.0, s.value, 0.01)
    }
}
