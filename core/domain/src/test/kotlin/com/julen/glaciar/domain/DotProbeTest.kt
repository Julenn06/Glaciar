package com.julen.glaciar.domain

import java.io.DataInputStream
import java.io.File
import java.nio.file.Files
import java.security.KeyStore
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Contra un servidor DoT de verdad, pero local y con un certificado creado para la prueba. */
class DotProbeTest {
    private val password = "prueba".toCharArray()

    private fun context(name: String): SSLContext {
        val file = Files.createTempDirectory("dot").resolve("k.p12").toFile()
        val keytool = File(System.getProperty("java.home"), "bin/keytool").path
        val exit = ProcessBuilder(
            keytool, "-genkeypair", "-alias", "a", "-keyalg", "EC", "-dname", "CN=$name", "-ext", "SAN=dns:$name", "-storetype", "PKCS12", "-keystore", file.path, "-storepass", String(password),
        ).redirectErrorStream(true).start().also { it.inputStream.readBytes() }.waitFor()
        check(exit == 0)
        val store = KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, password) } }
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, password) }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
        return SSLContext.getInstance("TLS").apply { init(keys.keyManagers, trust.trustManagers, null) }
    }

    /** Responde a todo con una dirección, salvo que [rcode] indique un error. Devuelve cuántas preguntas llegaron. */
    private fun <T> serve(context: SSLContext, rcode: Int = 0, block: (Int) -> T): Pair<T, Int> {
        var asked = 0
        context.serverSocketFactory.createServerSocket(0).use { server ->
            val worker = thread {
                runCatching {
                    (server.accept() as SSLSocket).use { s ->
                        val input = DataInputStream(s.inputStream)
                        while (true) {
                            val q = ByteArray(input.readUnsignedShort()).also(input::readFully)
                            asked++
                            val r = q.copyOf().also { it[2] = 0x81.toByte(); it[3] = (0x80 or rcode).toByte(); it[7] = if (rcode == 0) 1 else 0 }
                            s.outputStream.write(byteArrayOf((r.size shr 8).toByte(), r.size.toByte()) + r)
                        }
                    }
                }
            }
            val result = block(server.localPort)
            worker.join(2_000)
            return result to asked
        }
    }

    @Test fun `mide un servidor cuyo certificado es suyo`() {
        val tls = context("localhost")
        val (ms, asked) = serve(tls) { port -> DotProbe(tls.socketFactory, port).measure("localhost", listOf("a.es", "b.es", "c.es")) }
        assertTrue(ms > 0); assertEquals(4, asked)
    }

    @Test fun `rechaza el certificado de otro aunque sea de confianza`() {
        val tls = context("otro.example")
        serve(tls) { port -> assertFailsWith<SSLException> { DotProbe(tls.socketFactory, port).measure("localhost", listOf("a.es")) } }
    }

    @Test fun `un servidor que contesta con error no se da por bueno`() {
        val tls = context("localhost")
        serve(tls, rcode = 5) { port -> assertFailsWith<IllegalStateException> { DotProbe(tls.socketFactory, port).measure("localhost", listOf("a.es")) } }
    }
}
