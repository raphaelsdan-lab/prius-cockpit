package fr.priuscockpit.core

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Prius 2 simulée pour le mode démo. Trajet en boucle : ville, feux, route, freinages. Valeurs plausibles, pas mesurées. */
class PriusSimulator {
    /** Force une montée en température de la batterie HT pour essayer les alertes. */
    var overheat = false
    /** 0 = automatique, 1 à 6 = niveau demandé. */
    var fanRequest = 0

    /** G simulés du dernier pas. */
    var g = GVector(); private set

    private val route = listOf(
        0 to 0, 5 to 0, 14 to 28, 24 to 32, 31 to 0, 37 to 0, 50 to 52, 72 to 50, 80 to 30, 88 to 0, 95 to 0,
        112 to 84, 145 to 88, 160 to 110, 180 to 108, 196 to 50, 214 to 48, 226 to 0, 234 to 0,
    )
    private var t = 0.0
    private var speed = 0.0; private var coolant = 24.0; private var hvTemp = 27.0; private var soc = 58.0
    private var rpm = 0.0; private var engine = false; private var sinceSwitch = 0.0

    fun step(dt: Double, timeMs: Long): VehicleState {
        t += dt; sinceSwitch += dt
        val v = if (launch >= 0) launchSpeed(dt) else profile(t % route.last().first)
        val holding = launch >= stopAt + 0.4 && launch < goAt
        val accel = (v - speed) / 3.6 / max(dt, 1e-3)
        speed = v
        val ms = v / 3.6
        g = GVector(accel / 9.81, if (v > 15) 0.22 * sin(t * 0.35) * min(1.0, 60 / v) else 0.0)
        val demand = (1400 * accel * ms + 0.5 * 1.2 * 0.58 * ms * ms * ms + 1400 * 9.81 * 0.010 * ms) / 1000 + 0.4

        val want = launch >= stopAt || demand > 11 || soc < 46 || v > 66 || (coolant < 45 && v > 5)
        if (want != engine && (sinceSwitch > 2.5 || want)) { engine = want; sinceSwitch = 0.0 }
        val enginePower = if (engine) (demand + (60 - soc).coerceIn(-4.0, 3.0)).coerceIn(2.0, 57.0) else 0.0
        val targetRpm = if (holding) 2500.0 else if (engine) 1150 + enginePower * 62 else 0.0
        rpm += (targetRpm - rpm) * min(1.0, dt * 3)
        if (!engine && rpm < 250) rpm = 0.0

        val hv = (demand - enginePower).coerceIn(-21.0, 21.0)
        soc = (soc - hv * dt / 3600 / 1.3 * 100).coerceIn(40.0, 80.0)
        coolant += ((if (engine) 87.0 else 78.0) - coolant) * dt / (if (engine) 45 else 400)
        val fan = if (fanRequest in 1..6) fanRequest else when { hvTemp > 44 -> 6; hvTemp > 40 -> 4; hvTemp > 36 -> 2; hvTemp > 33 -> 1; else -> 0 }
        val hvTarget = (if (overheat) 56.0 else 35.0) - fan * 1.3
        hvTemp += (hvTarget - hvTemp) * dt / (if (overheat) 25 else 160)

        // Freinage : l'électrique d'abord, dans ses limites de couple et de puissance, les plaquettes pour le reste
        val mg2 = max(v * 35.7, 60.0)
        val braking = if (accel < -0.25) (-demand).coerceAtLeast(0.0) * 9549 / mg2 else 0.0
        val fade = ((v - 6) / 8).coerceIn(0.0, 1.0)
        val regen = minOf(braking, 160.0, 19 * 9549 / mg2) * fade
        val pads = if (holding) 300.0 else braking - regen
        val pedal = if (launch >= stopAt + 0.4) 100.0 else if (accel < -0.25) 0.0 else (max(0.0, demand) / 50 * 100).coerceAtMost(100.0)
        val wheel = if (v > 15) Math.toDegrees(g.lat * 9.81 * 2.7 * 15 / (ms * ms)).coerceIn(-300.0, 300.0) else 0.0

        val volts = 15.6 + (soc - 58) * 0.012 - hv * 0.055
        val warm = coolant > 60
        return VehicleState(
            timeMs = timeMs, rpm = rpm, speed = v, coolant = coolant, intake = 19 + 4 * sin(t / 60),
            load = if (engine) (enginePower / 57 * 80 + 18).coerceAtMost(100.0) else 0.0,
            stft = if (engine && warm) 2.2 * sin(t * 0.9) else 0.0,
            ltft = if (warm) 19.5 + sin(t / 40) else 14.0,
            loop = if (engine && warm && demand > 0) LoopStatus.CLOSED else if (warm) LoopStatus.OPEN_LOAD else LoopStatus.OPEN_COLD,
            volts12 = 13.9 + 0.08 * sin(t / 7), soc = soc, hvPower = hv,
            hvTemps = listOf(hvTemp - 0.8, hvTemp, hvTemp - 0.3),
            blocks = List(14) { i -> volts + 0.04 * sin(i * 2.1) - if (i == 9) 0.12 + max(0.0, hv) * 0.008 else 0.0 },
            fanLevel = fan, maf = if (engine) 1.0 + enginePower else 0.0,
            accel = pedal, brakeRegen = regen, brakePads = pads, steering = wheel,
            chargeBars = bars.update(soc),
            resistances = List(14) { if (it == 9) 26.0 else 22.0 + it % 3 },
            driveTemps = listOf(41 + speed / 8, 46 + speed / 6, 38 + speed / 10, 39 + speed / 9),
        )
    }

    private var launch = -1.0
    private val bars = ChargeBars()

    /** Rejoue un départ frein + accélérateur : arrêt, maintien vers 2 500 tr/min, puis pleine puissance. */
    fun startLaunch() { launch = 0.0; launchFrom = speed; stopAt = max(2.0, speed / 24); goAt = stopAt + 3.6; coolant = max(coolant, 82.0) }
    private var launchFrom = 0.0
    private var stopAt = 2.0; private var goAt = 5.6

    private fun launchSpeed(dt: Double): Double {
        launch += dt
        val v = when {
            launch < stopAt -> launchFrom * (1 - launch / stopAt)
            launch < goAt -> 0.0
            else -> 118 * (1 - exp(-(launch - goAt) / 5.8))
        }
        if (v >= 108) { launch = -1.0; t = 160.0 } // on reprend la route à la même vitesse
        return v
    }

    private fun profile(x: Double): Double {
        val i = route.indexOfLast { it.first <= x }.coerceIn(0, route.size - 2)
        val (t0, v0) = route[i]; val (t1, v1) = route[i + 1]
        val f = ((x - t0) / (t1 - t0)).coerceIn(0.0, 1.0)
        return v0 + (v1 - v0) * (f * f * (3 - 2 * f))
    }
}
