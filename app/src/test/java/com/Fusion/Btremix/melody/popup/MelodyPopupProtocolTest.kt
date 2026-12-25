package com.Fusion.Btremix.melody.popup

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.emptyPreferences
import com.Fusion.Btremix.core.settings.AppSettings
import com.Fusion.Btremix.core.settings.SettingsRepository
import com.Fusion.Btremix.melody.popup.MelodyPopupProtocol as P
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MelodyPopupProtocolTest {
    @Test fun popupIsOptInAndPersistsIndependentlyOfCapsule() = runBlocking {
        val store = object : DataStore<Preferences> {
            override val data = MutableStateFlow(emptyPreferences())
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
                transform(data.value).also { data.value = it }
        }
        val repository = SettingsRepository(store)
        assertFalse(AppSettings().melodyConnectedPopup)
        assertFalse(repository.settings.first().melodyConnectedPopup)
        repository.setMelodyConnectedPopup(true)
        assertEquals(true, store.data.value[booleanPreferencesKey("melody_connected_popup")])
        assertTrue(repository.settings.first().fluidCloudCapsule)
        repository.setFluidCloudCapsule(false)
        assertTrue(SettingsRepository(store).settings.first().melodyConnectedPopup)
        repository.setMelodyConnectedPopup(false)
        assertFalse(repository.settings.first().fluidCloudCapsule)
    }

    @Test fun fileNamesAcceptOnlyMacAddresses() {
        assertEquals("AABB01234567.png", P.iconName("aa:bb:01:23:45:67"))
        for (input in listOf("../AA:BB:01:23:45:67", "aa:bb", "GG:00:00:00:00:00")) {
            assertThrows(IllegalArgumentException::class.java) { P.iconName(input) }
        }
    }

    @Test fun routerPreservesAllThreeLevelsAndChargingFlags() {
        val battery = intArrayOf(50, 100, 23, 1, 2, 1)
        assertArrayEquals(battery, P.decodeBattery(battery.joinToString(","), false))
        assertNull(P.decodeBattery(battery.joinToString(","), true))
        assertArrayEquals(intArrayOf(88, -1, -1, 1, 4, 4), P.decodeBattery("88,-1,-1,1,4,4", true))
    }

    @Test fun malformedOrEmptyRouteIsIgnored() {
        for (value in listOf(null, "", "75", "85,74,91,1,2,2,1", "-1,-1,-1,4,4,4", "81,x,57,2,2,1", "81,53,57,2,3,1")) {
            assertNull(P.decodeBattery(value, false))
        }
    }
}
