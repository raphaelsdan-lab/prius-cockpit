package fr.priuscockpit

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import fr.priuscockpit.core.Fill
import fr.priuscockpit.core.FuelLog
import fr.priuscockpit.core.TripLog
import java.io.File

/** Fichiers locaux de l'app. Rien ne quitte le téléphone sauf par le bouton de partage. */
class Store(private val context: Context) {
    private val trips = File(context.filesDir, "trips").apply { mkdirs() }
    private val fillsFile = File(context.filesDir, "fills.json")

    fun saveTrip(t: TripLog) = write(File(trips, "${t.startMs}.json"), t.toJson())
    fun trip(id: Long): TripLog? = File(trips, "$id.json").takeIf { it.exists() }?.let { TripLog.fromJson(it.readText()) }
    fun deleteTrip(id: Long) { File(trips, "$id.json").delete() }

    /** Tous les trajets, du plus récent au plus ancien, sans leurs courbes pour rester léger. */
    fun tripHeads(): List<TripLog> = trips.listFiles { f -> f.extension == "json" }.orEmpty()
        .mapNotNull { TripLog.fromJson(it.readText())?.copy(rows = emptyList()) }.sortedByDescending { it.startMs }

    fun fills(): List<Fill> = if (fillsFile.exists()) FuelLog.fromJson(fillsFile.readText()) else emptyList()
    fun saveFills(f: List<Fill>) = write(fillsFile, FuelLog.toJson(f))

    /** Écrit à côté puis remplace, pour ne jamais laisser un fichier à moitié écrit. */
    private fun write(target: File, text: String) {
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(target)) { target.writeText(text); tmp.delete() }
    }

    companion object {
        fun shareFile(c: Context, name: String, text: String, mime: String) {
            val f = File(File(c.cacheDir, "share").apply { mkdirs() }, name)
            f.writeText("\uFEFF" + text) // marque UTF-8 : Excel affiche alors bien les accents
            val uri = FileProvider.getUriForFile(c, "fr.priuscockpit.files", f)
            val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            c.startActivity(Intent.createChooser(send, "Partager"))
        }

        fun shareText(c: Context, text: String) {
            c.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Partager"))
        }
    }
}
