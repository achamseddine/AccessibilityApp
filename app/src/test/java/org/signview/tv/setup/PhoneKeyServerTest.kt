package org.signview.tv.setup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class PhoneKeyServerTest {

    private fun call(url: String, body: String? = null): Pair<Int, String> {
        val c = URL(url).openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection
        if (body != null) {
            c.requestMethod = "POST"; c.doOutput = true
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = c.responseCode
        val text = (if (code < 400) c.inputStream else c.errorStream).bufferedReader().readText()
        return code to text
    }

    @Test
    fun phone_sends_the_key_with_the_code() {
        val saved = CountDownLatch(1)
        var got: Pair<String, String>? = null
        val server = PhoneKeyServer("westeurope", address = { "127.0.0.1" }) { k, r -> got = k to r; saved.countDown() }
        val url = server.start()!!
        val base = url.substringBefore('?')
        try {
            val (s1, page) = call(url)
            assertEquals(200, s1)
            assertTrue(page.contains("value=\"${server.code}\""))
            val key = "A".repeat(84)
            val (s2, _) = call(base + "save", "key=$key&region=westeurope&code=0000".takeIf { server.code != "0000" } ?: "key=$key&region=westeurope&code=1111")
            assertEquals(403, s2)
            val (s3, _) = call(base + "save", "key=short&region=westeurope&code=${server.code}")
            assertEquals(400, s3)
            val (s4, done) = call(base + "save", "key=$key&region=West+Europe&code=${server.code}")
            assertEquals(200, s4)
            assertTrue(done.contains("Saved"))
            assertTrue(saved.await(2, TimeUnit.SECONDS))
            assertEquals(key to "westeurope", got)
        } finally {
            server.stop()
        }
    }
}
