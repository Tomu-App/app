package foo.tomu

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import foo.tomu.core.Tomu
import foo.tomu.core.protocol.Add
import foo.tomu.core.protocol.DocKey
import foo.tomu.core.protocol.Envelope
import foo.tomu.core.protocol.cleanMultiline
import foo.tomu.core.protocol.decryptOp
import foo.tomu.core.protocol.keyBetween
import foo.tomu.core.protocol.parseLink
import foo.tomu.core.sync.OkHttpTransport
import foo.tomu.data.RoomStore
import foo.tomu.data.openTomuDatabase
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

private const val DATABASE = "smoke.db"

// What unit tests on the developer's computer cannot show: that the parts run on a real Android, from 7.0 up.
// No spaces in the method names: Android below 11 cannot load such a class.
@RunWith(AndroidJUnit4::class)
class DeviceSmokeTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    @After
    fun deleteDatabase() {
        context.deleteDatabase(DATABASE)
    }

    // Never goes online, so nothing is created on any server.
    private suspend fun startTomu() = Tomu.start(
        RoomStore(openTomuDatabase(context, DATABASE)),
        OkHttpTransport(),
        "http://localhost:1",
    )

    @Test
    fun aListSurvivesReopeningTheDatabase() = runBlocking {
        val entries = listOf("Milch", "Brot", "K\u00E4se")
        val first = startTomu()
        val id = first.createList("Einkauf")
        for (entry in entries) first.addItem(id, entry)
        first.stop()

        val second = startTomu()
        try {
            assertEquals(listOf("Einkauf"), second.state.value.lists.map { it.title })
            assertEquals(entries, second.state.value.views.getValue(id).items.map { it.text })
        } finally {
            second.stop()
        }
    }

    @Test
    fun theFirstEncryptionVectorDecrypts() {
        val text = javaClass.classLoader!!.getResourceAsStream("aes-gcm.json")!!.reader().use { it.readText() }
        val vector = Json.parseToJsonElement(text).jsonArray.first().jsonObject
        fun JsonObject.field(name: String) = getValue(name).jsonPrimitive.content
        val envelope = vector.getValue("envelope").jsonObject

        val opened = decryptOp(
            vector.field("docId"),
            DocKey.import(vector.field("key"))!!,
            Envelope(envelope.field("id"), envelope.field("n"), envelope.field("c")),
        )!!

        assertEquals(vector.field("opId"), opened.opId)
        assertEquals(vector.getValue("op").jsonObject.field("text"), (opened.op as Add).text)
    }

    @Test
    fun textOrderAndLinkFunctionsRun() {
        assertEquals("a b\n\nc", cleanMultiline("  a \t b \r\n\r\n\r\n c "))
        val key = keyBetween("a", "b")
        assertTrue(key > "a" && key < "b")
        val docId = "f3K9xQ2mLp7RvT1bN8cZaw"
        val link = parseLink("https://app.tomu.foo/share/$docId#Qm8T0vXkJ2pLs9aB3cD4eF5gH6iJ7kL8mN9oP0qR1sQ")
        assertEquals(docId, link?.docId)
    }

    // The server's certificate may come from any of these, and Android 7.0 does not bring all of them.
    @Test
    fun theBundledRootsAreTrusted() {
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(null as KeyStore?)
        val trusted = factory.trustManagers.filterIsInstance<X509TrustManager>().single().acceptedIssuers.toSet()
        val roots = listOf(
            R.raw.gts_root_r1,
            R.raw.gts_root_r3,
            R.raw.gts_root_r4,
            R.raw.isrg_root_x1,
            R.raw.isrg_root_x2,
            R.raw.sslcom_root_rsa,
            R.raw.sslcom_root_ecc,
            R.raw.sslcom_tls_root_rsa_2022,
            R.raw.sslcom_tls_root_ecc_2022,
            R.raw.sectigo_root_r46,
            R.raw.sectigo_root_e46,
        )
        for (root in roots) {
            val certificate = context.resources.openRawResource(root).use {
                CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate
            }
            assertTrue(certificate.subjectX500Principal.name, certificate in trusted)
        }
    }

    @Test
    fun theProductionServerAnswersThroughTheAppsClient() {
        val client = (context.applicationContext as TomuApplication).httpClient
        client.newCall(Request.Builder().url("https://api.tomu.foo/api/health").build()).execute().use {
            assertEquals(200, it.code)
        }
    }
}
