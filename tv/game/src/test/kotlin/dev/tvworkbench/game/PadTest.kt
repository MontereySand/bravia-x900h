package dev.tvworkbench.game

import android.view.InputDevice
import android.view.KeyEvent.*
import org.junit.Assert.*
import org.junit.Test

class PadTest {
    private fun model(name: String, vendor: Int = 0, product: Int = 0, sources: Int = InputDevice.SOURCE_GAMEPAD,
                      virtual: Boolean = false, keyboard: Int = InputDevice.KEYBOARD_TYPE_NONE) =
        padModel(sources, virtual, keyboard, vendor, product, name)

    @Test fun identifiersDisambiguateSharedBluetoothNames() {
        assertEquals(PadModel.PS4, model("Wireless Controller", 0x054c, 0x09cc))
        assertEquals(PadModel.PS5, model("Wireless Controller", 0x054c, 0x0ce6))
        assertEquals(PadModel.PS5, model("Controller", 0x054c, 0x0df2))
        assertEquals(PadModel.ONE, model("Xbox Wireless Controller", 0x045e, 0x02fd))
        assertEquals(PadModel.ONE, model("Xbox Wireless Controller", 0x045e, 0x0b20))
        assertEquals(PadModel.SERIES, model("Xbox Wireless Controller", 0x045e, 0x0b13))
        assertEquals(PadModel.SERIES, model("Controller", 0x045e, 0x0b12))
        assertEquals(PadModel.XBOX, model("Controller", 0x045e, 0x028e))
    }

    @Test fun fallbackNamesNeverSurfaceRawDeviceNames() {
        assertEquals(PadModel.PS4, model("DualShock 4"))
        assertEquals(PadModel.PS5, model("DualSense Wireless Controller"))
        assertEquals(PadModel.SERIES, model("Xbox Series S|X Controller"))
        assertEquals(PadModel.ONE, model("Microsoft X-Box One pad"))
        assertEquals(PadModel.XBOX, model("Xbox Wireless Controller"))
        assertEquals(PadModel.GENERIC, model("Wireless Controller", sources = InputDevice.SOURCE_JOYSTICK))
        assertEquals(PadModel.GENERIC, model("Custom pad", 0x1234, 0x0ce6))
    }

    @Test fun remotesKeyboardsAndCompositeInputsAreNotPlayers() {
        assertNull(model("Sony", sources = InputDevice.SOURCE_DPAD or InputDevice.SOURCE_KEYBOARD))
        assertNull(model("RMT-TX500U"))
        assertNull(model("Sony TV Remote", 0x054c, 0x05c4))
        assertNull(model("Xbox", keyboard = InputDevice.KEYBOARD_TYPE_ALPHABETIC))
        assertNull(model("Xbox", virtual = true))
        assertNull(model("Wireless Controller Motion Sensors", 0x054c, 0x09cc, InputDevice.SOURCE_JOYSTICK))
        assertNull(model("DualSense Touchpad", 0x054c, 0x0ce6))
    }

    @Test fun physicalKeysExcludeRemoteAndSystemShortcuts() {
        assertEquals(PadKey.SOUTH, padKey(KEYCODE_BUTTON_A))
        assertEquals(PadKey.EAST, padKey(KEYCODE_BUTTON_B))
        assertEquals(PadKey.WEST, padKey(KEYCODE_BUTTON_X))
        assertEquals(PadKey.NORTH, padKey(KEYCODE_BUTTON_Y))
        assertEquals(PadKey.SELECT, padKey(KEYCODE_BUTTON_SELECT))
        assertEquals(PadKey.START, padKey(KEYCODE_BUTTON_START))
        assertEquals(PadKey.L2, padKey(KEYCODE_BUTTON_L2))
        assertEquals(PadKey.R2, padKey(KEYCODE_BUTTON_R2))
        assertEquals(PadKey.L3, padKey(KEYCODE_BUTTON_THUMBL))
        assertEquals(PadKey.R3, padKey(KEYCODE_BUTTON_THUMBR))
        for (code in listOf(KEYCODE_DPAD_CENTER, KEYCODE_DPAD_LEFT, KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_UP,
            KEYCODE_DPAD_DOWN, KEYCODE_BACK, KEYCODE_BUTTON_MODE, KEYCODE_MENU, KEYCODE_POWER, KEYCODE_MEDIA_PLAY_PAUSE)) {
            assertNull(padKey(code))
        }
    }

