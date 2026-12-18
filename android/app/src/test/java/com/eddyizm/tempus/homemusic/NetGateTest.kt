package com.eddyizm.tempus.homemusic

import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.eddyizm.tempus.homemusic.NetGate.DataSourceFactory
import okhttp3.Call
import okhttp3.Connection
import okhttp3.ConnectionPool
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** The two gates of the forced offline mode, on a chain and a source that answer by themselves: no Android, no server. */
class NetGateTest {
    private val request = Request.Builder().url("http://example.com/").build()

    // The HTTP gate

    @Test fun theNetworkIsClosedOnlyUnderForcedOffline() {
        assertFalse(NetGate.shouldBlock(false))
        assertTrue(NetGate.shouldBlock(true))
    }

    @Test fun aCallGoesThroughUnchangedWhenTheModeIsOff() {
        val answer = answer()
        val chain = ChainAnswering(answer)

        assertSame(answer, NetGate.gate { false }.intercept(chain))
        assertSame(request, chain.passedOn)
    }

    @Test fun aCallFailsWithAnIOExceptionUnderForcedOffline() {
        val chain = ChainAnswering(answer())

        assertStopped { NetGate.gate { true }.intercept(chain) }

        assertNull("nothing may reach the network", chain.passedOn)
    }

    @Test fun theFlagIsReadAtEveryCall() {
        var forcedOffline = false
        val gate = NetGate.gate { forcedOffline }
        val answer = answer()

        assertSame(answer, gate.intercept(ChainAnswering(answer)))
        forcedOffline = true
        assertStopped { gate.intercept(ChainAnswering(answer)) }
    }

    // The probe, login and event clients of the Hub are built from its main client with newBuilder().
    @Test fun aClientBuiltWithNewBuilderKeepsTheGate() {
        val gate = NetGate.gate { true }
        val client = OkHttpClient.Builder().addInterceptor(gate).addNetworkInterceptor(gate).build()

        val derived = client.newBuilder().build()

        assertTrue(derived.interceptors.contains(gate))
        assertTrue(derived.networkInterceptors.contains(gate))
    }

    // Closing a pooled TLS socket writes to it: doing that on the main thread raises NetworkOnMainThreadException.
    @Test fun idleConnectionsAreEvictedOffTheCallingThread() {
        val pool = mock<ConnectionPool>()
        val evictedOn = AtomicReference<Thread?>()
        val done = CountDownLatch(1)
        doAnswer {
            evictedOn.set(Thread.currentThread())
            done.countDown()
        }.whenever(pool).evictAll()
        val client = OkHttpClient.Builder().connectionPool(pool).build()
        val caller = Thread.currentThread()

        NetGate.remember(client)
        NetGate.evictIdleConnections()

        assertTrue("the remembered pool is evicted", done.await(2, TimeUnit.SECONDS))
        assertNotSame("eviction must not run on the calling thread", caller, evictedOn.get())
    }

    // The media source gate of the player and of the download manager

    private val spec: DataSpec by lazy { mock() }

    @Test fun aSourceOpenedUnderForcedOfflineFailsBeforeTheUpstreamIsTouched() {
        val upstream = Upstream()

        assertStopped { DataSourceFactory({ upstream }) { true }.createDataSource().open(spec) }

        assertEquals(0, upstream.opened)
    }

    @Test fun aSourceMadeBeforeTheModeIsRefusedWhenOpenedAfterIt() {
        val upstream = Upstream()
        var forcedOffline = false
        val source = DataSourceFactory({ upstream }) { forcedOffline }.createDataSource()

        forcedOffline = true
        assertStopped { source.open(spec) }

        assertEquals(0, upstream.opened)
    }

    @Test fun anOpenSourceKeepsReadingAndClosesWhenTheModeComesOn() {
        val upstream = Upstream()
        var forcedOffline = false
        val source = DataSourceFactory({ upstream }) { forcedOffline }.createDataSource()

        assertEquals(10L, source.open(spec))
        forcedOffline = true
        assertEquals(-1, source.read(ByteArray(1), 0, 1))
        source.close()

        assertEquals(1, upstream.opened)
        assertEquals(1, upstream.read)
        assertEquals(1, upstream.closed)
    }

    /** [block] fails with the gate's [IOException]. */
    private fun assertStopped(block: () -> Unit) {
        try {
            block()
            fail("the call should have been stopped")
        } catch (e: IOException) {
            assertEquals("forced offline", e.message)
        }
    }

    private fun answer(): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("OK")
        .body("ok".toResponseBody("text/plain".toMediaType()))
        .build()

    /** Answers by itself when `proceed` is called, as a connection would. */
    private inner class ChainAnswering(private val response: Response) : Interceptor.Chain {
        var passedOn: Request? = null

        override fun request(): Request = this@NetGateTest.request

        override fun proceed(request: Request): Response {
            passedOn = request
            return response
        }

        override fun connection(): Connection? = null

        override fun call(): Call = throw UnsupportedOperationException("no call behind this chain")

        override fun connectTimeoutMillis(): Int = 0

        override fun withConnectTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this

        override fun readTimeoutMillis(): Int = 0

        override fun withReadTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this

        override fun writeTimeoutMillis(): Int = 0

        override fun withWriteTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
    }

    /** The source behind the gate, counting what reaches it. */
    private class Upstream : DataSource {
        var opened = 0
        var read = 0
        var closed = 0

        override fun addTransferListener(transferListener: TransferListener) = Unit

        override fun open(dataSpec: DataSpec): Long {
            opened++
            return 10L
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            read++
            return -1
        }

        override fun getUri(): Uri? = null

        override fun close() {
            closed++
        }
    }
}
