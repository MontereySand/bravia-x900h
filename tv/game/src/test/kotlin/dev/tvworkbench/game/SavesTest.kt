package dev.tvworkbench.game

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files

class SavesTest {
    @get:Rule val temp = TemporaryFolder()
    private val hash = "a".repeat(64)
    private val offline get() = HomeStorage(temp.root, "dev.tvworkbench.home")
    private val folder get() = File(offline.root, "1/GB-$hash")
    private val first = Save(byteArrayOf(3), byteArrayOf(9), byteArrayOf(7))
    private val second = Save(byteArrayOf(4), byteArrayOf(10), byteArrayOf(8))
    private fun saves() = Saves(offline, 1, "GB", hash)
    private val shelfHome get() = HomeStorage(temp.root, PACKAGE)
    private val shelfDir get() = File(shelfHome.root, "1/GB-$hash")
    private fun shelf() = Saves(shelfHome, 1, "GB", hash)
    private val png = java.util.Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="
    )

    @Test fun automaticPointTracksBothBatteryPartsWhileManualPointsRemainIndependent() {
        val storage = shelf()
        assertNull(storage.point(0))
        assertNull(storage.preview(1))
        storage.store(first.copy(state = null))
        for (slot in 0..3) {
            storage.savePoint(slot, first, png)
            assertArrayEquals(png, shelf().preview(slot))
            val restored = shelf().point(slot)!!
            assertArrayEquals(first.ram, restored.ram)
            assertArrayEquals(first.clock, restored.clock)
            assertArrayEquals(first.state, restored.state)
        }
        assertNull(shelf().load(false)!!.state)
        for (changed in listOf(first.copy(clock = second.clock), first.copy(ram = second.ram))) {
            storage.store(changed.copy(state = null))
            assertNull(shelf().point(0))
            assertNull(storage.preview(0))
            assertThrows(IOException::class.java) { storage.savePoint(0, first, png) }
            assertArrayEquals(first.state, storage.point(1)!!.state)
        }
        storage.savePoint(2, second, png, overwrite = true)
        assertArrayEquals(second.state, shelf().point(2)!!.state)
        assertArrayEquals(first.ram, shelf().previous()!!.ram)
        assertArrayEquals(second.ram, shelf().load(false)!!.ram)
    }

    @Test fun badOrMisplacedPointsCannotDisplaceTheBattery() {
        val storage = shelf()
        storage.store(second.copy(state = null))
        storage.savePoint(1, first, png)
        val file = shelfDir.resolve("1.point")
        file.copyTo(shelfDir.resolve("2.point"))
        assertNull(storage.preview(2))
        assertNull(storage.point(2))
        for (other in listOf(
            Saves(shelfHome, 1, "GB", hash, "changed"),
            Saves(shelfHome, 2, "GB", hash),
            Saves(shelfHome, 1, "GB", "b".repeat(64))
        )) {
            other.savePoint(1, second, png, overwrite = true)
        }
        assertNull(storage.point(1))
        for (path in listOf("2/GB-$hash", "1/GB-${"b".repeat(64)}")) {
            shelfHome.root.resolve("$path/1.point").copyTo(file, overwrite = true)
            assertNull(storage.point(1))
        }
        storage.savePoint(1, first, png, overwrite = true)
        val good = file.readBytes()
        for (offset in listOf(3, 20, good.lastIndex)) {
            val damaged = good.copyOf()
            damaged[offset] = (damaged[offset].toInt() xor 1).toByte()
            file.writeBytes(damaged)
            assertNull(storage.point(1))
            if (offset == good.lastIndex) assertArrayEquals(png, storage.preview(1))
            else assertNull(storage.preview(1))
        }
        file.writeBytes(good.copyOf(good.size - 1))
        assertNull(storage.preview(1))
        assertArrayEquals(second.ram, shelf().load(false)!!.ram)
        assertNull(storage.previous())
    }

    @Test fun missingPreviewDoesNotAuthorizeReplacingAnExistingSlot() {
        val storage = shelf()
        assertFalse(storage.occupied(1))
        storage.savePoint(1, first, png)
        val changed = Saves(shelfHome, 1, "GB", hash, "different-core")
        assertNull(changed.preview(1))
        assertTrue(changed.occupied(1))
        assertThrows(IOException::class.java) { changed.savePoint(1, second, png) }
        assertArrayEquals(first.state, storage.point(1)!!.state)
        val file = shelfDir.resolve("1.point")
        val damaged = byteArrayOf(42)
        file.writeBytes(damaged)
        assertNull(storage.preview(1))
        assertTrue(storage.occupied(1))
        assertThrows(IOException::class.java) { storage.savePoint(1, second, png) }
        assertArrayEquals(damaged, file.readBytes())
        storage.savePoint(1, second, png, overwrite = true)
        assertArrayEquals(second.state, storage.point(1)!!.state)
    }

    @Test fun interruptedPointReplacementAndInvalidInputLeaveTheOldPointUsable() {
        val storage = shelf()
        storage.savePoint(3, first, png)
        val stage = shelfDir.resolve("3.point.new")
        assertTrue(stage.mkdir())
        assertThrows(IOException::class.java) { storage.savePoint(3, second, png, overwrite = true) }
        assertThrows(IOException::class.java) { storage.savePoint(3, second, ByteArray(262145), overwrite = true) }
        assertThrows(IOException::class.java) { storage.savePoint(3, second.copy(state = null), png, overwrite = true) }
        assertThrows(IOException::class.java) { storage.savePoint(3, second.copy(state = ByteArray(2097153)), png, overwrite = true) }
        assertThrows(IllegalArgumentException::class.java) { storage.savePoint(4, first, png) }
        assertArrayEquals(first.state, shelf().point(3)!!.state)
        assertTrue(stage.delete())
        stage.writeBytes(byteArrayOf(0))
        storage.savePoint(3, second, png, overwrite = true)
        assertArrayEquals(second.state, shelf().point(3)!!.state)
        assertNull(shelf().load(false))
    }

    @Test fun oldGenerationsSurviveClockTicksAndAnInterruptedReplacement() {
        val storage = shelf()
        storage.store(first.copy(state = null))
        storage.store(second.copy(state = null))
        shelfDir.resolve("current").writeBytes(byteArrayOf(1, 0))
        storage.savePoint(0, second, png)
        assertArrayEquals(second.state, shelf().point(0)!!.state)
        for (tick in 11..14) {
            val changed = second.copy(clock = byteArrayOf(tick.toByte()), state = null)
            shelf().store(changed)
            assertArrayEquals(changed.clock, shelf().load(false)!!.clock)
            assertNull(shelf().point(0))
            val previous = shelf().previous()!!
            assertArrayEquals(first.ram, previous.ram)
            assertArrayEquals(first.clock, previous.clock)
        }
        assertTrue(shelfDir.resolve("new").mkdir())
        assertThrows(IOException::class.java) { shelf().restore(first.copy(state = null), 0) }
        val current = shelf().load(false)!!
        assertArrayEquals(second.ram, current.ram)
        assertArrayEquals(byteArrayOf(14), current.clock)
        assertArrayEquals(first.clock, shelf().previous()!!.clock)
    }

    @Test fun failedAutoPointLeavesCommittedBatteryIntact() {
        val storage = shelf()
        storage.store(first.copy(state = null))
        assertTrue(shelfDir.resolve("0.resume.new").mkdir())
        assertThrows(IOException::class.java) { storage.savePoint(0, first, png) }
        val saved = shelf().load(false)!!
        assertArrayEquals(first.ram, saved.ram)
        assertArrayEquals(first.clock, saved.clock)
        assertNull(saved.state)
    }

    @Test fun restoringMotionWithIdenticalBatteryCommitsOrRollsBackWithItsResumePoint() {
        val storage = shelf()
        storage.store(first.copy(state = null))
        storage.store(second.copy(state = null))
        storage.savePoint(0, second, png)
        val manual = second.copy(state = first.state)
        storage.savePoint(1, manual, png)
        val blocker = shelfDir.resolve("new")
        assertTrue(blocker.mkdir())
        assertThrows(IOException::class.java) { storage.restore(manual, 1) }
        assertArrayEquals(second.state, shelf().point(0)!!.state)
        assertArrayEquals(first.ram, shelf().previous()!!.ram)
        assertTrue(blocker.delete())
        storage.restore(manual, 1)
        assertArrayEquals(first.state, shelf().point(0)!!.state)
        assertArrayEquals(first.ram, shelf().previous()!!.ram)
        storage.restore(second.copy(state = null), 0)
        assertNull(shelf().point(0))
        assertArrayEquals(first.ram, shelf().previous()!!.ram)
        assertArrayEquals(first.state, shelf().point(1)!!.state)
    }

    @Test fun previousReadsOnlyAnIntactCommittedBatteryWithoutRotatingIt() {
        val storage = shelf()
        storage.store(first.copy(state = null))
        assertNull(storage.previous())
        storage.store(second.copy(state = null))
        val backup = shelf().previous()!!
        assertArrayEquals(first.ram, backup.ram)
        assertArrayEquals(first.clock, backup.clock)
        assertNull(backup.state)
        assertArrayEquals(second.ram, storage.load(true)!!.ram)
        val pending = shelfDir.resolve("0.pending")
        pending.writeBytes(byteArrayOf(0))
        assertNull(storage.previous())
        assertTrue(pending.delete())
        shelfDir.resolve("0.clock").writeBytes(byteArrayOf(0))
        assertNull(storage.previous())
        assertArrayEquals(second.clock, shelf().load(true)!!.clock)
    }

    private fun twoBanks(manual: Save = first): Saves = shelf().apply {
        store(first.copy(state = null))
        savePoint(0, first, png)
        store(second.copy(state = null))
        savePoint(0, second, png)
        savePoint(1, manual, png)
    }

    @Test fun verifiedManualPointCanReplaceTwoDamagedBanksWithoutLosingEvidence() {
        val disk = twoBanks()
        val manual = shelfDir.resolve("1.point").readBytes()
        val bad = shelfDir.resolve("0.ram")
        bad.writeBytes(bad.readBytes().apply { this[lastIndex] = 0 })
        assertTrue(shelfDir.resolve("1.clock").delete())
        shelfDir.resolve("1.pending").writeBytes(byteArrayOf(1))
        val damaged = shelfDir.listFiles()!!.filterNot { it.name == "1.point" }
            .associate { it.name to it.readBytes() }
        assertThrows(IOException::class.java) { shelf().load(false) }
        assertTrue(disk.restoreFirstSlot {
            assertArrayEquals(first.state, it.state)
            true
        })
        assertArrayEquals(first.ram, disk.committedBattery!!.ram)
        assertArrayEquals(first.clock, shelf().load(false)!!.clock)
        assertArrayEquals(first.state, shelf().point(0)!!.state)
        assertArrayEquals(png, shelf().preview(0))
        assertNull(shelf().previous())
        disk.store(second.copy(state = null))
        disk.store(first.copy(state = null))
        assertArrayEquals(manual, shelfDir.resolve("1.point").readBytes())
        val archive = shelfDir.listFiles()!!.single { it.name.startsWith("damaged-") }
        assertEquals(damaged.keys, archive.list()!!.toSet())
        for ((name, bytes) in damaged) assertArrayEquals(bytes, archive.resolve(name).readBytes())
    }

    @Test fun badCurrentKeepsOnlyDistinctIntactPreviousRam() {
        for (manual in listOf(first.copy(clock = second.clock), second)) {
            twoBanks(manual)
            shelfDir.resolve("1.ram").writeBytes(byteArrayOf(42))
            assertTrue(shelf().restoreFirstSlot { true })
            assertArrayEquals(manual.state, shelf().point(0)!!.state)
            if (manual === second) assertArrayEquals(first.ram, shelf().previous()!!.ram)
            else assertNull(shelf().previous())
            val archive = shelfDir.listFiles()!!.single { it.isDirectory }
            assertEquals(setOf("current", "1.ram", "1.clock", "1.resume"), archive.list()!!.toSet())
            assertTrue(shelfDir.deleteRecursively())
        }
    }

    @Test fun committedPendingCurrentAndLegacyBanksRemainEligibleInNewestFirstOrder() {
        twoBanks(first.copy(ram = byteArrayOf(5)))
        val pending = shelfDir.resolve("1.pending")
        pending.writeBytes(byteArrayOf(1))
        assertTrue(shelf().restoreFirstSlot { true })
        assertFalse(pending.exists())
        assertArrayEquals(second.ram, shelf().previous()!!.ram)
        shelfDir.resolve("current").writeBytes(byteArrayOf(1, 0))
        shelf().savePoint(1, second, png, overwrite = true)
        assertTrue(shelf().restoreFirstSlot { true })
        assertArrayEquals(second.state, shelf().point(0)!!.state)
        assertArrayEquals(first.ram, shelf().previous()!!.ram)
    }

    @Test fun pendingPreviousIsNeverTrustedOrMistakenForCorruption() {
        twoBanks(second)
        val marker = shelfDir.resolve("current")
        val old = marker.readBytes()
        shelfDir.resolve("0.pending").writeBytes(byteArrayOf(0))
        val ram = shelfDir.resolve("1.ram")
        val intact = ram.readBytes()
        ram.writeBytes(byteArrayOf(0))
        assertThrows(IOException::class.java) { shelf().restoreFirstSlot { true } }
        assertArrayEquals(old, marker.readBytes())
        ram.writeBytes(intact)
        assertTrue(shelf().restoreFirstSlot { true })
        assertNull(shelf().previous())
        assertFalse(shelfDir.listFiles()!!.any { it.isDirectory })
    }

    @Test fun firstRestoreCanStartEmptyOrReplaceAnInterruptedFirstWrite() {
        shelf().savePoint(1, first, png)
        assertTrue(shelf().restoreFirstSlot { true })
        assertArrayEquals(first.state, shelf().point(0)!!.state)
        assertTrue(shelfDir.resolve("current").delete())
        val ram = shelfDir.resolve("0.ram")
        ram.writeBytes(byteArrayOf(0))
        assertThrows(IOException::class.java) { shelf().restoreFirstSlot { true } }
        assertFalse(shelfDir.resolve("current").exists())
        shelfDir.resolve("0.pending").writeBytes(byteArrayOf(0))
        assertTrue(shelf().restoreFirstSlot { true })
        assertArrayEquals(first.ram, shelf().load(false)!!.ram)
        assertNull(shelf().previous())
    }

    @Test fun unknownMarkerCannotBeDiscardedButSingleIntactMarkerlessBankCanBeKept() {
        twoBanks()
        val marker = shelfDir.resolve("current")
        for (bad in listOf(byteArrayOf(), byteArrayOf(1, 1), byteArrayOf(1, 0, 1, 0))) {
            marker.writeBytes(bad)
            assertThrows(IOException::class.java) { shelf().restoreFirstSlot { true } }
            assertArrayEquals(bad, marker.readBytes())
        }
        assertTrue(marker.delete())
        assertThrows(IOException::class.java) { shelf().restoreFirstSlot { true } }
        assertFalse(marker.exists())
        for (kind in listOf("ram", "clock", "resume")) assertTrue(shelfDir.resolve("0.$kind").delete())
        assertTrue(shelf().restoreFirstSlot { true })
        assertArrayEquals(second.ram, shelf().previous()!!.ram)
    }

    @Test fun rejectionOrCorruptPayloadDoesNotRepairOrArchiveAnything() {
        val disk = twoBanks()
        val marker = shelfDir.resolve("current")
        val old = marker.readBytes()
        shelfDir.resolve("1.ram").writeBytes(byteArrayOf(0))
        assertFalse(disk.restoreFirstSlot { false })
        val point = shelfDir.resolve("1.point")
        point.writeBytes(point.readBytes().apply { this[lastIndex] = (last().toInt() xor 1).toByte() })
        assertArrayEquals(png, disk.preview(1))
        assertFalse(disk.restoreFirstSlot { throw AssertionError("Damaged payload reached the core") })
        assertArrayEquals(old, marker.readBytes())
        assertFalse(shelfDir.listFiles()!!.any { it.isDirectory })
        assertFalse(shelfDir.resolve("2.pending").exists())
    }

    @Test fun inspectionErrorsAreNotCorruptionEvenWhenTheOtherPartIsDamaged() {
        twoBanks()
        val marker = shelfDir.resolve("current")
        val old = marker.readBytes()
        shelfDir.resolve("0.ram").writeBytes(byteArrayOf(0))
        val clock = shelfDir.resolve("0.clock")
        assertTrue(clock.delete())
        assertTrue(clock.mkdir())
        assertThrows(IOException::class.java) { shelf().restoreFirstSlot { true } }
        assertTrue(clock.delete())
        Files.createSymbolicLink(clock.toPath(), shelfDir.resolve("missing").toPath())
        assertThrows(IOException::class.java) { shelf().restoreFirstSlot { true } }
        Files.delete(clock.toPath())
        assertArrayEquals(old, marker.readBytes())
        assertFalse(shelfDir.listFiles()!!.any { it.isDirectory })
    }

    @Test fun combinedSizeRejectsOtherwiseValidPartsAndCannotAdoptAnUnmarkedBank() {
        val storage = shelf()
        storage.store(Save(ByteArray(131072), byteArrayOf(), null))
        storage.store(second.copy(state = null))
        storage.savePoint(1, first, png)
        val ram = shelfDir.resolve("1.ram")
        ram.copyTo(shelfDir.resolve("2.ram"))
        shelfDir.resolve("1.clock").copyTo(shelfDir.resolve("2.clock"))
        shelfDir.resolve("0.ram").copyTo(ram, overwrite = true)
        shelfDir.resolve("current").writeBytes(byteArrayOf(1, 0, -1, 2))
        assertTrue(shelf().restoreFirstSlot { true })
        assertArrayEquals(first.state, shelf().point(0)!!.state)
        assertNull(shelf().previous())
        val archive = shelfDir.listFiles()!!.single { it.isDirectory }
        assertEquals(setOf("current", "1.ram", "1.clock"), archive.list()!!.toSet())
    }

    @Test fun stagingLinksCannotOverwriteTheManualPoint() {
        twoBanks()
        val point = shelfDir.resolve("1.point")
        val manual = point.readBytes()
        val marker = shelfDir.resolve("current")
        val old = marker.readBytes()
        for (name in listOf("2.pending", "2.ram", "2.clock", "2.resume", "new")) {
            val path = shelfDir.resolve(name).toPath()
            Files.createSymbolicLink(path, point.toPath())
            assertThrows(IOException::class.java) { shelf().restoreFirstSlot { true } }
            Files.delete(path)
            assertArrayEquals(manual, point.readBytes())
            assertArrayEquals(old, marker.readBytes())
        }
    }

    @Test fun failedArchiveCopyNeverStagesOrPublishesTheRestore() {
        twoBanks()
        val marker = shelfDir.resolve("current")
        val old = marker.readBytes()
        shelfDir.resolve("1.ram").writeBytes(byteArrayOf(0))
        val resume = shelfDir.resolve("1.resume")
        assertTrue(resume.setReadable(false, false))
        try {
            assertThrows(IOException::class.java) { shelf().restoreFirstSlot { true } }
            assertArrayEquals(old, marker.readBytes())
            assertFalse(shelfDir.resolve("2.pending").exists())
        } finally {
            assertTrue(resume.setReadable(true, true))
        }
    }

    @Test fun failedResumeWriteAndFailedMarkerSwapPreserveBothBanksAndAllowRetry() {
        twoBanks()
        val before = shelfDir.listFiles()!!.associate { it.name to it.readBytes() }
        val disk = shelf()
        for (name in listOf("2.resume.new", "new")) {
            val blocker = shelfDir.resolve(name)
            assertTrue(blocker.mkdir())
            assertThrows(IOException::class.java) { disk.restoreFirstSlot { true } }
            assertTrue(blocker.delete())
            assertNull(disk.committedBattery)
            for ((part, bytes) in before) assertArrayEquals(bytes, shelfDir.resolve(part).readBytes())
            assertTrue(shelfDir.resolve("2.pending").exists())
            assertArrayEquals(second.state, shelf().point(0)!!.state)
            assertArrayEquals(first.ram, shelf().previous()!!.ram)
        }
        assertTrue(disk.restoreFirstSlot { true })
        assertArrayEquals(first.state, shelf().point(0)!!.state)
    }

    @Test fun shelfToolsAreUnavailableToSignedHomeCallers() {
        val home = saves()
        home.store(first)
        assertThrows(IOException::class.java) { home.savePoint(1, first, png) }
        assertThrows(IOException::class.java) { home.point(1) }
        assertThrows(IOException::class.java) { home.preview(1) }
        assertThrows(IOException::class.java) { home.previous() }
        assertThrows(IOException::class.java) { home.restoreFirstSlot { true } }
        assertArrayEquals(first.state, home.load(false)!!.state)
    }

    @Test fun shelfUsesOnlyCartridgeProgressAndRecoversPreviousGeneration() {
        val home = HomeStorage(temp.root, PACKAGE)
        fun shelf() = Saves(home, 1, "GB", hash)
        val store = shelf()
        store.store(first.copy(state = null))
        store.store(second.copy(state = null))
        assertThrows(IOException::class.java) { store.store(first) }
        val loaded = shelf().load(false)!!
        assertArrayEquals(second.ram, loaded.ram)
        assertArrayEquals(second.clock, loaded.clock)
        assertNull(loaded.state)
        val dir = File(home.root, "1/GB-$hash")
        assertFalse(dir.listFiles()!!.any { it.extension == "snapshot" })
        File(dir, "1.ram").writeBytes(byteArrayOf(0))
        val recovered = shelf().load(false)!!
        assertArrayEquals(first.ram, recovered.ram)
        assertArrayEquals(first.clock, recovered.clock)
        assertNull(saves().load(false))
    }

    @Test fun titleScreenAndCoreUpdateKeepBatteryAndRtcButRejectIncompatibleSnapshot() {
        saves().store(first)
        assertArrayEquals(first.state, saves().load(false)!!.state)
        val title = saves().load(true)!!
        assertArrayEquals(first.clock, title.clock)
        assertArrayEquals(first.ram, title.ram)
        assertNull(title.state)
        assertArrayEquals(first.state, saves().load(false)!!.state)
        val newCore = Saves(offline, 1, "GB", hash, "changed")
        val upgraded = newCore.load(false)!!
        assertArrayEquals(first.ram, upgraded.ram)
        assertNull(upgraded.state)
        assertNotNull(newCore.warning)
    }

    @Test fun swappedOrCorruptStateCannotCrossSlotsOrModels() {
        saves().store(first)
        assertNull(Saves(offline, 2, "GB", hash).load(false))
        assertNull(Saves(offline, 1, "GBC", hash).load(false))
        assertNull(Saves(offline, 1, "GB", "b".repeat(64)).load(false))
        val other = Saves(offline, 2, "GB", hash)
        other.store(second)
        File(folder, "0.snapshot").copyTo(File(offline.root, "2/GB-$hash/0.snapshot"), overwrite = true)
        val recovered = other.load(false)!!
        assertNull(recovered.state)
        assertArrayEquals(second.ram, recovered.ram)
        assertTrue(File(offline.root, "2/GB-$hash/0.snapshot.damaged").exists())
    }

    @Test fun shelfAndHomeKeepSeparateProgressForTheSameCartridge() {
        val home = Saves(offline, 1, "GB", hash)
        val standalone = shelf()
        home.store(first)
        assertNull(standalone.load(false))
        standalone.store(second.copy(state = null))
        assertArrayEquals(first.ram, home.load(false)!!.ram)
        assertArrayEquals(second.ram, standalone.load(false)!!.ram)
        for (caller in listOf("${offline.caller}.preview", "${offline.caller}.debug", "../${offline.caller}")) {
            assertThrows(IllegalArgumentException::class.java) { HomeStorage(temp.root, caller) }
        }
    }

    @Test fun ambiguousLegacySaveIsNeverClaimedOrOverwritten() {
        val legacy = temp.root.resolve("1/GB-$hash")
        legacy.mkdirs()
        val battery = legacy.resolve("0.ram")
        battery.writeBytes(first.ram)
        val marker = legacy.resolve("current")
        marker.writeBytes(byteArrayOf(0, 1))
        for ((home, save) in listOf(offline to second, shelfHome to second.copy(state = null))) {
            val storage = Saves(home, 1, "GB", hash)
            assertNull(storage.load(false))
            assertNotNull(storage.warning)
            storage.store(save)
            assertArrayEquals(save.ram, Saves(home, 1, "GB", hash).load(true)!!.ram)
        }
        assertArrayEquals(first.ram, battery.readBytes())
        assertArrayEquals(byteArrayOf(0, 1), marker.readBytes())
        assertEquals(setOf("0.ram", "current"), legacy.list()!!.toSet())
    }

    @Test fun interruptedCommitDoesNotExposeNewRamOrDestroyLastGoodBattery() {
        val storage = saves()
        storage.store(first)
        File(folder, "1.clock").mkdir()
        assertThrows(IOException::class.java) { storage.store(second) }
        val reopened = saves()
        val intact = reopened.load(false)!!
        assertArrayEquals(first.ram, intact.ram)
        assertArrayEquals(first.clock, intact.clock)
        assertArrayEquals(first.state, intact.state)
        File(folder, "1.clock").delete()
        reopened.store(second)
        File(folder, "1.ram").writeBytes(byteArrayOf(0))
        assertArrayEquals(first.state, saves().load(false)!!.state)
        File(folder, "0.ram").writeBytes(byteArrayOf(0))
        assertThrows(IOException::class.java) { saves().load(false) }
    }

    @Test fun missingMarkerRecoversOnlyUnambiguousBatteryAndNeverWritesOverTwoCandidates() {
        saves().store(first)
        File(folder, "current").delete()
        val recovered = saves()
        assertArrayEquals(first.ram, recovered.load(true)!!.ram)
        assertNotNull(recovered.warning)
        saves().store(second)
        val marker = File(folder, "current")
        val committed = marker.readBytes()
        marker.delete()
        assertThrows(IOException::class.java) { saves().store(first) }
        marker.writeBytes(committed)
        assertArrayEquals(second.ram, saves().load(false)!!.ram)
    }

    @Test fun killAfterMarkerSwapLeavesUsableBackup() {
        saves().store(first)
        File(folder, "0.pending").writeBytes(byteArrayOf(0))
        val reopened = saves()
        assertArrayEquals(first.ram, reopened.load(false)!!.ram)
        reopened.store(second)
        File(folder, "1.clock").writeBytes(byteArrayOf(0))
        assertArrayEquals(first.state, saves().load(false)!!.state)
    }

    @Test fun impossibleCombinedBatteryAndClockCannotDisplaceWorkingSave() {
        val storage = saves()
        storage.store(first)
        assertThrows(IOException::class.java) { storage.store(second.copy(ram = ByteArray(131072))) }
        assertArrayEquals(first.ram, saves().load(false)!!.ram)
    }

    @Test fun partiallyOverwrittenBackupIsNeverPromoted() {
        val storage = saves()
        storage.store(first)
        storage.store(second)
        File(folder, "0.snapshot").delete()
        File(folder, "0.snapshot").mkdir()
        assertThrows(IOException::class.java) { storage.store(first) }
        assertArrayEquals(second.ram, saves().load(false)!!.ram)
        File(folder, "1.clock").writeBytes(byteArrayOf(0))
        assertThrows(IOException::class.java) { saves().load(false) }
    }

    @Test fun importRejectsGoneDriveOrInvalidHeaderAndPreservesTheOriginalCopy() {
        val gb = ByteArray(32768)
        byteArrayOf(0xce.toByte(), 0xed.toByte(), 0x66, 0x66).copyInto(gb, 0x104)
        "DOCK".toByteArray().copyInto(gb, 0x134)
        gb[0x14d] = (-25 - (0x134..0x14c).sumOf { gb[it].toInt() }).toByte()
        val (id, title) = copyCartridge(offline, 4, gb.inputStream())
        val truncated = gb.copyOf()
        truncated[0x148] = 1
        truncated[0x14d] = (truncated[0x14d] - 1).toByte()
        assertThrows(IOException::class.java) { copyCartridge(offline, 4, truncated.inputStream()) }
        val cancelled = object : java.io.InputStream() {
            override fun read(): Int = throw AssertionError("Read after cancellation")
        }
        assertThrows(IOException::class.java) { copyCartridge(offline, 4, cancelled) { true } }
        assertEquals("DOCK", title)
        assertTrue(allowed(4, id))
        assertFalse(allowed(1, "orbit-gba"))
        assertFalse(allowed(1, "test-gb"))
        assertFalse(allowed(1, "own-GB-${"A".repeat(64)}"))
        assertFalse(allowed(1, "$id/.."))
        assertFalse(allowed(0, id))
        assertFalse(allowed(5, id))
        val broken = object : java.io.InputStream() {
            override fun read(): Int = throw IOException("Drive removed")
        }
        assertThrows(IOException::class.java) { copyCartridge(offline, 4, broken) }
        assertThrows(IOException::class.java) { copyCartridge(offline, 4, ByteArray(32768).inputStream()) }
        assertArrayEquals(gb, offline.imported(4, id).readBytes())
        assertFalse(File(offline.root, "copies/4/incoming").exists())
        offline.imported(4, id).delete()
        assertFalse(offline.imported(4, id).exists())
        val legacy = File(temp.root, "copies/4/$id")
        legacy.parentFile.mkdirs()
        legacy.writeBytes(gb)
        assertThrows(LegacyCopy::class.java) { offline.imported(4, id) }
        assertThrows(IOException::class.java) { copyCartridge(offline, 4, broken) }
        assertThrows(LegacyCopy::class.java) { offline.imported(4, id) }
        copyCartridge(offline, 4, gb.inputStream())
        assertArrayEquals(gb, offline.imported(4, id).readBytes())
        assertArrayEquals(gb, legacy.readBytes())
    }

    @Test fun deletingOneManualPointPreservesBothBatteryBanksResumeAndOtherSlots() {
        val storage = twoBanks()
        storage.savePoint(2, second, png)
        storage.savePoint(3, first, png)
        val others = shelfDir.listFiles()!!.filter { it.name != "2.point" }.associateWith { it.readBytes() }

        storage.deletePoint(2)

        assertFalse(storage.occupied(2))
        assertNull(storage.preview(2))
        assertNull(storage.point(2))
        assertEquals(others.keys, shelfDir.listFiles()!!.toSet())
        for ((file, bytes) in others) assertArrayEquals(file.name, bytes, file.readBytes())
        assertArrayEquals(second.state, shelf().point(0)!!.state)
        assertArrayEquals(first.ram, shelf().previous()!!.ram)
        assertArrayEquals(second.ram, shelf().load(false)!!.ram)
    }

    @Test fun deletionRejectsAutomaticMissingAndLinkedPoints() {
        val storage = twoBanks()
        val target = shelfDir.resolve("1.point").toPath()
        val link = shelfDir.resolve("2.point").toPath()
        val original = Files.readAllBytes(target)
        Files.createSymbolicLink(link, target)

        assertThrows(IllegalArgumentException::class.java) { storage.deletePoint(0) }
        assertThrows(IOException::class.java) { storage.deletePoint(2) }
        assertThrows(IOException::class.java) { storage.deletePoint(3) }
        assertTrue(Files.isSymbolicLink(link))
        assertArrayEquals(original, Files.readAllBytes(target))
        assertArrayEquals(second.state, storage.point(0)!!.state)
    }

    @Test fun deletionRejectsRedirectedCartridgeDirectories() {
        val storage = twoBanks()
        val dir = shelfDir.toPath()
        val originalDir = dir.resolveSibling("original")
        Files.move(dir, originalDir)
        Files.createSymbolicLink(dir, originalDir)

        assertThrows(IOException::class.java) { storage.deletePoint(1) }
        assertTrue(Files.isRegularFile(originalDir.resolve("1.point")))
    }
}
