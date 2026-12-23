package org.qgisplatform.mobile.auth

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SecureAuthStoreTest {
    @Test fun keystoreRoundTripAndDeletion() = runBlocking {
        // Instrumentation runs under the target UID; isolate both filename and key alias.
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = SecureAuthStore(context, "auth-test")
        try {
            store.clear()
            val secret = "test-access-token test-refresh-token"
            store.write(secret)
            assertEquals(secret, SecureAuthStore(context, "auth-test").read())
            val file = File(context.noBackupFilesDir, "auth-test-session.enc")
            assertFalse(file.readBytes().toString(Charsets.UTF_8).contains(secret))
            val tampered = file.readBytes().apply { this[lastIndex] = (last().toInt() xor 1).toByte() }
            file.writeBytes(tampered)
            assertTrue(runCatching { store.read() }.isFailure)
            store.clear()
            assertNull(store.read())
            store.write("new-session")
            assertEquals("new-session", store.read())
        } finally { store.clear() }
    }
}
