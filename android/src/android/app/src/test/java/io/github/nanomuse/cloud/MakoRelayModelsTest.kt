package io.github.nanomuse.cloud

import android.content.Context
import android.content.SharedPreferences
import com.openminis.app.MinisApp
import com.openminis.app.data.model.LLMModel
import com.openminis.app.data.model.ModelEntry
import com.openminis.app.data.model.ProviderConfig
import com.openminis.app.data.model.ProviderInstance
import com.openminis.app.data.repository.ProviderRepository
import io.github.nanomuse.MakoMuse
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.mockito.Mockito
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn

/** makoMuse: the relay hosts no models, so the model sync empties its entry and asks nothing. */
class MakoRelayModelsTest {
    @Test fun `model sync empties the relay entry without asking the relay`() = runBlocking {
        assertFalse(MakoMuse.RELAY_MODELS)
        val server = MockWebServer()
        server.start()
        try {
            val old = LLMModel("Qwen/Qwen3.6-27B-FP8", "Qwen 3.6 27B FP8", "Custom")
            var replaced: List<LLMModel>? = null
            val repository = Mockito.mock(ProviderRepository::class.java) { call ->
                if (call.method.name == "replaceEntries") {
                    replaced = call.getArgument(1)
                    null
                } else Mockito.RETURNS_DEFAULTS.answer(call)
            }
            Mockito.`when`(repository.config).thenReturn(MutableStateFlow(ProviderConfig(
                modelEntries = mutableListOf(ModelEntry("relay", old)))))
            val instance = Mockito.mock(ProviderInstance::class.java)
            Mockito.`when`(instance.id).thenReturn("relay")
            Mockito.`when`(repository.instance("relay")).thenReturn(instance)
            val editor = Mockito.mock(SharedPreferences.Editor::class.java, Mockito.RETURNS_SELF)
            val preferences = Mockito.mock(SharedPreferences::class.java) { call ->
                when (call.method.name) {
                    "edit" -> editor
                    "getString" -> when (call.getArgument<String>(0)) {
                        "cloud.instance_id" -> "relay"
                        "cloud.base" -> server.url("/").toString().trimEnd('/')
                        else -> call.getArgument<String?>(1)
                    }
                    else -> Mockito.RETURNS_DEFAULTS.answer(call)
                }
            }
            val app = Mockito.mock(MinisApp::class.java)
            Mockito.`when`(app.applicationContext).thenReturn(app)
            Mockito.`when`(app.providerRepositoryOrNull).thenReturn(repository)
            Mockito.`when`(app.getSharedPreferences("nanomuse", Context.MODE_PRIVATE)).thenReturn(preferences)
            val sync = NanoMuseCloud::class.java.getDeclaredMethod("syncModels",
                Context::class.java, String::class.java, Continuation::class.java).apply { isAccessible = true }
            suspendCoroutineUninterceptedOrReturn<Unit> { continuation ->
                sync.invoke(NanoMuseCloud, app, "test-key", continuation)
            }
            assertEquals(emptyList<LLMModel>(), replaced)
            assertEquals(0, server.requestCount)
        } finally { server.shutdown() }
    }
}