    private fun assertDefaults(map: PadMap) {
        assertEquals(listOf(PadAction.A, PadAction.B, PadAction.SELECT, PadAction.START,
            PadAction.L, PadAction.R, PadAction.SPEED, PadAction.PAUSE, null, null, null, null),
            PadKey.entries.map { map[it] })
    }

    @Test fun legacyCustomMapKeepsAllActionsWithoutWritingUntilEdited() {
        var saved: String? = null
        val map = PadMap("R1,WEST,START,L1,EAST,SELECT,SOUTH,NORTH") { saved = it }
        val expected = listOf(PadAction.R, PadAction.SELECT, PadAction.PAUSE, PadAction.L,
            PadAction.B, PadAction.SPEED, PadAction.A, PadAction.START, null, null, null, null)
        assertEquals(expected, PadKey.entries.map { map[it] })
        map.assign(PadAction.PAUSE, PadKey.WEST)
        assertNull(saved)
        map.assign(PadAction.SPEED, PadKey.L3)
        val restored = PadMap(saved) { fail() }
        assertNull(restored[PadKey.R1])
        assertEquals(PadAction.SPEED, restored[PadKey.L3])
        for (key in PadKey.entries) if (key != PadKey.R1 && key != PadKey.L3) {
            assertEquals(expected[key.ordinal], restored[key])
        }
    }

    @Test fun movingThenDisplacingPauseKeepsItReachableAndResetSurvivesReload() {
        var saved: String? = null
        fun load() = PadMap(saved) { saved = it }
        val map = load()
        map.assign(PadAction.PAUSE, PadKey.R2)
        assertNull(map[PadKey.START])
        assertEquals(PadAction.PAUSE, map[PadKey.R2])
        map.assign(PadAction.A, PadKey.R2)
        val restored = load()
        assertEquals(PadKey.SOUTH, restored.keyFor(PadAction.PAUSE))
        assertEquals(PadAction.A, restored[PadKey.R2])
        assertNull(restored[PadKey.START])
        for (action in PadAction.entries) assertEquals(action, restored[restored.keyFor(action)])
        restored.reset()
        assertNull(saved)
        assertDefaults(restored)
        assertDefaults(load())
    }

    @Test fun malformedMapsNeverApplyPartialEditsOrLosePause() {
        for (bad in listOf("EAST,SOUTH", "EAST,SOUTH,WEST,NORTH,L1,R1,SELECT,SELECT",
            "EAST,SOUTH,WEST,NORTH,L1,R1,SELECT,OTHER", "B,A,SELECT,START,L,R,SPEED,PAUSE,,,",
            "B,A,SELECT,START,L,R,SPEED,SPEED,,,,", "B,A,SELECT,START,L,R,SPEED,OTHER,,,,",
            "B,A,SELECT,START,L,R,SPEED,PAUSE,A,,,", "B,A,SELECT,START,L,R,SPEED,PAUSE,,,,,")) {
            assertDefaults(PadMap(bad) { fail() })
        }
    }

