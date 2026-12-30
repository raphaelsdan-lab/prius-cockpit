package fr.priuscockpit.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale
import kotlin.math.roundToLong

/** Colonnes enregistrées chaque seconde pendant un trajet. */
enum class Track(val label: String, val unit: String, val read: (VehicleState) -> Double?) {
    SPEED("Vitesse", "km/h", { it.speed }),
    RPM("Régime", "tr/min", { it.rpm }),
    COOLANT("Temp. moteur", "°C", { it.coolant }),
    HV_TEMP("Temp. batterie", "°C", { it.hvTempMax }),
    SOC("Charge batterie", "%", { it.soc }),
    HV_POWER("Puissance batterie", "kW", { it.hvPower }),
    LTFT("Correction lente", "%", { it.ltft }),
    STFT("Correction rapide", "%", { it.stft }),
    VOLTS("Circuit 12 V", "V", { it.volts12 }),
    ACCEL("Accélérateur", "%", { it.accel }),
    BRAKE_REGEN("Frein électrique", "Nm", { it.brakeRegen }),
    BRAKE_PADS("Plaquettes", "Nm", { it.brakePads }),
    STEERING("Volant", "°", { it.steering }),
}

/** Trajet enregistré. [startMs] sert d'identifiant. */
data class TripLog(
    val startMs: Long, val demo: Boolean,
    val distanceKm: Double, val movingS: Double, val stoppedS: Double,
    val avgMovingKmh: Double?, val avgTotalKmh: Double?, val maxKmh: Double?, val minMovingKmh: Double?,
    val evShare: Double?, val engineStarts: Int,
    /** Une ligne par seconde : temps en secondes, puis les colonnes de [Track]. */
    val rows: List<List<Double?>>,
) {
    fun column(t: Track): List<Double?> = rows.map { it.getOrNull(t.ordinal + 1) }

    fun toJson(): String = JsonObject(
        mapOf(
            "version" to JsonPrimitive(1), "startMs" to JsonPrimitive(startMs), "demo" to JsonPrimitive(demo),
            "distanceKm" to num(distanceKm), "movingS" to num(movingS), "stoppedS" to num(stoppedS),
            "avgMovingKmh" to num(avgMovingKmh), "avgTotalKmh" to num(avgTotalKmh), "maxKmh" to num(maxKmh),
            "minMovingKmh" to num(minMovingKmh), "evShare" to num(evShare), "engineStarts" to JsonPrimitive(engineStarts),
            "rows" to JsonArray(rows.map { r -> JsonArray(r.map { num(it) }) }),
        ),
    ).toString()

    /** CSV lisible par Excel en français : point-virgule et virgule décimale. */
    fun toCsv(): String = buildString {
        append("Temps (s)")
        for (t in Track.entries) append(";${t.label} (${t.unit})")
        for (r in rows) {
            append("\r\n")
            append(r.joinToString(";") { v -> v?.let { String.format(Locale.FRANCE, "%.2f", it) }.orEmpty() })
        }
    }

    companion object {
        fun of(startMs: Long, demo: Boolean, s: TripSummary, rows: List<List<Double?>>) = TripLog(
            startMs, demo, s.distanceKm, s.movingS, s.stoppedS, s.avgMovingKmh, s.avgTotalKmh, s.maxKmh, s.minMovingKmh, s.evShare, s.engineStarts, rows,
        )

        /** Null si le fichier est abîmé : un trajet illisible ne doit pas empêcher d'ouvrir les autres. */
        fun fromJson(text: String): TripLog? = runCatching {
            val o = Json.parseToJsonElement(text).jsonObject
            fun d(k: String) = o[k]?.jsonPrimitive?.doubleOrNull
            TripLog(
                o.getValue("startMs").jsonPrimitive.content.toLong(), o["demo"]?.jsonPrimitive?.content == "true",
                d("distanceKm")!!, d("movingS")!!, d("stoppedS")!!, d("avgMovingKmh"), d("avgTotalKmh"), d("maxKmh"), d("minMovingKmh"),
                d("evShare"), d("engineStarts")!!.toInt(),
                o.getValue("rows").jsonArray.map { r -> r.jsonArray.map { it.jsonPrimitive.doubleOrNull } },
            )
        }.getOrNull()

        private fun num(v: Double?): JsonElement = if (v == null) JsonNull else JsonPrimitive((v * 1000).roundToLong() / 1000.0)
    }
}

/** Un plein. [price] : montant total payé, facultatif. */
data class Fill(val dateMs: Long, val km: Int, val e85: Double, val sp95: Double, val price: Double?) {
    val litres get() = e85 + sp95
    val e85Share get() = if (litres > 0) e85 / litres else 0.0
}

data class FillStat(val fill: Fill, val litresPer100: Double?, val eurosPer100: Double?)

object FuelLog {
    /** Consommation entre deux pleins. Juste seulement si le réservoir est rempli à ras à chaque fois. */
    fun stats(fills: List<Fill>): List<FillStat> {
        val s = fills.sortedBy { it.km }
        return s.mapIndexed { i, f ->
            val km = if (i == 0) 0 else f.km - s[i - 1].km
            if (km <= 0) FillStat(f, null, null) else FillStat(f, f.litres / km * 100, f.price?.let { it / km * 100 })
        }
    }

    fun toJson(fills: List<Fill>): String = JsonArray(fills.map {
        JsonArray(listOf(JsonPrimitive(it.dateMs), JsonPrimitive(it.km), JsonPrimitive(it.e85), JsonPrimitive(it.sp95), it.price?.let { p -> JsonPrimitive(p) } ?: JsonNull))
    }).toString()

    fun fromJson(text: String): List<Fill> = runCatching {
        Json.parseToJsonElement(text).jsonArray.map { e ->
            val a = e.jsonArray
            Fill(a[0].jsonPrimitive.content.toLong(), a[1].jsonPrimitive.content.toInt(), a[2].jsonPrimitive.content.toDouble(), a[3].jsonPrimitive.content.toDouble(), a[4].jsonPrimitive.doubleOrNull)
        }
    }.getOrDefault(emptyList())
}
