package com.julen.glaciar.domain

import java.io.DataInputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Mide un servidor DNS cifrado (DoT) como lo usa Android: varias preguntas por una sola conexión. */
class DotProbe(private val factory: SSLSocketFactory, private val port: Int = 853, private val timeoutMs: Int = 3_000, private val totalMs: Int = 10_000) {
    /** Mediana en milisegundos. Lanza una excepción si no conecta, si el certificado no es suyo o si alguna respuesta falla. */
    fun measure(host: String, names: List<String>): Double {
        val deadline = System.nanoTime() + totalMs * 1_000_000L
        // Una lectura bloqueada no se puede cancelar: el tope total va en el propio socket.
        fun left() = ((deadline - System.nanoTime()) / 1_000_000).toInt().also { if (it <= 0) throw SocketTimeoutException() }.coerceAtMost(timeoutMs)
        (factory.createSocket() as SSLSocket).use { socket ->
            socket.connect(InetSocketAddress(InetAddress.getByName(host), port), timeoutMs)
            socket.soTimeout = left()
            socket.tcpNoDelay = true
            // Un socket suelto no comprueba a quién pertenece el certificado: sin esto valdría el de cualquiera.
            socket.sslParameters = socket.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
            socket.startHandshake()
            val input = DataInputStream(socket.inputStream)
            // La primera pregunta paga el arranque de la conexión y no cuenta.
            val times = (names.take(1) + names).mapIndexed { i, name ->
                val query = DnsMessage.query(i + 1, name)
                socket.soTimeout = left()
                val start = System.nanoTime()
                socket.outputStream.write(byteArrayOf((query.size shr 8).toByte(), query.size.toByte()) + query)
                val reply = ByteArray(input.readUnsignedShort()).also(input::readFully)
                check(DnsMessage.answers(i + 1, reply)) { "respuesta no válida para $name" }
                (System.nanoTime() - start) / 1e6
            }
            return checkNotNull(DnsMessage.median(times.drop(1)))
        }
    }
}
