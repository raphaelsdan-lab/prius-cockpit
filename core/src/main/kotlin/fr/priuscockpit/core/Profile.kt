package fr.priuscockpit.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** PID propriétaire Toyota. [validated] reste faux tant qu'il n'a pas été vérifié sur la voiture. */
data class ExtendedPid(
    val id: String, val name: String, val header: String, val request: String,
    val formula: String, val unit: String, val min: Double, val max: Double, val validated: Boolean,
) {
    private val compiled = Formula(formula)

    /** Null si la réponse est trop courte, ne correspond pas, ou donne une valeur hors plage. */
    fun decode(message: EcuMessage): Double? {
        val req = request.chunked(2).map { it.toInt(16) }
        if (message.ecu != header.toInt(16) + 8) return null
        val d = message.data
        if (d.size <= req.size || d[0] != req[0] + 0x40 || d.subList(1, req.size) != req.drop(1)) return null
        val v = compiled.eval(d.drop(req.size)) ?: return null
        return v.takeIf { it in min..max }
    }
}

object ProfileLoader {
    fun parse(json: String): List<ExtendedPid> =
        Json.parseToJsonElement(json).jsonObject.getValue("pids").jsonArray.map { e ->
            val o = e.jsonObject
            ExtendedPid(
                o.str("id"), o.str("name"), o.str("header"), o.str("request"), o.str("formula"), o.str("unit"),
                o.str("min").toDouble(), o.str("max").toDouble(), o["validated"]?.jsonPrimitive?.content == "true",
            )
        }

    fun prius2(): List<ExtendedPid> =
        parse(checkNotNull(javaClass.getResource("/prius2.json")) { "Profil Prius 2 absent" }.readText())

    private fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content
}

/** Petite calculatrice compatible Torque : A = 1er octet utile, AA = 27e ; + - * / et parenthèses. */
class Formula(private val source: String) {
    private class Missing : Exception()

    fun eval(bytes: List<Int>): Double? = try {
        Reader(source.filterNot { it.isWhitespace() }, bytes).run()
    } catch (_: Missing) { null }

    private class Reader(val s: String, val b: List<Int>) {
        var i = 0
        fun run(): Double {
            val v = sum()
            require(i == s.length) { "Formule invalide : $s" }
            return v
        }
        private fun sum(): Double {
            var v = product()
            while (i < s.length && s[i] in "+-") v = if (s[i++] == '+') v + product() else v - product()
            return v
        }
        private fun product(): Double {
            var v = atom()
            while (i < s.length && s[i] in "*/") v = if (s[i++] == '*') v * atom() else v / atom()
            return v
        }
        private fun atom(): Double {
            require(i < s.length) { "Formule invalide : $s" }
            val start = i
            return when {
                s[i] == '-' -> { i++; -atom() }
                s[i] == '(' -> { i++; val v = sum(); require(i < s.length && s[i++] == ')') { "Parenthèse manquante : $s" }; v }
                s[i].isDigit() || s[i] == '.' -> {
                    while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
                    s.substring(start, i).toDouble()
                }
                s[i] in 'A'..'Z' -> {
                    while (i < s.length && s[i] in 'A'..'Z') i++
                    val index = s.substring(start, i).fold(0) { a, c -> a * 26 + (c - 'A' + 1) } - 1
                    (b.getOrNull(index) ?: throw Missing()).toDouble()
                }
                else -> throw IllegalArgumentException("Formule invalide : $s")
            }
        }
    }
}