    @Test fun duplicateDescriptorsRetainIndependentMapsAcrossRemovalAndReconnection() {
        val saved = mutableMapOf<String, String?>()
        val pads = Pads { key -> PadMap(saved[key]) { saved[key] = it } }
        val first = PadDevice(11, "shared-device", PadModel.ONE)
        val second = first.copy(id = 12)
        assertTrue(pads.refresh(listOf(first, second)))
        val survivor = pads[12]!!
        pads[11]!!.map.assign(PadAction.B, PadKey.SOUTH)
        survivor.map.assign(PadAction.PAUSE, PadKey.R3)
        survivor.triggers[0] = 100L
        assertEquals(0L, pads[11]!!.triggers[0])
        assertEquals(2, saved.size)
        assertTrue(saved.keys.none { first.descriptor in it })
        assertFalse(pads.refresh(listOf(second, first)))
        assertSame(survivor, pads.connected[1])
        assertTrue(pads.refresh(listOf(second)))
        assertNull(pads[11])
        assertEquals(1, pads[12]!!.number)
        assertSame(survivor.map, pads[12]!!.map)
        assertSame(survivor.axes, pads[12]!!.axes)
        assertEquals(100L, pads[12]!!.triggers[0])
        assertTrue(pads.refresh(listOf(first.copy(id = 13), second)))
        assertEquals(listOf(12, 13), pads.connected.map { it.id })
        assertEquals(PadAction.B, pads[13]!!.map[PadKey.SOUTH])
        assertEquals(PadAction.A, pads[12]!!.map[PadKey.SOUTH])
        assertNull(pads[12]!!.map[PadKey.START])
        assertEquals(PadAction.PAUSE, pads[12]!!.map[PadKey.R3])
        assertEquals(PadAction.PAUSE, pads[13]!!.map[PadKey.START])
        assertTrue(pads.refresh(listOf(second.copy(descriptor = "unrelated-device"))))
        assertDefaults(pads[12]!!.map)
    }

    @Test fun legacySonyHidOrderDoesNotBreakCorrectLayoutsOrLosePause() {
        val old = PadDevice(1, "test", PadModel.PS5, hidOrder = true)
        val standard = old.copy(hidOrder = false)
        val buttons = listOf(KEYCODE_BUTTON_B, KEYCODE_BUTTON_C, KEYCODE_BUTTON_A, KEYCODE_BUTTON_X,
            KEYCODE_BUTTON_Y, KEYCODE_BUTTON_Z, KEYCODE_BUTTON_L2, KEYCODE_BUTTON_R2,
            KEYCODE_BUTTON_L1, KEYCODE_BUTTON_R1, KEYCODE_BUTTON_SELECT, KEYCODE_BUTTON_START)
        assertEquals(PadKey.entries, buttons.map { padKey(old.normalize(it)) })
        for (key in PadKey.entries) assertEquals(key, padKey(standard.normalize(key.code)))
        assertEquals(KEYCODE_BUTTON_SELECT, standard.copy(model = PadModel.SERIES).normalize(KEYCODE_BACK))
        assertEquals(KEYCODE_BACK, standard.normalize(KEYCODE_BACK))
        assertEquals(KEYCODE_DPAD_CENTER, shelfKey(old.normalize(KEYCODE_BUTTON_B)))
        assertEquals(KEYCODE_PROG_RED, shelfKey(old.normalize(KEYCODE_BUTTON_A)))
    }

    @Test fun analogTriggersDoNotRepeatOrLeakAfterFocusLoss() {
        val p = Pad(PadDevice(3, "pad", PadModel.SERIES), 1, 1, PadMap(null) {})
        assertEquals(11L, p.triggerEdge(0, .6f, 11))
        assertEquals(0L, p.triggerEdge(0, .5f, 12))
        assertEquals(13L, p.triggerEdge(1, .9f, 13))
        assertEquals(11L, p.triggerEdge(0, .1f, 14))
        p.clearMotion()
        assertEquals(0L, p.triggerEdge(1, .2f, 15))
        assertEquals(16L, p.triggerEdge(1, .7f, 16))
    }

