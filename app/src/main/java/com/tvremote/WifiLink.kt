package com.tvremote

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.*
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.security.*
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.util.concurrent.*
import javax.net.ssl.*
import kotlin.concurrent.thread

/** Android TV / Google TV "Remote v2" protocol: pairing on port 6467, control on 6466. */
class WifiLink(
    private val host: String,
    private val askCode: ((String) -> Unit) -> Unit,
    private val status: (String) -> Unit
) : Link {
    private var socket: SSLSocket? = null
    private val io = Executors.newSingleThreadExecutor()
    @Volatile private var closed = false

    init {
        thread {
            try {
                val ctx = tls()
                // An unpaired phone is rejected here, so pair and try again
                var message = try { open(ctx) } catch (e: IOException) { pair(ctx); open(ctx) }
                while (!closed) {
                    handle(message)
                    message = socket!!.inputStream.message()
                }
            } catch (e: Exception) {
                if (!closed) status("Wi-Fi error: ${e.message}. Use the same Wi-Fi as the TV, then retry")
            }
        }
    }

    private fun open(ctx: SSLContext): ByteArray {
        val s = dial(ctx, 6466)
        socket = s
        s.startHandshake()
        return s.inputStream.message()
    }

    private fun dial(ctx: SSLContext, port: Int): SSLSocket {
        val plain = Socket()
        plain.connect(InetSocketAddress(host, port), 5000)
        return ctx.socketFactory.createSocket(plain, host, port, true) as SSLSocket
    }

    private fun tls(): SSLContext {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!store.containsAlias("tv")) KeyPairGenerator.getInstance("RSA", "AndroidKeyStore").apply {
            initialize(KeyGenParameterSpec.Builder("tv", KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_DECRYPT)
                .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256,
                    KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1, KeyProperties.SIGNATURE_PADDING_RSA_PSS)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(false)
                .build())
        }.generateKeyPair()
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, null) }
        // TVs use self-signed certificates, so use this only on your home network
        val trust = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, type: String) {}
            override fun checkServerTrusted(chain: Array<X509Certificate>, type: String) {}
            override fun getAcceptedIssuers() = arrayOf<X509Certificate>()
        }
        return SSLContext.getInstance("TLS").apply { init(keys.keyManagers, arrayOf(trust), null) }
    }

    private fun pair(ctx: SSLContext) {
        dial(ctx, 6467).use { s ->
            s.startHandshake()
            fun send(field: Int, body: ByteArray) {
                write(s.outputStream, num(1, 2) + num(2, 200) + bytes(field, body))
            }
            val encoding = num(1, 3) + num(2, 6)
            send(10, str(1, "atvremote") + str(2, "ZapRemote")); s.inputStream.message()
            send(20, bytes(1, encoding) + num(3, 1)); s.inputStream.message()
            send(30, bytes(1, encoding) + num(2, 1)); s.inputStream.message()

            val answer = CompletableFuture<String>()
            askCode { answer.complete(it) }
            val code = answer.get(90, TimeUnit.SECONDS)
            require(code.length == 6) { "Code must be 6 characters" }

            val sha = MessageDigest.getInstance("SHA-256")
            for (cert in listOf(s.session.localCertificates[0], s.session.peerCertificates[0])) {
                val key = cert.publicKey as RSAPublicKey
                sha.update(key.modulus.unsigned())
                sha.update(key.publicExponent.unsigned())
            }
            sha.update(code.substring(2).chunked(2).map { it.toInt(16).toByte() }.toByteArray())
            val hash = sha.digest()
            require(hash[0] == code.substring(0, 2).toInt(16).toByte()) { "Wrong code" }
            send(40, bytes(1, hash)); s.inputStream.message()
        }
    }

    private fun handle(message: ByteArray) {
        val input = message.inputStream()
        val tag = input.varint()
        val length = input.varint()
        when (tag) {
            0x0A -> send(bytes(1, num(1, 622) + bytes(2,
                num(3, 1) + str(4, "1") + str(5, "atvremote") + str(6, "1.0"))))
            0x12 -> { send(bytes(2, num(1, 622))); status("Wi-Fi: connected to $host") }
            0x42 -> send(bytes(9, num(1, if (length > 0 && input.read() == 8) input.varint() else 0)))
        }
    }

    @Synchronized private fun send(message: ByteArray) {
        socket?.let { write(it.outputStream, message) }
    }

    private fun inject(code: Int, direction: Int) = send(bytes(10, num(1, code) + num(2, direction)))

    override fun key(code: Int, shift: Boolean) {
        io.execute {
            runCatching {
                if (shift) inject(59, 1)
                inject(code, 3)
                if (shift) inject(59, 2)
            }.onFailure { status("Wi-Fi lost. Tap Wi-Fi to reconnect") }
        }
    }

    override fun close() {
        closed = true
        io.shutdown()
        thread { runCatching { socket?.close() } }
    }

    // Minimal protobuf encoding
    private fun varint(value: Int): ByteArray {
        var v = value
        val out = ByteArrayOutputStream()
        while (v > 127) { out.write((v and 127) or 128); v = v ushr 7 }
        out.write(v)
        return out.toByteArray()
    }
    private fun num(field: Int, value: Int) = varint(field shl 3) + varint(value)
    private fun bytes(field: Int, value: ByteArray) = varint((field shl 3) or 2) + varint(value.size) + value
    private fun str(field: Int, value: String) = bytes(field, value.toByteArray())
    private fun write(out: OutputStream, message: ByteArray) {
        out.write(varint(message.size) + message)
        out.flush()
    }
    private fun InputStream.varint(): Int {
        var result = 0
        var shift = 0
        while (true) {
            val b = read()
            if (b < 0) throw EOFException("TV closed the connection")
            result = result or ((b and 127) shl shift)
            if (b < 128) return result
            shift += 7
        }
    }
    private fun InputStream.message() = ByteArray(varint()).also { DataInputStream(this).readFully(it) }
    private fun BigInteger.unsigned() = toByteArray().let { if (it[0] == 0.toByte()) it.copyOfRange(1, it.size) else it }
}
