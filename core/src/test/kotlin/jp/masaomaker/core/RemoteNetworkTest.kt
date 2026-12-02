package jp.masaomaker.core

import okhttp3.Dns
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import okio.GzipSink
import okio.buffer
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class RemoteNetworkTest {
    private fun transport(server: MockWebServer, timeout: Long = 1000): PublicImportTransport = PublicImportTransport(
        object : Dns { override fun lookup(hostname: String) = listOf(InetAddress.getByName("127.0.0.1")) }, { it.isLoopbackAddress }, timeout)
    private fun url(server: MockWebServer, path: String = "/") = "http://fixture.example.org:${server.port}$path"
    @Test fun productionRejectsLiteralPrivateAddressBeforeSendingAnyRequest() {
        MockWebServer().use { s -> s.start(); s.enqueue(MockResponse().setBody("must not be read"))
            assertThrows(Exception::class.java) { PublicImportTransport().fetch("http://127.0.0.1:${s.port}/",1024,ImportCancellation()) }; assertEquals(0,s.requestCount)
        }
    }
    @Test fun productionRejectsPrivateDnsAndMixedDnsResponses() {
        val resolver=object:Dns { override fun lookup(hostname:String)=listOf(InetAddress.getByName("8.8.8.8"),InetAddress.getByName("10.0.0.1")) }
        assertThrows(Exception::class.java) { PublicImportTransport(resolver,RemoteUrlPolicy::isPublic,200).fetch("http://example.org",1024,ImportCancellation()) }
    }
    @Test fun dnsIsResolvedOnceThenValidatedAddressesArePinnedForConnection() {
        MockWebServer().use { s -> s.start(); s.enqueue(MockResponse().setBody("data")); val calls=AtomicInteger()
            val resolver=object:Dns { override fun lookup(hostname:String)=listOf(InetAddress.getByName(if(calls.incrementAndGet()==1) "127.0.0.1" else "10.0.0.1")) }
            val value=PublicImportTransport(resolver,{it.isLoopbackAddress},1000).fetch(url(s),1024,ImportCancellation())
            assertEquals("data",value.bytes.toString(Charsets.UTF_8)); assertEquals(1,calls.get()); assertEquals(1,s.requestCount)
        }
    }
    @Test fun redirectDnsIsRevalidatedAndPrivateRedirectNeverReceivesARequest() {
        MockWebServer().use { s -> s.start(); s.enqueue(MockResponse().setResponseCode(302).setHeader("Location","http://private.example.org:${s.port}/secret"))
            val resolver=object:Dns { override fun lookup(hostname:String)=listOf(InetAddress.getByName(if(hostname.startsWith("private")) "10.0.0.1" else "127.0.0.1")) }
            assertThrows(Exception::class.java) { PublicImportTransport(resolver,{it.isLoopbackAddress},1000).fetch(url(s),1024,ImportCancellation()) }; assertEquals(1,s.requestCount)
        }
    }
    @Test fun relativeRedirectsAreResolvedAndNoCookieOrAuthenticationIsCarried() {
        MockWebServer().use { s -> s.start(); s.enqueue(MockResponse().setResponseCode(302).setHeader("Location","next").setHeader("Set-Cookie","secret=not-shared")); s.enqueue(MockResponse().setBody("ok"))
            val r=transport(s).fetch(url(s,"/start"),1024,ImportCancellation()); assertTrue(r.finalUrl.endsWith("/next")); assertEquals(1,r.redirects.size)
            val first=s.takeRequest(); val second=s.takeRequest(); assertNull(first.getHeader("Authorization")); assertNull(second.getHeader("Cookie")); assertNull(second.getHeader("Authorization"))
        }
    }
    @Test fun redirectsToCredentialsAndForbiddenSchemesAreRejected() {
        for(location in listOf("file:///secret", "http://user:pass@example.org/", "http://localhost/")) MockWebServer().use { s -> s.start(); s.enqueue(MockResponse().setResponseCode(302).setHeader("Location",location))
            assertThrows(Exception::class.java) { transport(s).fetch(url(s),1024,ImportCancellation()) }; assertEquals(1,s.requestCount)
        }
    }
    @Test fun redirectLoopIsBoundedAtFiveRedirects() {
        MockWebServer().use { s -> s.start(); repeat(6){s.enqueue(MockResponse().setResponseCode(302).setHeader("Location","/again"))}
            assertThrows(Exception::class.java) { transport(s).fetch(url(s),1024,ImportCancellation()) }; assertEquals(6,s.requestCount)
        }
    }
    @Test fun declaredOversizeAndChunkedOversizeAreRejected() {
        MockWebServer().use { s -> s.start(); s.enqueue(MockResponse().setBody("x".repeat(2048)))
            assertThrows(Exception::class.java) { transport(s).fetch(url(s),1024,ImportCancellation()) }
            s.enqueue(MockResponse().setChunkedBody("x".repeat(2048),128))
            assertThrows(Exception::class.java) { transport(s).fetch(url(s),1024,ImportCancellation()) }
        }
    }
    @Test fun gzipLimitAppliesToActualDecompressedBytes() {
        MockWebServer().use { s -> s.start(); val compressed=Buffer(); GzipSink(compressed).buffer().use { it.writeUtf8("x".repeat(100_000)) }
            assertTrue(compressed.size<1024); s.enqueue(MockResponse().setHeader("Content-Encoding","gzip").setBody(compressed))
            assertThrows(Exception::class.java) { transport(s).fetch(url(s),1024,ImportCancellation()) }
        }
    }
    @Test fun timeoutAndHttpErrorsAreReported() {
        MockWebServer().use { s -> s.start(); s.enqueue(MockResponse().setBody("slow").setBodyDelay(1,TimeUnit.SECONDS))
            assertThrows(Exception::class.java) { transport(s,100).fetch(url(s),1024,ImportCancellation()) }
            s.enqueue(MockResponse().setResponseCode(404)); assertThrows(Exception::class.java) { transport(s).fetch(url(s),1024,ImportCancellation()) }
        }
    }
    @Test fun cancellationClosesInFlightResponseWithoutWaitingForReadTimeout() {
        MockWebServer().use { s -> s.start(); s.enqueue(MockResponse().setBody("slow").setBodyDelay(3,TimeUnit.SECONDS)); val cancel=ImportCancellation(); val executor=Executors.newSingleThreadExecutor()
            try { val task=executor.submit<RemoteResource>{transport(s,5000).fetch(url(s),1024,cancel)}; assertNotNull(s.takeRequest(2,TimeUnit.SECONDS)); val start=System.nanoTime(); cancel.cancel()
                assertThrows(Exception::class.java) { task.get(1,TimeUnit.SECONDS) }; assertTrue(System.nanoTime()-start<1_000_000_000)
            } finally { executor.shutdownNow() }
        }
    }
    @Test fun selfSignedHttpsIsNotTrustedAndHostnameVerificationIsNotDisabled() {
        MockWebServer().use { s -> val held=HeldCertificate.Builder().commonName("fixture.example.org").addSubjectAlternativeName("fixture.example.org").build()
            val certificates=HandshakeCertificates.Builder().heldCertificate(held).build(); s.useHttps(certificates.sslSocketFactory(),false); s.start(); s.enqueue(MockResponse().setBody("not trusted"))
            assertThrows(Exception::class.java) { transport(s).fetch("https://fixture.example.org:${s.port}/",1024,ImportCancellation()) }
        }
    }
}
