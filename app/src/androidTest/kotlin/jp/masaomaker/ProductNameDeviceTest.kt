package jp.masaomaker

import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import jp.masaomaker.core.MasaoProject
import jp.masaomaker.core.ProjectRepository
import jp.masaomaker.core.Workspace
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ProductNameDeviceTest {
    @Test fun resourceApplicationLauncherAndActivityUseTheNewProductName() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val app = context.applicationContext as MakerApplication
        val expected = "まさおメーカー Mobile"
        val pm = context.packageManager
        assertEquals(expected, context.getString(R.string.app_name))
        assertEquals(R.string.app_name, context.applicationInfo.labelRes)
        assertEquals(expected, context.applicationInfo.loadLabel(pm).toString())
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(context.packageName)
        val resolved = pm.resolveActivity(launcher, 0)!!.activityInfo
        assertEquals(expected, resolved.loadLabel(pm).toString())
        assertEquals("jp.masaomaker", context.packageName)
        assertEquals("jp.masaomaker.files", pm.getPackageInfo(context.packageName, PackageManager.GET_PROVIDERS).providers.orEmpty().single { it.authority.endsWith(".files") }.authority)

        // Open an owned fixture so checking the Activity title cannot autosave a user's project.
        val prefs = app.getSharedPreferences("editor", 0)
        val previous = prefs.getString("lastProject", null)
        val fixture = MasaoProject.blank("Product name verification", 30, 20)
        val repository = ProjectRepository(File(app.filesDir, "projects"))
        repository.save(Workspace(fixture))
        prefs.edit().putString("lastProject", fixture.id).commit()
        try {
            ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
                scenario.onActivity { assertEquals(expected, it.title.toString()) }
            }
        } finally {
            runBlocking { app.storage { repository.delete(fixture.id); app.traceRepository.deleteProject(fixture.id) } }
            prefs.edit().apply { if (previous == null) remove("lastProject") else putString("lastProject", previous) }.commit()
        }
    }
}
