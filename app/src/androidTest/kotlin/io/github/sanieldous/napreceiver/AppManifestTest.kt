package io.github.sanieldous.napreceiver

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.ComponentInfo
import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.xmlpull.v1.XmlPullParser

/**
 * N5, N4, S7: what the installed app asks Android for and opens to other apps, as the merged
 * manifest has it with every library. A library update that adds a permission, an exported
 * component or a start-up initializer fails here. The release bundle gets the same check in
 * .github/play/check_manifest.py; this debug build has one more exported activity, the empty one
 * of the Compose test library.
 */
@RunWith(AndroidJUnit4::class)
class AppManifestTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val packageName = context.packageName
    private val info = context.packageManager.getPackageInfo(
        packageName,
        PackageManager.PackageInfoFlags.of(
            (
                PackageManager.GET_PERMISSIONS or PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES or
                    PackageManager.GET_RECEIVERS or PackageManager.GET_PROVIDERS or PackageManager.GET_META_DATA or
                    PackageManager.MATCH_DISABLED_COMPONENTS
                ).toLong(),
        ),
    )

    @Test
    fun theAppAsksForThePermissionsOfN5AndNoOther() {
        val expected = N5.map { "android.permission.$it" }.toSet() +
            // androidx.core: its own permission for receivers registered as not exported.
            "$packageName.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
        assertEquals(expected.sorted(), info.requestedPermissions.orEmpty().toSet().sorted())
    }

    @Test
    fun onlyTheLauncherIsOpenToOtherApps() {
        val components: List<ComponentInfo> =
            info.activities.orEmpty().toList() + info.services.orEmpty() + info.receivers.orEmpty() + info.providers.orEmpty()
        val exported = components.filter { it.exported }.associate { it.name to permissionOf(it) }
        assertEquals(
            mapOf(
                "$APP.MainActivity" to null,
                // Media3: reachable only for the system's Bluetooth stack.
                "androidx.media3.session.BluetoothValidationActivity" to "android.permission.BLUETOOTH_PRIVILEGED",
                // Profile installer: reachable only through adb (DUMP).
                "androidx.profileinstaller.ProfileInstallReceiver" to "android.permission.DUMP",
                // Debug builds only (ui-test-manifest): the empty activity of the Compose tests.
                "androidx.activity.ComponentActivity" to null,
            ).toSortedMap(),
            exported.toSortedMap(),
        )
        // Providers are never exported, the log FileProvider grants single files only (N4).
        assertTrue(info.providers.orEmpty().none { it.exported })
    }

    /** N4: no initializer that may make Google Play services download a font when the app starts. */
    @Test
    fun noEmojiFontIsAskedForAtStart() {
        val startup = info.providers.orEmpty().single { it.name == "androidx.startup.InitializationProvider" }
        val initializers = startup.metaData?.keySet().orEmpty()
        assertFalse(initializers.toString(), initializers.any { "emoji" in it.lowercase() })
        assertTrue(initializers.toString(), "androidx.profileinstaller.ProfileInstallerInitializer" in initializers)
    }

    /** S7: nothing goes into a cloud backup or to a new phone. */
    @Test
    fun nothingGoesIntoABackupOrToANewPhone() {
        assertEquals(0, context.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
        val sections = rulesOf(R.xml.data_extraction_rules)
        assertEquals(setOf("cloud-backup", "device-transfer"), sections.keys)
        sections.forEach { (section, rules) -> assertEquals(section, ALL_DOMAINS.map { "exclude $it ." }.toSet(), rules.toSet()) }
        assertEquals(ALL_DOMAINS.map { "exclude $it ." }.toSet(), rulesOf(R.xml.backup_rules).values.single().toSet())
    }

    private fun permissionOf(component: ComponentInfo): String? = when (component) {
        is android.content.pm.ActivityInfo -> component.permission
        is android.content.pm.ServiceInfo -> component.permission
        is android.content.pm.ProviderInfo -> component.readPermission
        else -> null
    }

    /** The rules of a backup XML: per section ("cloud-backup", ..., or the root), "include|exclude domain path". */
    private fun rulesOf(resource: Int): Map<String, List<String>> {
        val parser = context.resources.getXml(resource)
        val sections = linkedMapOf<String, MutableList<String>>()
        var section = ""
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType != XmlPullParser.START_TAG) continue
            when (parser.name) {
                "include", "exclude" -> sections.getOrPut(section) { mutableListOf() }
                    .add("${parser.name} ${parser.getAttributeValue(null, "domain")} ${parser.getAttributeValue(null, "path")}")
                else -> if (parser.depth > 1) {
                    section = parser.name
                    if (section !in sections) sections[section] = mutableListOf()
                }
            }
        }
        return sections
    }

    private companion object {
        const val APP = "io.github.sanieldous.napreceiver"

        /** Spec N5, in its order. */
        val N5 = listOf(
            "INTERNET", "FOREGROUND_SERVICE", "FOREGROUND_SERVICE_MEDIA_PLAYBACK", "POST_NOTIFICATIONS", "WAKE_LOCK", "VIBRATE",
            "USE_FULL_SCREEN_INTENT", "ACCESS_LOCAL_NETWORK", "ACCESS_NETWORK_STATE", "ACCESS_WIFI_STATE",
            "CHANGE_WIFI_MULTICAST_STATE", "RECEIVE_BOOT_COMPLETED",
        )
        val ALL_DOMAINS = listOf(
            "root", "file", "database", "sharedpref", "external", "device_root", "device_file", "device_database", "device_sharedpref",
        )
    }
}
