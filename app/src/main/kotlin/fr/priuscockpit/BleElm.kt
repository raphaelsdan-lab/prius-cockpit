package fr.priuscockpit

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import fr.priuscockpit.core.ElmTransport
import fr.priuscockpit.core.LinkLostException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

data class FoundDevice(val name: String, val address: String, val rssi: Int) {
    /** Noms habituels des adaptateurs Vgate et compatibles. */
    val likely get() = Regex("(?i)v-?link|icar|vgate|obd|elm").containsMatchIn(name)
}

/** Liaison Bluetooth Low Energy avec l'adaptateur. Un objet par connexion. */
@SuppressLint("MissingPermission") // Les autorisations sont vérifiées par l'écran de connexion.
class BleElm(private val context: Context) : ElmTransport {
    private var gatt: BluetoothGatt? = null
    private var writer: BluetoothGattCharacteristic? = null
    private val connected = CompletableDeferred<Unit>()
    private val discovered = CompletableDeferred<Unit>()
    private val subscribed = CompletableDeferred<Unit>()
    private val written = Channel<Unit>(Channel.CONFLATED)
    private val replies = Channel<String>(Channel.UNLIMITED)
    private val buffer = StringBuilder()

    suspend fun connect(address: String) {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null || !adapter.isEnabled) throw LinkLostException("Le Bluetooth du téléphone est coupé")
        try {
            gatt = adapter.getRemoteDevice(address).connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            withTimeout(15_000) { connected.await() }
            withTimeout(10_000) { discovered.await() }
            val g = gatt ?: throw LinkLostException("Connexion impossible")
            val (notify, write) = pick(g) ?: throw LinkLostException("Cet appareil n'est pas un adaptateur OBD2 reconnu")
            writer = write
            g.setCharacteristicNotification(notify, true)
            notify.getDescriptor(CCCD)?.let { d ->
                val value = if (notify.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0)
                    BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                writeDescriptor(g, d, value)
                withTimeout(5_000) { subscribed.await() }
            }
            g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
        } catch (_: TimeoutCancellationException) {
            throw LinkLostException("L'adaptateur ne répond pas. Vérifie qu'il est branché et qu'aucune autre app ne l'utilise")
        }
    }

    /** Vgate en premier, puis les autres adaptateurs courants, puis n'importe quel couple lecture/écriture. */
    private fun pick(g: BluetoothGatt): Pair<BluetoothGattCharacteristic, BluetoothGattCharacteristic>? {
        fun pair(service: android.bluetooth.BluetoothGattService): Pair<BluetoothGattCharacteristic, BluetoothGattCharacteristic>? {
            val notify = service.characteristics.firstOrNull {
                it.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
            } ?: return null
            val write = service.characteristics.filter {
                it.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
            }.let { w -> w.firstOrNull { it.uuid != notify.uuid } ?: w.firstOrNull() } ?: return null
            return notify to write
        }
        return SERVICES.firstNotNullOfOrNull { id -> g.getService(id)?.let(::pair) }
            ?: g.services.filterNot { it.uuid.toString().startsWith("000018") && it.uuid !in SERVICES }.firstNotNullOfOrNull(::pair)
    }

    override suspend fun exchange(command: String, timeoutMs: Long): String? {
        val g = gatt ?: throw LinkLostException("Adaptateur déconnecté")
        val w = writer ?: throw LinkLostException("Adaptateur déconnecté")
        while (replies.tryReceive().isSuccess) Unit // jette une réponse arrivée trop tard
        synchronized(buffer) { buffer.clear() }
        for (part in "$command\r".toByteArray(Charsets.US_ASCII).asList().chunked(20)) {
            written.tryReceive()
            if (!write(g, w, part.toByteArray())) return null
            withTimeoutOrNull(2_000) { written.receive() } ?: return null
        }
        return withTimeoutOrNull(timeoutMs) { replies.receive() }
    }

    override suspend fun listen(command: String, ms: Long): String? {
        val g = gatt ?: throw LinkLostException("Adaptateur déconnecté")
        val w = writer ?: throw LinkLostException("Adaptateur déconnecté")
        while (replies.tryReceive().isSuccess) Unit
        synchronized(buffer) { buffer.clear() }
        written.tryReceive()
        if (!write(g, w, "$command\r".toByteArray(Charsets.US_ASCII))) return null
        withTimeoutOrNull(2_000) { written.receive() } ?: return null
        delay(ms)
        // N'importe quel caractère arrête l'écoute ; l'adaptateur rend alors la main avec « > ».
        written.tryReceive()
        write(g, w, "\r".toByteArray(Charsets.US_ASCII))
        return withTimeoutOrNull(1_500) { replies.receive() }
    }

    fun close() {
        lost("Adaptateur déconnecté")
        gatt?.let { it.disconnect(); it.close() }
        gatt = null
    }

    private fun lost(reason: String) {
        val e = LinkLostException(reason)
        connected.completeExceptionally(e); discovered.completeExceptionally(e); subscribed.completeExceptionally(e)
        written.close(e); replies.close(e)
    }

    @Suppress("DEPRECATION")
    private fun write(g: BluetoothGatt, c: BluetoothGattCharacteristic, bytes: ByteArray): Boolean {
        val type = if (c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0)
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        if (Build.VERSION.SDK_INT >= 33) return g.writeCharacteristic(c, bytes, type) == 0
        c.writeType = type
        c.value = bytes
        return g.writeCharacteristic(c)
    }

    @Suppress("DEPRECATION")
    private fun writeDescriptor(g: BluetoothGatt, d: BluetoothGattDescriptor, value: ByteArray) {
        if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(d, value) else { d.value = value; g.writeDescriptor(d) }
    }

    private fun received(value: ByteArray) {
        synchronized(buffer) {
            buffer.append(String(value, Charsets.US_ASCII))
            while (true) {
                val end = buffer.indexOf(">")
                if (end < 0) break
                replies.trySend(buffer.substring(0, end + 1))
                buffer.delete(0, end + 1)
            }
        }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) { connected.complete(Unit); g.discoverServices() }
            else if (newState == BluetoothProfile.STATE_DISCONNECTED) lost("Connexion Bluetooth perdue")
        }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) { discovered.complete(Unit) }
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) { subscribed.complete(Unit) }
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) { written.trySend(Unit) }
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) = received(value)
        @Deprecated("Android 12 et avant")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT < 33) c.value?.let(::received)
        }
    }

    companion object {
        private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private val SERVICES: List<UUID> = listOf(
            "000018f0-0000-1000-8000-00805f9b34fb", "e7810a71-73ae-499d-8c15-faa9aef0c3f2",
            "0000fff0-0000-1000-8000-00805f9b34fb", "0000ffe0-0000-1000-8000-00805f9b34fb",
        ).map(UUID::fromString)

        /** Appareils à portée, adaptateurs probables en premier. S'arrête quand on cesse d'écouter. */
        @SuppressLint("MissingPermission")
        fun scan(context: Context): Flow<List<FoundDevice>> = callbackFlow {
            val scanner = context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner
            if (scanner == null) { close(LinkLostException("Le Bluetooth du téléphone est coupé")); return@callbackFlow }
            val found = linkedMapOf<String, FoundDevice>()
            val cb = object : ScanCallback() {
                override fun onScanResult(type: Int, r: ScanResult) {
                    val name = r.scanRecord?.deviceName ?: r.device.name ?: return
                    found[r.device.address] = FoundDevice(name, r.device.address, r.rssi)
                    trySend(found.values.sortedWith(compareByDescending<FoundDevice> { it.likely }.thenByDescending { it.rssi }))
                }
                override fun onScanFailed(code: Int) { close(LinkLostException("La recherche Bluetooth a échoué. Attends 30 secondes et réessaie")) }
            }
            scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), cb)
            awaitClose { runCatching { scanner.stopScan(cb) } }
        }
    }
}
