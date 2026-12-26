package neth.iecal.curbox.services

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class AppBlockerServiceTeardownTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun destroyBeforeConnectLogsNoErrors() {
        val context = instrumentation.targetContext
        val crashLog = File(context.filesDir, "crash_log.txt")
        val before = crashLog.takeIf { it.exists() }?.readText().orEmpty()

        instrumentation.runOnMainSync {
            val service = AppBlockerService()
            ContextWrapper::class.java
                .getDeclaredMethod("attachBaseContext", Context::class.java)
                .apply { isAccessible = true }
                .invoke(service, context)
            service.onCreate()
            service.onDestroy()
        }
        instrumentation.waitForIdleSync()

        val after = crashLog.takeIf { it.exists() }?.readText().orEmpty()
        assertEquals("", after.removePrefix(before))
    }
}