    @Test fun activePadIsIndependentOfItsNumberAndSharingIsExplicit() {
        val first = PadDevice(1, "first", PadModel.PS4)
        val second = PadDevice(2, "second", PadModel.SERIES)
        val pads = Pads { PadMap(null) {} }
        pads.refresh(listOf(first, second))
        val turn = PadTurn(second.id)
        turn.reconcile(pads)
        assertTrue(turn.accepts(pads, second.id))
        assertFalse(turn.accepts(pads, first.id))
        turn.advance(pads, 1)
        assertTrue(turn.shared)
        assertTrue(turn.accepts(pads, second.id) && turn.accepts(pads, first.id))
        assertFalse(turn.accepts(pads, -1))
        turn.advance(pads, -1)
        assertFalse(turn.accepts(pads, first.id))
        turn.advance(pads, -1)
        assertTrue(turn.accepts(pads, first.id))
        turn.advance(pads, -1)
        assertTrue(turn.shared)
        pads.refresh(listOf(second))
        turn.reconcile(pads)
        assertFalse(turn.shared)
        assertTrue(turn.accepts(pads, second.id))
        pads.refresh(emptyList())
        turn.reconcile(pads)
        assertNull(turn.current(pads))
    }

    @Test fun independentMixedMapsFeedOnePortWithoutDroppingHeldKeys() {
        val pads = Pads { PadMap(null) {} }
        pads.refresh(listOf(PadDevice(7, "one", PadModel.ONE), PadDevice(8, "two", PadModel.PS5)))
        val a = pads[7]!!
        val b = pads[8]!!
        a.map.assign(PadAction.L, PadKey.L2)
        b.map.assign(PadAction.R, PadKey.SOUTH)
        val core = Controls()
        core.reset(true)
        fun press(pad: Pad, key: PadKey, down: Boolean) =
            core.key(pad.id, key.code, pad.map[key]?.bits(true) ?: 0, 1, down)
        press(a, PadKey.L1, true)
        press(b, PadKey.L2, true)
        assertEquals(0, core.sample())
        press(a, PadKey.L2, true)
        press(b, PadKey.SOUTH, true)
        assertEquals(3072, core.sample())
        press(b, PadKey.L2, false)
        assertEquals(3072, core.sample())
        press(a, PadKey.L2, false)
        assertEquals(2048, core.sample())
        press(a, PadKey.SOUTH, true)
        press(b, PadKey.SOUTH, false)
        assertEquals(256, core.sample())
        assertEquals(0, b.map[PadKey.SOUTH]?.bits(false))
        assertEquals(4, PadAction.SELECT.bits(false))
        assertEquals(8, PadAction.START.bits(false))
        assertEquals(0, PadAction.SPEED.bits(true))
        assertEquals(0, PadAction.PAUSE.bits(true))
    }

    @Test fun stickHysteresisIsIndependentByAxisAndDirection() {
        val axes = PadAxes()
        assertEquals(0, axes.update(.45f, -.45f, 0f, 0f))
        assertEquals(128 or 16, axes.update(.8f, -.8f, 0f, 0f))
        assertEquals(128 or 16, axes.update(.45f, -.45f, 0f, 0f))
        assertEquals(16, axes.update(-.45f, -.45f, 0f, 0f))
        assertEquals(64 or 32, axes.update(-1f, 1f, 0f, 0f))
        assertEquals(0, axes.update(-.2f, .2f, 0f, 0f))
    }

    @Test fun hatOverridesStickWithoutLatchingItAndClearDropsBoth() {
        val axes = PadAxes()
        assertEquals(64, axes.update(.9f, .9f, -1f, 0f))
        assertEquals(128 or 32, axes.update(.45f, .45f, 0f, 0f))
        assertEquals(64 or 16, axes.update(0f, 0f, -1f, -1f))
        assertEquals(0, axes.update(-.45f, -.45f, 0f, 0f))
        axes.update(1f, 1f, -1f, 0f)
        axes.clear()
        assertEquals(0, axes.directions)
        assertEquals(0, axes.update(.45f, .45f, 0f, 0f))
    }
}
