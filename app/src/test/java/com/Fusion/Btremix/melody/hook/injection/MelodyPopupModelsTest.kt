package com.Fusion.Btremix.melody.hook.injection

import com.Fusion.Btremix.melody.hook.anchor.MelodyAnchorCatalog
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MelodyPopupModelsTest {
    open class Root {
        var rootPath = ""
    }

    class Config : Root() {
        lateinit var discoveryStates: States
    }

    class States {
        lateinit var connectedState: Animation
        lateinit var backConnectedState: Animation
    }

    class Animation {
        var batteryGroupStyle = 0
        var showTitleRes = false
        var showBatteryRes = false
        var closeDelay = 0L
        var fgAnimRes: Resource? = null
    }

    class Resource {
        var path = ""
    }

    class Earphone {
        var id = ""
        var name = ""
        var productId = ""
        var productColorId = -1
        var deviceBonded = false
        var connectState = 0
        var discoveryState = 0
        var leftBattery = 0
        var rightBattery = 0
        var boxBattery = 0
        var leftCharging = false
        var rightCharging = false
        var boxCharging = false
    }

    private val models = MelodyPopupModels { role ->
        require(role in MelodyAnchorCatalog.roles.getValue(MelodyAnchorCatalog.DISCOVERY_VIEW_MODEL))
        listOf(Config::class, States::class, Animation::class, Resource::class, Earphone::class)
            .flatMap { it.java.methods.toList() }.single { it.name == role }
    }

    @Test fun bothConnectedStatesShareAHorizontalFiveSecondLayout() {
        val dir = File("btremix_popup_icons")
        val config = models.zipConfig(dir, File(dir, "ABCDEF123456.png")) as Config
        assertEquals(dir.absolutePath, config.rootPath)
        val animation = config.discoveryStates.connectedState
        assertSame(animation, config.discoveryStates.backConnectedState)
        assertEquals("ABCDEF123456.png", animation.fgAnimRes?.path)
        assertEquals(4, animation.batteryGroupStyle)
        assertTrue(animation.showTitleRes && animation.showBatteryRes)
        assertEquals(5000L, animation.closeDelay)
    }

    @Test fun missingArtworkStillShowsBattery() {
        val config = models.zipConfig(File("icons"), null) as Config
        assertNull(config.discoveryStates.connectedState.fgAnimRes)
        assertTrue(config.discoveryStates.backConnectedState.showBatteryRes)
    }

    @Test fun connectedViewDoesNotRequireAnExistingRepositoryDto() {
        val vo = models.earphone("AA:BB:CC:DD:EE:FF", "Test", "ABCDEF", 0, intArrayOf(66, 35, 88, 1, 2, 1)) as Earphone
        assertEquals("AA:BB:CC:DD:EE:FF", vo.id)
        assertEquals("Test", vo.name)
        assertEquals("ABCDEF", vo.productId)
        assertEquals(0, vo.productColorId)
        assertTrue(vo.deviceBonded)
        assertEquals(2, vo.connectState)
        assertEquals(6, vo.discoveryState)
        assertEquals(listOf(66, 35, 88), listOf(vo.leftBattery, vo.rightBattery, vo.boxBattery))
        assertTrue(vo.leftCharging && vo.boxCharging)
        assertFalse(vo.rightCharging)
    }
}
