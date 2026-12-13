package app.m0.intelligence

import app.m0.intelligence.device.CpuVariant
import app.m0.intelligence.device.DeviceProfile
import app.m0.intelligence.device.DeviceProfileCache
import app.m0.intelligence.device.StaticDeviceFacts
import app.m0.intelligence.device.staticFacts
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class DeviceProfileCacheTest {

    private val facts = StaticDeviceFacts(
        fingerprint = "google/husky/husky:15/AP4A.250205.002/12345:user/release-keys",
        sdkInt = 35,
        abis = listOf("arm64-v8a", "armeabi-v7a", "armeabi"),
        socManufacturer = "Google",
        socModel = "Tensor G3",
        performanceClass = 33,
        cores = 9,
        totalRamBytes = 8L * DeviceProfile.GIB,
        isLowRamDevice = false,
        javaHeapLimitMb = 512,
        cpuBackendVariant = "arm64:asimddp+asimdhp+i8mm",
        openClUsable = false
    )

    @Test
    fun `static facts survive an encode and decode, including the optional fields`() {
        assertEquals(facts, StaticDeviceFacts.decode(facts.encode()))
        val bare = facts.copy(socManufacturer = null, socModel = null, abis = emptyList())
        assertEquals(bare, StaticDeviceFacts.decode(bare.encode()))
    }

    @Test
    fun `a newline in a value cannot forge a second field`() {
        val hostile = facts.copy(socModel = "Tensor\ncores=1")
        val decoded = StaticDeviceFacts.decode(hostile.encode())!!
        assertEquals(9, decoded.cores)
    }

    @Test
    fun `anything incomplete or from another version decodes to null so the caller re-measures`() {
        assertNull(StaticDeviceFacts.decode(""))
        assertNull(StaticDeviceFacts.decode("garbage"))
        assertNull(StaticDeviceFacts.decode(facts.encode().replace("v=2", "v=3")))
        // A version-1 cache has no performanceCores; it must be re-measured, not read as zero.
        assertNull(
            StaticDeviceFacts.decode(
                facts.encode().replace("v=2", "v=1").lineSequence()
                    .filterNot { it.startsWith("performanceCores=") }.joinToString("\n")
            )
        )
        assertNull(StaticDeviceFacts.decode(facts.encode().lineSequence().filterNot { it.startsWith("cores=") }.joinToString("\n")))
        assertNull(StaticDeviceFacts.decode(facts.encode().replace("cores=9", "cores=nine")))
    }

    @Test
    fun `the cache answers only for the exact key it was saved under`() {
        val store = MapStateStore()
        val cache = DeviceProfileCache(store)
        assertNull(cache.load("build-A|app=7"))

        cache.save("build-A|app=7", facts)
        assertEquals(facts, DeviceProfileCache(store).load("build-A|app=7"), "persisted, not in memory")
        assertNull(cache.load("build-B|app=7"), "OS update must discard it")
        assertNull(cache.load("build-A|app=8"), "app update must discard it")
    }

    @Test
    fun `saving under a new key replaces the old entry`() {
        val cache = DeviceProfileCache(MapStateStore())
        cache.save("build-A|app=7", facts)
        val newer = facts.copy(cores = 8)
        cache.save("build-B|app=7", newer)
        assertEquals(newer, cache.load("build-B|app=7"))
        assertNull(cache.load("build-A|app=7"))
    }

    @Test
    fun `a profile exposes the six fields the spec listed and round-trips its static half`() {
        val profile = DeviceProfile.unknown().copy(
            socManufacturer = "Qualcomm",
            javaHeapLimitMb = 512,
            cpuBackendVariant = "arm64:asimddp",
            openClUsable = false,
            backgroundRestricted = true,
            standbyBucket = 30
        )
        assertEquals("Qualcomm", profile.staticFacts().socManufacturer)
        assertEquals(512, profile.staticFacts().javaHeapLimitMb)
        assertEquals("arm64:asimddp", profile.staticFacts().cpuBackendVariant)
        assertFalse(profile.staticFacts().openClUsable)
        // Volatile by design: not part of the cached half.
        assertEquals(true, profile.backgroundRestricted)
        assertEquals(30, profile.standbyBucket)
        assertNotEquals(DeviceProfile.STANDBY_BUCKET_UNKNOWN, profile.standbyBucket)
    }

    // ---- CPU feature label ----

    @Test
    fun `an arm cpu is labelled by the extensions every core reports`() {
        val cpuInfo = (0 until 8).joinToString("\n\n") { core ->
            // Cores 6 and 7 are the little cores here and lack i8mm.
            val features = if (core < 6) "fp asimd aes asimdhp asimddp i8mm bf16" else "fp asimd aes asimdhp asimddp"
            "processor\t: $core\nBogoMIPS\t: 38.40\nFeatures\t: $features\nCPU implementer\t: 0x41"
        }
        assertEquals("arm64:asimddp+asimdhp", CpuVariant.fromCpuInfo(cpuInfo))
    }

    @Test
    fun `an arm cpu with none of the extensions is baseline, not unknown`() {
        assertEquals("arm64:baseline", CpuVariant.fromCpuInfo("processor\t: 0\nFeatures\t: fp asimd evtstrm aes\n"))
    }

    @Test
    fun `an x86 cpu uses its flags line`() {
        val cpuInfo = "processor\t: 0\nflags\t\t: fpu vme sse4_2 avx avx2 fma avx512f\nvmx flags\t: ept vpid\n"
        assertEquals("x86_64:avx2+avx512f", CpuVariant.fromCpuInfo(cpuInfo))
    }

    @Test
    fun `unreadable cpuinfo is unknown rather than a guess`() {
        assertEquals(CpuVariant.UNKNOWN, CpuVariant.fromCpuInfo(""))
        assertEquals(CpuVariant.UNKNOWN, CpuVariant.fromCpuInfo("Hardware\t: Qualcomm Technologies, Inc SM8550"))
    }
}
