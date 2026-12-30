package fr.priuscockpit

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

private val required = if (Build.VERSION.SDK_INT >= 31) listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
else listOf(Manifest.permission.ACCESS_FINE_LOCATION)

/** Autorisations à demander : Bluetooth, plus les notifications qui restent facultatives. */
val bluetoothPermissions: Array<String> =
    (required + if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()).toTypedArray()

fun canUseBluetooth(c: Context) = required.all { ContextCompat.checkSelfPermission(c, it) == PackageManager.PERMISSION_GRANTED }
