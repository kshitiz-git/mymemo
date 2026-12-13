package app.m0.intelligence.device

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.storage.StorageManager
import android.system.OsConstants
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.util.UUID

/**
 * Reads the device. Everything here is a documented Android API call; nothing is inferred from a
 * device name, and no capability is invented because a spec sheet claims it.
 *
 * Deliberately absent, because Android exposes no portable way to ask: NPU presence or throughput,
 * GPU memory, core frequency, big/little topology. Anything of that kind is benchmarked instead.
 *
 * The static half of the profile is measured once per (build fingerprint, app version) and cached in
 * [store]; the volatile half is read fresh on every [profile] and [sample].
 */
class DeviceCapabilityEngine(
    context: Context,
    store: DeviceStateStore
) {

    private val appContext = context.applicationContext
    private val cache = DeviceProfileCache(store)
    private val activityManager =
        appContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    private val powerManager =
        appContext.getSystemService(Context.POWER_SERVICE) as PowerManager

    /** Set once by the app after the first frame, before any model loads. */
    @Volatile
    var measuredAppOverheadBytes: Long = RuntimePolicyEngine.DEFAULT_APP_OVERHEAD_BYTES
        private set

    /**
     * The full profile: cached static facts plus every volatile field read now. Reads storage and
     * the exit history, so it is for (re)selection; [sample] is the cheap path for a watch loop.
     */
    fun profile(exit: ExitRecord? = lastExit()): DeviceProfile {
        val facts = staticFacts()
        val memory = ActivityManager.MemoryInfo().also(activityManager::getMemoryInfo)
        val battery = batteryStatus()
        return DeviceProfile(
            fingerprint = facts.fingerprint,
            sdkInt = facts.sdkInt,
            abis = facts.abis,
            socManufacturer = facts.socManufacturer,
            socModel = facts.socModel,
            performanceClass = facts.performanceClass,
            cores = facts.cores,
            totalRamBytes = facts.totalRamBytes,
            availRamBytes = memory.availMem,
            memoryThresholdBytes = memory.threshold,
            memoryLow = memory.lowMemory,
            isLowRamDevice = facts.isLowRamDevice,
            usableStorageBytes = usableStorageBytes(),
            thermalStatus = thermalStatus(),
            thermalHeadroom = thermalHeadroom(),
            charging = battery.first,
            batteryPercent = battery.second,
            powerSaveMode = powerSaveMode(),
            lastExitWasResourceKill = exit?.isResourceKill ?: false,
            javaHeapLimitMb = facts.javaHeapLimitMb,
            cpuBackendVariant = facts.cpuBackendVariant,
            openClUsable = facts.openClUsable,
            backgroundRestricted = backgroundRestricted(),
            standbyBucket = standbyBucket(),
            performanceCores = facts.performanceCores
        )
    }

    /**
     * [base] with only the fields that move second to second re-read: memory, thermal, battery,
     * power saver. No storage scan, no exit-history IPC, no sleeping. Safe to call every few seconds.
     */
    fun sample(base: DeviceProfile): DeviceProfile {
        val memory = ActivityManager.MemoryInfo().also(activityManager::getMemoryInfo)
        val battery = batteryStatus()
        return base.copy(
            availRamBytes = memory.availMem,
            memoryThresholdBytes = memory.threshold,
            memoryLow = memory.lowMemory,
            thermalStatus = thermalStatus(),
            thermalHeadroom = thermalHeadroom(),
            charging = battery.first,
            batteryPercent = battery.second,
            powerSaveMode = powerSaveMode()
        )
    }

    /**
     * Called once after the UI is drawn and before a model loads, so the budget subtracts what the
     * app itself already costs rather than a guess.
     */
    fun measureAppOverhead() {
        val pss = runCatching {
            activityManager.getProcessMemoryInfo(intArrayOf(android.os.Process.myPid()))
                .firstOrNull()?.totalPss?.toLong()?.times(1024L)
        }.getOrNull()
        if (pss != null && pss > 0) {
            // A margin over the measured value: Compose grows a little as more screens are visited,
            // and being wrong here means being killed.
            measuredAppOverheadBytes = pss + OVERHEAD_MARGIN_BYTES
        }
    }

    /**
     * The newest record in `getHistoricalProcessExitReasons`, the only honest source of "the
     * configuration we chose last time killed us". A process the system reclaimed for memory is a
     * fact; a crash report is an opinion. Null below API 30, where the record does not exist.
     */
    fun lastExit(): ExitRecord? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return runCatching {
            activityManager.getHistoricalProcessExitReasons(appContext.packageName, 0, 1)
                .firstOrNull()
                ?.let { info ->
                    ExitRecord(
                        timestampMs = info.timestamp,
                        kind = when {
                            info.reason == ApplicationExitInfo.REASON_LOW_MEMORY -> ExitKind.LOW_MEMORY
                            info.reason == ApplicationExitInfo.REASON_SIGNALED &&
                                info.status == OsConstants.SIGKILL -> ExitKind.SIGKILL
                            else -> ExitKind.OTHER
                        },
                        wasCached = info.importance >= ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED
                    )
                }
        }.getOrNull()
    }

    private fun staticFacts(): StaticDeviceFacts {
        val cacheKey = "${Build.FINGERPRINT.orEmpty()}|app=${appVersionCode()}"
        return cache.load(cacheKey) ?: measureStaticFacts().also { cache.save(cacheKey, it) }
    }

    private fun measureStaticFacts(): StaticDeviceFacts {
        val memory = ActivityManager.MemoryInfo().also(activityManager::getMemoryInfo)
        return StaticDeviceFacts(
            fingerprint = Build.FINGERPRINT.orEmpty().ifBlank { "unknown" },
            sdkInt = Build.VERSION.SDK_INT,
            abis = Build.SUPPORTED_ABIS?.toList().orEmpty(),
            socManufacturer = socManufacturer(),
            socModel = socModel(),
            performanceClass = performanceClass(),
            cores = onlineCores(),
            totalRamBytes = memory.totalMem,
            isLowRamDevice = activityManager.isLowRamDevice,
            javaHeapLimitMb = activityManager.largeMemoryClass,
            cpuBackendVariant = cpuBackendVariant(),
            openClUsable = false,
            performanceCores = performanceCores()
        )
    }

    /** Reads every core's maximum frequency; see [CpuTopology.performanceCores]. 0 when unreadable. */
    private fun performanceCores(): Int = runCatching {
        val cpus = File("/sys/devices/system/cpu").listFiles { file -> file.name.matches(Regex("cpu\\d+")) }
            .orEmpty()
        CpuTopology.performanceCores(
            cpus.mapNotNull { cpu ->
                File(cpu, "cpufreq/cpuinfo_max_freq").takeIf(File::canRead)?.readText()?.trim()?.toLongOrNull()
            }
        )
    }.getOrDefault(0)

    private fun appVersionCode(): Long = runCatching {
        PackageInfoCompat.getLongVersionCode(
            appContext.packageManager.getPackageInfo(appContext.packageName, 0)
        )
    }.getOrDefault(0L)

    /** `Build.SOC_MANUFACTURER`, API 31+. */
    private fun socManufacturer(): String? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) knownOrNull(Build.SOC_MANUFACTURER) else null

    /** `Build.SOC_MODEL`, API 31+. */
    private fun socModel(): String? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) knownOrNull(Build.SOC_MODEL) else null

    /** `Build.UNKNOWN` ("unknown") and blanks are what the platform returns for "not reported". */
    private fun knownOrNull(value: String?): String? =
        value?.takeIf { it.isNotBlank() && !it.equals(Build.UNKNOWN, ignoreCase = true) }

    /**
     * `Build.VERSION.MEDIA_PERFORMANCE_CLASS` was added in **API 31** (verified against the
     * android-35 `api-versions.xml`; the spec's "API 30" is wrong). It reports 0 whenever the device
     * declares nothing, which is most devices, so 0 means "undeclared", never "slow", and callers
     * must not rank on it alone.
     *
     * The spec asks for `androidx.core:core-performance`, whose curated table fills in devices that
     * declare nothing. That artifact is not in the offline dependency cache this build runs from, so
     * it is not added; swap this body for `DevicePerformance.mediaPerformanceClass` once it is.
     */
    private fun performanceClass(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { Build.VERSION.MEDIA_PERFORMANCE_CLASS }.getOrDefault(0)
        } else {
            0
        }

    /**
     * Android takes cores offline under thermal and power pressure, so a single reading is a
     * snapshot of a moving number. Sample it and keep the highest.
     */
    private fun onlineCores(): Int {
        var best = 1
        repeat(CORE_SAMPLES) {
            best = maxOf(best, Runtime.getRuntime().availableProcessors())
            Thread.sleep(CORE_SAMPLE_INTERVAL_MS)
        }
        return best
    }

    private fun cpuBackendVariant(): String = runCatching {
        CpuVariant.fromCpuInfo(File("/proc/cpuinfo").readText())
    }.getOrDefault(CpuVariant.UNKNOWN)

    private fun usableStorageBytes(): Long = runCatching {
        val storage = appContext.getSystemService(Context.STORAGE_SERVICE) as StorageManager
        val uuid: UUID = storage.getUuidForPath(appContext.filesDir)
        storage.getAllocatableBytes(uuid)
    }.getOrElse {
        // getAllocatableBytes includes space the system could clear; usableSpace is the pessimistic
        // fallback, which is the right direction for a fallback.
        runCatching { appContext.filesDir.usableSpace }.getOrDefault(0L)
    }

    private fun thermalStatus(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { powerManager.currentThermalStatus }.getOrDefault(0)
        } else {
            0
        }

    /**
     * 1.0 means the device is at severe throttling. The API needs an OEM HAL, tracks slow sensors,
     * and returns NaN when polled faster than about once a second — so a missing value is reported
     * as null and contributes nothing, rather than being defaulted to "bad".
     */
    private fun thermalHeadroom(): Float? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val value = runCatching { powerManager.getThermalHeadroom(0) }.getOrNull() ?: return null
        return if (value.isNaN() || value < 0f) null else value
    }

    private fun powerSaveMode(): Boolean =
        runCatching { powerManager.isPowerSaveMode }.getOrDefault(false)

    /** API 28+. A restricted app is the user's choice and changes what background work may run. */
    private fun backgroundRestricted(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { activityManager.isBackgroundRestricted }.getOrDefault(false)
        } else {
            false
        }

    /**
     * API 28+. Reading the calling app's own bucket needs no permission; if a vendor build refuses
     * anyway the value is "unknown", which scores 0 rather than "bad".
     */
    private fun standbyBucket(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching {
                (appContext.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager).appStandbyBucket
            }.getOrDefault(DeviceProfile.STANDBY_BUCKET_UNKNOWN)
        } else {
            DeviceProfile.STANDBY_BUCKET_UNKNOWN
        }

    private fun batteryStatus(): Pair<Boolean, Int> = runCatching {
        val intent = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val plugged = (intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val percent = if (level >= 0 && scale > 0) level * 100 / scale else 100
        plugged to percent
    }.getOrDefault(false to 100)

    private companion object {
        const val CORE_SAMPLES = 3
        const val CORE_SAMPLE_INTERVAL_MS = 60L
        const val OVERHEAD_MARGIN_BYTES = 96L * DeviceProfile.MIB
    }
}
