package fr.priuscockpit

import android.app.Application

class PriusApp : Application() {
    /** Vit aussi longtemps que l'app : la lecture continue si l'écran s'éteint pendant un trajet. */
    val model: AppModel by lazy { AppModel(this) }
}
