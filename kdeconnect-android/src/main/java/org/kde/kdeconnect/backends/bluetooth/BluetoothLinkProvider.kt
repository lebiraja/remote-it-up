/*
 * SPDX-FileCopyrightText: 2016 Saikrishna Arcot <saiarcot895@gmail.com>
 * SPDX-FileCopyrightText: 2024 Rob Emery <git@mintsoft.net>
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.backends.bluetooth

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.net.Network
import android.util.Base64
import android.util.Log
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import org.kde.kdeconnect.DeviceInfo
import org.kde.kdeconnect.NetworkPacket
import org.kde.kdeconnect.backends.BaseLinkProvider
import org.kde.kdeconnect.extensions.closeSafe
import org.kde.kdeconnect.helpers.DeviceHelper
import org.kde.kdeconnect.helpers.ThreadHelper
import org.kde.kdeconnect.helpers.TrustedDevices
import org.kde.kdeconnect.helpers.security.SslHelper
import org.kde.kdeconnect.ui.SettingsFragment
import java.io.Closeable
import java.io.IOException
import java.io.InputStreamReader
import java.io.Reader
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.UUID
import kotlin.text.Charsets.UTF_8

class BluetoothLinkProvider(private val context: Context) : BaseLinkProvider() {
    private val visibleDevices: MutableMap<String, BluetoothLink> = HashMap()
    private val sockets: MutableMap<BluetoothDevice?, BluetoothSocket> = HashMap()
    private val bluetoothAdapter: BluetoothAdapter? = BluetoothAdapter.getDefaultAdapter()
    private var serverRunnable: ServerRunnable? = null

    @Throws(CertificateException::class)
    private fun addLink(identityPacket: NetworkPacket, link: BluetoothLink) {
        val deviceId = identityPacket.getString("deviceId")
        Log.i("BluetoothLinkProvider", "addLink to $deviceId")
        val oldLink = visibleDevices[deviceId]
        if (oldLink == link) {
            Log.e("BluetoothLinkProvider", "oldLink == link. This should not happen!")
            return
        }
        synchronized(visibleDevices) { visibleDevices.put(deviceId, link) }
        onConnectionReceived(link)
        link.startListening()
        link.packetReceived(identityPacket)
        if (oldLink != null) {
            Log.i("BluetoothLinkProvider", "Removing old connection to same device")
            oldLink.disconnect()
        }
    }

    init {
        if (bluetoothAdapter == null) {
            Log.e("BluetoothLinkProvider", "No bluetooth adapter found.")
        }
    }

    @Synchronized
    override fun onStart() {
        if (serverRunnable != null) {
            return // Already started
        }

        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        if (!preferences.getBoolean(SettingsFragment.KEY_BLUETOOTH_ENABLED, true)) {
            return
        }
        if (bluetoothAdapter == null || !bluetoothAdapter.isEnabled) {
            return
        }
        if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            return
        }
        Log.i("BluetoothLinkProvider", "onStart called")

        // The laptop calls us. Looking for it from here would page every paired computer
        // each time the screen turns on.
        serverRunnable = ServerRunnable()
        ThreadHelper.runOnNewThread(serverRunnable!!)
    }

    @Synchronized
    override fun onNetworkChange(network: Network?) {
        // Keep a working server: this runs every time the screen turns on
        val enabled = PreferenceManager.getDefaultSharedPreferences(context).getBoolean(SettingsFragment.KEY_BLUETOOTH_ENABLED, true)
        if (!enabled || serverRunnable?.ended == true) {
            onStop()
        }
        onStart()
    }

    @Synchronized
    override fun onStop() {
        if (serverRunnable == null) {
            return
        }
        Log.i("BluetoothLinkProvider", "onStop called")
        serverRunnable?.stopProcessing()
        serverRunnable = null
    }

    override val name: String = "BluetoothLinkProvider"

    override val priority: Int = 10

    fun disconnectedLink(link: BluetoothLink, remoteAddress: BluetoothDevice?) {
        Log.i("BluetoothLinkProvider", "disconnectedLink called")
        synchronized(sockets) { sockets.remove(remoteAddress) }
        synchronized(visibleDevices) { visibleDevices.remove(link.deviceId) }
        onConnectionLost(link)
    }

    private fun isCertificateValid(deviceInfo: DeviceInfo): Boolean {
        val certDeviceId = SslHelper.getCommonNameFromCertificate(deviceInfo.certificate as X509Certificate)
        if (certDeviceId != deviceInfo.id) {
            Log.w("BluetoothLinkProvider", "DeviceID in cert doesn't match deviceID in identity packet: ${deviceInfo.id} vs $certDeviceId")
            return false
        }
        if (TrustedDevices.isTrustedDevice(context, deviceInfo.id)
            && deviceInfo.certificate != TrustedDevices.getDeviceCertificate(context, deviceInfo.id)) {
            Log.w("BluetoothLinkProvider", "Certificate doesn't match the one stored for trusted device ${deviceInfo.id}")
            return false
        }
        return true
    }

    private fun rejectConnection(device: BluetoothDevice?, socket: BluetoothSocket, connection: Closeable) {
        connection.closeSafe()
        // Only remove the entry if it's still ours, so we don't drop the socket of an existing link
        synchronized(sockets) { sockets.remove(device, socket) }
    }

    private inner class ServerRunnable : Runnable {
        @Volatile
        private var continueProcessing = true

        /** Set when the server is gone, eg: because Bluetooth was turned off */
        @Volatile
        var ended = false
            private set
        private var serverSocket: BluetoothServerSocket? = null

        // Synchronized with the socket being stored in run()
        @Synchronized
        fun stopProcessing() {
            continueProcessing = false
            serverSocket?.closeSafe()
        }

        override fun run() {
            try {
                serve()
            } finally {
                ended = true
            }
        }

        private fun serve() {
            val socket = try {
                bluetoothAdapter!!.listenUsingRfcommWithServiceRecord("KDE Connect", SERVICE_UUID)
            } catch (e: IOException) {
                Log.e("KDEConnect", "Exception", e)
                return
            } catch (e: SecurityException) {
                Log.e("KDEConnect", "Security Exception for CONNECT", e)

                PreferenceManager.getDefaultSharedPreferences(context).edit {
                    putBoolean(SettingsFragment.KEY_BLUETOOTH_ENABLED, false)
                }

                return
            }
            synchronized(this) {
                if (!continueProcessing) {
                    socket.closeSafe()
                    return
                }
                serverSocket = socket
            }
            try {
                while (continueProcessing) {
                    val clientSocket = socket.accept()
                    try {
                        connect(clientSocket)
                    } catch (e: Exception) {
                        // connect() already logged and cleaned up, keep accepting other peers.
                    }
                }
            } catch (e: Exception) {
                Log.d("BTLinkProvider/Server", "Bluetooth Server error", e)
            } finally {
                socket.closeSafe()
            }
        }

        @Throws(Exception::class)
        private fun connect(socket: BluetoothSocket) {
            synchronized(sockets) {
                if (sockets.containsKey(socket.remoteDevice)) {
                    Log.i("BTLinkProvider/Server", "Received duplicate connection from ${socket.remoteDevice.address}")
                    socket.closeSafe()
                    return
                } else {
                    sockets.put(socket.remoteDevice, socket)
                }
            }
            Log.i("BTLinkProvider/Server", "Received connection from ${socket.remoteDevice.address}")

            //Delay to let bluetooth initialize stuff correctly
            try {
                Thread.sleep(500)
            } catch (e: Exception) {
                rejectConnection(socket.remoteDevice, socket, socket)
                throw e
            }
            var connection: ConnectionMultiplexer? = null
            try {
                connection = ConnectionMultiplexer(socket)
                val outputStream = connection.defaultOutputStream
                val inputStream = connection.defaultInputStream

                val myDeviceInfo = DeviceHelper.getDeviceInfo(context)
                val np = myDeviceInfo.toIdentityPacket()
                val myCertificate = Base64.encodeToString(SslHelper.certificate.encoded, 0)
                val pemEncodedCertificate = "-----BEGIN CERTIFICATE-----\n$myCertificate\n-----END CERTIFICATE-----\n"

                np["certificate"] = pemEncodedCertificate

                val message = np.serialize().toByteArray(UTF_8)
                outputStream.write(message)
                outputStream.flush()
                Log.i("BTLinkProvider/Server", "Sent identity packet")

                // Listen for the response
                val sb = StringBuilder()
                val reader: Reader = InputStreamReader(inputStream, UTF_8)
                var charsRead = 0
                val buf = CharArray(512)
                while (sb.lastIndexOf("\n") == -1 && reader.read(buf).also { charsRead = it } != -1) {
                    sb.append(buf, 0, charsRead)
                }
                val response = sb.toString().substringBefore('\n') // the last chunk may contain the start of the next packet
                val identityPacket = NetworkPacket.unserialize(response)
                if (!DeviceInfo.isValidIdentityPacket(identityPacket)) {
                    Log.w("BTLinkProvider/Server", "Invalid identity packet received.")
                    rejectConnection(socket.remoteDevice, socket, connection)
                    return
                }
                Log.i("BTLinkProvider/Server", "Received identity packet")
                val pemEncodedCertificateString = identityPacket.getString("certificate")
                val base64CertificateString = pemEncodedCertificateString
                        .replace("-----BEGIN CERTIFICATE-----\n", "")
                        .replace("-----END CERTIFICATE-----\n", "")
                val pemEncodedCertificateBytes = Base64.decode(base64CertificateString, 0)
                val certificate = SslHelper.parseCertificate(pemEncodedCertificateBytes)
                val deviceInfo = DeviceInfo.fromIdentityPacketAndCert(identityPacket, certificate)
                if (!isCertificateValid(deviceInfo)) {
                    rejectConnection(socket.remoteDevice, socket, connection)
                    return
                }
                Log.i("BTLinkProvider/Server", "About to create link")
                val link = BluetoothLink(context, connection,
                        inputStream, outputStream, socket.remoteDevice,
                        deviceInfo, this@BluetoothLinkProvider)
                Log.i("BTLinkProvider/Server", "About to addLink")
                addLink(identityPacket, link)
                Log.i("BTLinkProvider/Server", "Link Added")
            } catch (e: Exception) {
                Log.i("BTLinkProvider/Server", "Exception thrown, removing socket", e)
                rejectConnection(socket.remoteDevice, socket, connection ?: socket)
                throw e
            }
        }
    }

    companion object {
        private val SERVICE_UUID = UUID.fromString("185f3df4-3268-4e3f-9fca-d4d5059915bd")
    }
}
