package com.example.calltrackerpoc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceStatusTest {

    private fun info(sdk: Int) = DeviceStatus.Info(
        appVersion = "1.3.3", appBuild = 7, androidVersion = "14", sdkInt = sdk,
        manufacturer = "samsung", model = "SM-A155F",
    )

    private val allFalse = DeviceStatus.Checks(
        callLog = false, contacts = false, allFilesAccess = false,
        batteryUnrestricted = false, notificationListener = false, cubeInstalled = false,
    )

    private val allTrue = DeviceStatus.Checks(
        callLog = true, contacts = true, allFilesAccess = true,
        batteryUnrestricted = true, notificationListener = true, cubeInstalled = true,
    )

    @Suppress("UNCHECKED_CAST")
    private fun perms(m: Map<String, Any>) = m["permissions"] as Map<String, Any>

    @Test fun deviceInfoFields() {
        val m = DeviceStatus.build(info(34), allFalse)
        assertEquals("1.3.3", m["app_version"])
        assertEquals(7, m["app_build"])
        assertEquals("14", m["android_version"])
        assertEquals(34, m["sdk_int"])
        assertEquals("samsung", m["manufacturer"])
        assertEquals("SM-A155F", m["model"])
    }

    @Test fun topLevelAndPermissionKeys() {
        val m = DeviceStatus.build(info(34), allFalse)
        assertEquals(
            listOf("app_version", "app_build", "android_version", "sdk_int", "manufacturer", "model", "permissions"),
            m.keys.toList(),
        )
        assertEquals(
            listOf(
                "call_log", "contacts", "all_files_access",
                "battery_unrestricted", "notification_listener", "cube_installed",
            ),
            perms(m).keys.toList(),
        )
    }

    @Test fun removedKeysAreNotSent() {
        val p = perms(DeviceStatus.build(info(34), allTrue))
        for (key in listOf("phone_state", "notifications", "audio_files")) {
            assertFalse(key, key in p)
        }
    }

    @Test fun valuesDoNotDependOnSdk() {
        for (sdk in listOf(26, 30, 32, 33, 34)) {
            assertTrue(perms(DeviceStatus.build(info(sdk), allTrue)).values.all { it == true })
            assertTrue(perms(DeviceStatus.build(info(sdk), allFalse)).values.all { it == false })
        }
    }

    @Test fun eachCheckMapsToItsOwnKey() {
        val cases = mapOf(
            "call_log" to allFalse.copy(callLog = true),
            "contacts" to allFalse.copy(contacts = true),
            "all_files_access" to allFalse.copy(allFilesAccess = true),
            "battery_unrestricted" to allFalse.copy(batteryUnrestricted = true),
            "notification_listener" to allFalse.copy(notificationListener = true),
            "cube_installed" to allFalse.copy(cubeInstalled = true),
        )
        for ((key, checks) in cases) {
            val p = perms(DeviceStatus.build(info(34), checks))
            assertEquals(key, true, p[key])
            assertFalse(key, p.filterKeys { it != key }.values.any { it == true })
        }
    }
}
