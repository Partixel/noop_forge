package com.noop.ui

import com.noop.notif.NotifPrefs

import com.noop.core.CoreHevyImport
import com.noop.core.CoreSourceRefresh
import kotlinx.coroutines.async
import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.noop.NoopApplication
import com.noop.alarm.SmartAlarmScheduler
import com.noop.alarm.SmartAlarmStore
import com.noop.alarm.SystemAlarmFollower
import com.noop.core.CoreAlarm
import com.noop.alarm.WindDownScheduler
import com.noop.alarm.WindDownStore
import com.noop.analytics.AnalyticsEngine
import com.noop.analytics.Baselines
import com.noop.analytics.ChargeBaselines
import com.noop.analytics.IllnessSignalEngine
import com.noop.analytics.DayCycleIntelligenceIntegration
import com.noop.analytics.CircadianEngine
import com.noop.analytics.V5HealthSignals
import com.noop.analytics.RestScorer
import com.noop.analytics.RouteMath
import com.noop.analytics.SleepMark
import com.noop.analytics.SleepMarkType
import com.noop.analytics.Sport
import com.noop.analytics.StrainScorer
import com.noop.analytics.UserProfile
import com.noop.analytics.WorkoutSport
import com.noop.ble.HrBroadcaster
import com.noop.ble.LiveState
import com.noop.ble.PuffinExperiment
import com.noop.ble.WhoopConnectionService
import com.noop.ble.WhoopModel
import androidx.health.connect.client.HealthConnectClient
import com.noop.data.DailyMetric
import com.noop.data.CycleTrackingStore
import com.noop.data.HrSample
import com.noop.data.WhoopRepository
import com.noop.data.WorkoutRow
import com.noop.ingest.HealthConnectImporter
import com.noop.ble.WhoopBleClient
import com.noop.ingest.HealthConnectWriter
import com.noop.notif.IllnessAlertNotifier
import com.noop.notif.ScheduledReportNotifier
import com.noop.notif.StrainTargetNotifier
import com.noop.notif.scorePctOrNull
import com.noop.protocol.CommandNumber
import com.noop.widget.WidgetSnapshot
import com.noop.widget.WidgetSnapshotStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.TimeZone
import kotlin.math.roundToInt

/**
 * The single app-wide view model. Holds the BLE client and the Room-backed
 * repository, re-publishes the BLE [LiveState], maintains a spike-filtered/smoothed
 * BPM for the big read-outs, and runs the on-device illness watch over cached
 * daily metrics. Mirrors the macOS AppModel responsibilities (LiveState bridge,
 * `bpm` smoothing, health-alert string) without any networking.
 */
/** Last Health Connect writeback outcome for the Data Sources UI (#660). [code] is a PII-safe
 *  category (see [NoopPrefs.HC_WB_OK] etc.); "" = never attempted. */
data class HcWritebackStatus(val code: String, val atMs: Long, val written: Int)

/**
 * The pure half of the body-clock binning (#852): hourly HR buckets + a timezone offset -> a per-hour
 * activity profile and the number of distinct local days it spans.
 *
 * Separated from the store read so it is unit-testable with no Context, no ViewModel and no database.
 * Byte-for-byte mirror of the maths in Swift `AppModel.computeCircadianPhase`: the >= 24-bucket floor,
 * pooling by LOCAL hour-of-day, mean bpm per populated hour, and distinct local days as `daysObserved`.
 */
internal fun circadianBinsFrom(
    buckets: List<com.noop.data.HrBucket>,
    tzOffsetSeconds: Long,
): Pair<List<CircadianEngine.ActivityBin>, Int> {
    if (buckets.size < 24) return emptyList<CircadianEngine.ActivityBin>() to 0
    val sums = DoubleArray(24)
    val counts = IntArray(24)
    val days = HashSet<Long>()
    for (b in buckets) {
        val local = b.bucket + tzOffsetSeconds
        val hour = (((local % 86_400L) + 86_400L) % 86_400L / 3_600L).toInt()
        sums[hour] += b.avgBpm
        counts[hour] += 1
        days.add(local / 86_400L)
    }
    val bins = (0 until 24).mapNotNull { h ->
        if (counts[h] > 0) CircadianEngine.ActivityBin(h.toDouble(), sums[h] / counts[h]) else null
    }
    return bins to days.size
}

class AppViewModel(app: Application) : AndroidViewModel(app) {

    /** Process-wide context for prefs + the background-connection service. */
    private val appContext = app.applicationContext

    /** The process owns the store + BLE client (see [NoopApplication]) so the connection can outlive
     *  this Activity-scoped ViewModel and keep streaming under [WhoopConnectionService]. */
    private val noopApp = app as NoopApplication

    // Offline store — process-wide, shared with the background service.
    private val repository: WhoopRepository = noopApp.repository

    // BLE client — process-owned; emits LiveState and persists decoded live + historical streams
    // into [repository] (same process-wide DB).
    val ble = noopApp.ble

    val repo: WhoopRepository get() = repository

    /** The registry's active strap id (the same id the read path resolves to). The getter stays source
     * compatible for existing call sites; reactive screens collect [activeStrapIdFlow]. */
    val activeStrapId: String get() = noopApp.sourceCoordinator.activeDeviceId.value ?: noopApp.activeDeviceId
    val activeStrapIdFlow: StateFlow<String?> get() = noopApp.sourceCoordinator.activeDeviceId

    // MARK: - Devices screen (multi-source Phase 1B)
    //
    // The Devices screen is a thin UI over the process-wide [DeviceRegistry]. Every mutation goes
    // through a registry op here, and (for setActive) the [SourceCoordinator] is told the active device
    // changed so it can swap the live BLE source — mirroring the macOS DevicesView, which observes the
    // registry's @Published active id directly. The registry's reads are one-shot suspend (not a Flow),
    // so the screen reloads the list after each op via [pairedDevices].

    /** The process-wide device registry — the single source of paired devices + the active one. */
    val deviceRegistry: com.noop.data.DeviceRegistry get() = noopApp.deviceRegistry

    /** All paired devices (oldest first), read fresh. The screen re-reads after every mutation. */
    suspend fun pairedDevices(): List<com.noop.data.PairedDeviceRow> = noopApp.deviceRegistry.all()


    /** Add (or update) a paired device. */
    suspend fun addPairedDevice(row: com.noop.data.PairedDeviceRow) = noopApp.deviceRegistry.add(row)

    /** Make [id] the single active device, then tell the [SourceCoordinator] so it swaps the live source
     *  (a no-op for a single-WHOOP install). Mirrors macOS DevicesView's `registry.setActive`. */
    suspend fun setActiveDevice(id: String) {
        noopApp.deviceRegistry.setActive(id)
        // Publish only after BOTH authoritative mutations succeed. A registry/coordinator failure leaves
        // observers on the last fully-applied id instead of advertising a half-switched source.
        if (noopApp.sourceCoordinator.reconcileActiveDevice(id)) {
            refreshActiveDeviceName()
        }
    }

    /** Setup ended with the watch chosen: register it and switch to it where the core allows. */
    fun chooseWatchFromSetup() {
        viewModelScope.launch {
            val active = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.noop.core.CoreHealthPlatform.chooseInSetup()
            }
            if (active) setActiveDevice(com.noop.core.CoreHealthPlatform.DEVICE_ID)
        }
    }

    /**
     * One WHOOP entry (fork): pair a WHOOP from the Forge page or the classic wizard. [replaces] true asks
     * the core to let this strap take over the one WHOOP entry; it answers false when there is none to
     * take over (a forgotten entry), and then the strap gets its own row, as a second person's strap
     * always does. Pairing outlives the page: the page closes as soon as the strap is picked.
     */
    fun registerWhoopInBackground(device: com.noop.data.PairedDeviceRow, replaces: Boolean,
                                  makeActive: Boolean) {
        viewModelScope.launch {
            val took = replaces && takeOverWhoopEntry(
                peripheralId = device.peripheralId ?: "", model = device.model,
                nickname = device.nickname, makeActive = makeActive,
            )
            if (took) {
                ble.externalLog("One WHOOP: the paired strap now backs the WHOOP entry")
            } else {
                registerDevice(device, makeActive)
            }
        }
    }

    /**
     * The strap log for the share sheet, with its progress. On the view model's scope, not a screen's: a screen
     * that recomposed away cancelled the share (testers saw "The coroutine scope left the composition").
     */
    val strapLog = LogBuilder(viewModelScope)

    fun shareStrapLog(context: android.content.Context) = strapLog.shareLog(context) { ble.exportLogText() }

    /** The active band's display name (nickname, else collapsed brand+model), surfaced on the Live screen
     *  (MW-6). Null until the first registry read resolves; falls back to "WHOOP" in the UI when null. */
    private val _activeDeviceName = MutableStateFlow<String?>(null)
    val activeDeviceName: StateFlow<String?> = _activeDeviceName.asStateFlow()

    /** Whether the ACTIVE registry device is a WHOOP (#2075). Published beside the name and refreshed in
     *  the SAME registry read, so the console can never name one device while reading another's state.
     *
     *  For the SCREENS, which need something to recompose on. The widget producers deliberately read
     *  `WhoopBleClient.activeDeviceIsWhoop` instead: two of them write that one snapshot field, and a
     *  flow that lags the coordinator's flag would make the widget flicker between the two devices'
     *  charges. Both derive from `SourceIdentity.isWhoop` on the active row. */
    private val _activeIsWhoop = MutableStateFlow(true)
    val activeIsWhoop: StateFlow<Boolean> = _activeIsWhoop.asStateFlow()

    /** Whether the ACTIVE registry device is an Oura ring (#2305) — the Live console's ring-only row.
     *  Same registry read as [activeIsWhoop], so the two verdicts can never disagree; the opposite default
     *  (false), because a ring affordance for an unresolvable device would reconnect nothing. */
    private val _activeIsOura = MutableStateFlow(false)
    val activeIsOura: StateFlow<Boolean> = _activeIsOura.asStateFlow()

    /** The active Oura ring's own charge, for the Live Console (#2075). Mirrors [ouraWearState]. */
    val ouraBatteryPct: StateFlow<Int?> get() = noopApp.sourceCoordinator.ouraBatteryPct

    /** The active ring's link phase, for the Live Console's ring status line + reconnect (#2305). */
    val ouraLinkPhase: StateFlow<com.noop.ble.OuraLiveSource.LinkPhase>
        get() = noopApp.sourceCoordinator.ouraLinkPhase

    /** Reconnect the active ring on the user's request from the Live console (#2305). Routed through the
     *  coordinator so it can only ever reach the ring that is the live source. */
    fun reconnectOuraRing() = noopApp.sourceCoordinator.reconnectActiveRing()

    /** WHOOP-style day streak (#569): consecutive local days that carry a Charge score, computed on
     *  device from the merged daily metrics. A day "qualifies" when its [com.noop.data.DailyMetric] has a
     *  non-null `recovery`. Pure math lives in [com.noop.analytics.StreakCalculator] (Swift/Kotlin twin). */
    val streaks: StateFlow<com.noop.analytics.StreakCalculator.Streaks> =
        repository.daysMergedFlow(noopApp.activeDeviceId)
            .map { days ->
                val nowSec = System.currentTimeMillis() / 1000L
                val tz = java.util.TimeZone.getDefault().getOffset(nowSec * 1000L) / 1000L
                val today = com.noop.analytics.AnalyticsEngine.dayString(nowSec, tz)
                com.noop.analytics.StreakCalculator.streaks(
                    dayKeys = days.map { it.day },
                    qualified = days.map { it.recovery != null },
                    today = today,
                )
            }
            .stateIn(
                viewModelScope,
                kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5_000L),
                com.noop.analytics.StreakCalculator.Streaks(0, 0),
            )

    /** #1410: record an `APP_VERSION_CHANGED` event on the first launch after an update. `"noop-app"` is a
     *  synthetic, non-strap deviceId sentinel (strap ids are BLE UUIDs, so it can't collide). */
    private suspend fun recordAppVersionChange() {
        val prefs = appContext.getSharedPreferences("noop_provenance", android.content.Context.MODE_PRIVATE)
        val current = com.noop.BuildConfig.VERSION_NAME
        val last = prefs.getString("lastSeenVersion", null)
        if (com.noop.data.AppVersionEvent.shouldRecord(last, current)) {
            // A real transition: advance the pointer only once the event is durably recorded, so a failed
            // insert (or a not-yet-ready store) retries next launch instead of silently dropping the change.
            val recorded = runCatching {
                repository.recordEvent(
                    deviceId = "noop-app",
                    ts = System.currentTimeMillis() / 1000,
                    kind = com.noop.data.AppVersionEvent.KIND,
                    payloadJSON = com.noop.data.AppVersionEvent.payloadJson(
                        from = last!!, to = current, schemaVersion = com.noop.data.WhoopDatabase.SCHEMA_VERSION,
                    ),
                )
            }.isSuccess
            if (recorded) prefs.edit().putString("lastSeenVersion", current).apply()
        } else {
            // First launch (last == null) or unchanged: nothing to record, just anchor the pointer.
            prefs.edit().putString("lastSeenVersion", current).apply()
        }
    }

    /** Re-read the active device row and republish its display name. Called at launch + after a setActive. */
    fun refreshActiveDeviceName() {
        viewModelScope.launch {
            val all = runCatching { noopApp.deviceRegistry.all() }.getOrDefault(emptyList())
            val active = all.firstOrNull { it.status == com.noop.data.DeviceStatus.active.name }
            _activeDeviceName.value = active?.let { displayName(it) }
            // Same read, same row: the name and the "is it a WHOOP" verdict cannot disagree (#2075).
            _activeIsWhoop.value = LiveConsoleReadout.activeIsWhoop(all, active?.id)
            _activeIsOura.value = LiveConsoleReadout.activeIsOura(all, active?.id)   // #2305
        }
    }

    /** Archive (remove) a device — keeps its row + samples (invariant I4). H3 (#520): when the removed
     *  device is a WHOOP, also RELEASE the BLE link so the band can enter pairing mode — archiving the
     *  registry row alone left NOOP re-grabbing it (the 3s reconnect timer + the persisted pin still
     *  pointed at it), so it stayed connected and couldn't show its blue pairing LEDs. iOS already does
     *  this in forgetDevice; this brings Android to parity. A non-WHOOP source (FTMS/HR strap) is owned by
     *  the SourceCoordinator, not the WHOOP client, so it isn't touched here. */
    suspend fun archivePairedDevice(id: String) {
        val devices = runCatching { noopApp.deviceRegistry.all() }.getOrDefault(emptyList())
        noopApp.deviceRegistry.archive(id)
        if (com.noop.ble.SourceCoordinator.isWhoop(id, devices)) ble.releaseStrap()
        // Forgetting the active device leaves the published name naming a row that is gone.
        refreshActiveDeviceName()
    }

    /** Rename a device (blank clears the nickname → falls back to brand+model). */
    suspend fun renamePairedDevice(id: String, nickname: String?) =
        noopApp.deviceRegistry.rename(id, nickname)

    /** Permanently delete all of a device's recorded data (its registry row is kept). */
    suspend fun deletePairedDeviceData(id: String) {
        if (com.noop.testcentre.ImuSessionFileStore(getApplication()).deleteDevice(id))
            runCatching { noopApp.deviceRegistry.deleteDeviceData(id) }
    }

    /** Permanently forget a device: wipe all its recorded data AND remove its registry entry, so a
     *  duplicate/stale strap disappears from the list entirely (an archived row could otherwise only be
     *  re-activated or data-wiped, never purged — #1193). Twin of Swift `DeviceRegistry.forget`. */
    suspend fun forgetPairedDevice(id: String) {
        if (com.noop.testcentre.ImuSessionFileStore(getApplication()).deleteDevice(id))
            runCatching { noopApp.deviceRegistry.forget(id) }
    }

    /**
     * A DISCOVERY-ONLY [StandardHrSource] for the Add-a-strap wizard. It runs its OWN scan and never
     * connects or persists here — the [SourceCoordinator] owns connection once a strap becomes active.
     * Both closures are no-ops; the wizard only reads its `discovered` / `scanning` StateFlows. Mirrors
     * the macOS AddDeviceSheet's throwaway StandardHRSource(persist: { _ in }).
     */
    fun makeStrapScanner(): com.noop.ble.StandardHrSource =
        com.noop.ble.StandardHrSource(
            context = appContext,
            deviceId = "scan-preview",
            liveSink = { _, _ -> },
            // Discovery-only scanner: nothing is persisted, so the outcome callback never fires.
            persist = { _, _, _ -> },
            // Route the throwaway scanner's diagnostics into the SAME exported strap log the active path
            // uses (issue #421 parity), so a tester's wizard scan is captured. The source self-prefixes
            // "HR-strap: "; [externalLog] redacts addresses. Privacy-safe: statuses / counts only.
            log = { ble.externalLog(it) },
        )

    /**
     * A DISCOVERY-ONLY [com.noop.ble.FtmsSource] for the Add-gym-equipment wizard. Runs its OWN scan and
     * never connects here — the [SourceCoordinator] owns connection once an FTMS machine becomes active.
     * The sinks are no-ops; the wizard only reads its `discovered` / `scanning` StateFlows. Mirrors the
     * macOS AddDeviceWizard's throwaway FTMSSource(feedsLive: false).
     */
    fun makeFtmsScanner(): com.noop.ble.FtmsSource =
        com.noop.ble.FtmsSource(
            context = appContext,
            liveSink = { },
            // Wizard scan diagnostics → the SAME exported strap log the active path uses (issue #421).
            // The source self-prefixes "FTMS: "; [externalLog] redacts addresses. Statuses / counts only.
            log = { ble.externalLog(it) },
        )

    /**
     * A DISCOVERY-ONLY EXPERIMENTAL [com.noop.ble.HuamiHrSource] for the Add-Amazfit/Mi-Band wizard. Runs
     * its OWN scan and never connects/persists here — the [SourceCoordinator] owns connection once a Huami
     * device becomes active. The sinks are no-ops; the wizard only reads its `discovered` / `scanning`
     * StateFlows. Mirrors the macOS AddDeviceWizard's throwaway HuamiHRSource(feedsLive: false).
     */
    fun makeHuamiScanner(): com.noop.ble.HuamiHrSource =
        com.noop.ble.HuamiHrSource(
            context = appContext,
            deviceId = "scan-preview",
            liveSink = { },
            // Wizard scan diagnostics → the SAME exported strap log the active path uses (issue #421).
            // The source self-prefixes "Huami: "; [externalLog] redacts addresses. Statuses / counts only.
            log = { ble.externalLog(it) },
        )

    /**
     * A DISCOVERY-ONLY EXPERIMENTAL [com.noop.ble.OuraLiveSource] for the Add-Oura wizard. Runs its OWN
     * scan (it owns its OWN scanner + GATT, never the WHOOP client) and never persists or feeds live state
     * here - the [SourceCoordinator] owns connection once the ring becomes active. The live sink / persist
     * are no-ops and the auth key is null (discovery has no need to authenticate), so the scanner only ever
     * surfaces nearby rings via its `discovered` / `scanning` StateFlows. Mirrors the macOS
     * AddDeviceWizard's discovery-only OuraLiveSource (deviceId "scan-preview", no-op persist).
     *
     * A concrete [com.noop.oura.OuraRingGen] is required by the constructor; gen3 (the verified-corpus
     * default) is fine for discovery since the wizard's pick step confirms the real generation from the
     * model the user selects. The MTU clamp / command set never run during a scan-only session.
     */
    fun makeOuraScanner(): com.noop.ble.OuraLiveSource =
        com.noop.ble.OuraLiveSource(
            context = appContext,
            deviceId = "scan-preview",
            ringGen = com.noop.oura.OuraRingGen.GEN3,
            liveSink = { _, _ -> },
            authKey = { null },
            persist = { _, _ -> },
            // Route the scanner's diagnostics into the SAME exported strap log the active path uses
            // (issue #421 parity), so a tester's Oura wizard scan is captured. The source self-prefixes
            // "Oura: "; [externalLog] redacts addresses. Statuses / service UUIDs / counts only, never a
            // device address.
            log = { ble.externalLog(it) },
        )

    // MARK: - Add-a-device wizard (multi-WHOOP, MW-4) — thin pass-throughs to the BLE client.

    /** WHOOP straps surfaced by the wizard's present-scan ([presentWhoopScan]), WITHOUT auto-connecting.
     *  The wizard observes this directly so its pick list updates as straps appear. */
    val discoveredWhoops: StateFlow<List<com.noop.ble.WhoopBleClient.DiscoveredWhoop>> = ble.discoveredWhoops

    /** The active Oura ring's live adopt outcome, mirrored from the [com.noop.ble.SourceCoordinator]. The
     *  Add-Oura wizard observes this to leave its Adopting step: streaming -> success/close, failed -> the
     *  honest Failed step. Idle whenever no Oura source is live. Mirrors Swift `AppModel.ouraAdoptPhase`. */
    val ouraAdoptPhase: StateFlow<com.noop.ble.OuraLiveSource.AdoptPhase> =
        noopApp.sourceCoordinator.ouraAdoptPhase

    /** The active Oura ring's honest needs-pairing message (null when none), mirrored from the
     *  [com.noop.ble.SourceCoordinator]. The wizard treats a non-null value during Adopting as an honest
     *  failure too. Mirrors Swift `AppModel.ouraNeedsPairing`. */
    val ouraNeedsPairing: StateFlow<String?> = noopApp.sourceCoordinator.ouraNeedsPairing

    /** The active Oura ring's live wear/charge state (worn / charging / off), or null when no Oura source
     *  is live. The Live screen prefers this for its On-wrist / Off-wrist read (#628). Mirrors iOS
     *  `LiveState.ouraWearState`. */
    val ouraWearState: StateFlow<com.noop.oura.OuraWearState?> =
        noopApp.sourceCoordinator.ouraWearState

    /** #656: a journal day-offset (daysBack; -1 = Tomorrow) the Today journal widget asks the journal
     *  (Insights) to open at, so tapping a SPECIFIC day's bar lands on THAT day instead of always today.
     *  InsightsScreen consumes it on open and clears it via [requestJournalDay]`(null)`. */
    private val _pendingJournalDayOffset = kotlinx.coroutines.flow.MutableStateFlow<Long?>(null)
    val pendingJournalDayOffset: StateFlow<Long?> = _pendingJournalDayOffset
    fun requestJournalDay(offset: Long?) { _pendingJournalDayOffset.value = offset }

    /**
     * Point the WHOOP scan at a specific family, then present nearby straps WITHOUT auto-connecting (the
     * Add-a-device wizard's WHOOP path). [WhoopBleClient.prepareForPresentScan] KEEPS a live same-model
     * connection (#74, the Android half of the v5.2.3 iOS fix: the old unconditional
     * prepareForModelSwitch dropped a live strap mid-session, left it disconnected for good if the wizard
     * was dismissed without picking, and on a 5/MG risked the insufficient-auth re-bond refusal loop) and
     * only idles the engine on a genuine family switch. [WhoopBleClient.scanForWhoops] then takes over
     * the LE scanner in present-mode (accumulate, don't connect) without disturbing the kept link.
     * Mirrors the macOS AppModel.presentWhoopScan + BLEManager.prepareForPresentScan. The persisted
     * family selection is updated too so a later real connect to the chosen strap targets the right
     * family.
     */
    fun presentWhoopScan(model: WhoopModel) {
        _selectedModel.value = model
        ble.prepareForPresentScan(model)
        ble.scanForWhoops(model)
    }

    /** End the WHOOP present-scan (idempotent). Call on leaving the wizard's pick step / on dismiss. */
    fun stopWhoopScan() = ble.stopWhoopScan()

    /**
     * Register a paired device and (optionally) make it the active one — the Add-a-device wizard's single
     * write path. [addPairedDevice] upserts the row; when [makeActive] is true [setActiveDevice] promotes
     * it (which also tells the [SourceCoordinator] the active device changed, so it pins the WHOOP /
     * starts the strap source). Mirrors the macOS AppModel.registerDevice.
     */
    suspend fun registerDevice(device: com.noop.data.PairedDeviceRow, makeActive: Boolean) {
        addPairedDevice(device)
        if (makeActive) setActiveDevice(device.id)
    }

    /**
     * One WHOOP entry (fork): a paired WHOOP that REPLACES the previous strap takes over the one WHOOP
     * entry instead of becoming a second card, so replacing a strap never splits the list or the history.
     * The rule is the core's (`WhoopRowFold.takeOver`, the same the Apple wizard calls); here only the
     * live link follows. False when there is no WHOOP entry to take over (it was forgotten), and the
     * caller registers the strap's own row as before.
     *
     * Extra WHOOP entries are NOT merged here: merging moves data for good, so it only runs from the
     * Devices offer, after a typed confirmation and a backup.
     */
    suspend fun takeOverWhoopEntry(peripheralId: String, model: String, nickname: String?,
                                   makeActive: Boolean): Boolean {
        val outcome = withContext(Dispatchers.IO) {
            com.noop.core.CoreDeviceData.takeOver(peripheralId, model, nickname, makeActive)
        }
        if (outcome == null || !outcome.took) return false
        // Same id, another strap: no active-device change fires, so the link is re-pointed by hand.
        // Otherwise the core promoted the row and the coordinator just follows that change.
        if (outcome.retarget) {
            noopApp.sourceCoordinator.retargetActiveWhoop()
        } else if (makeActive) {
            noopApp.sourceCoordinator.reconcileActiveDevice(WhoopBleClient.DEFAULT_DEVICE_ID)
        }
        // Both branches, not one: a takeover always changes which strap the active row names, and the
        // re-target branch is the ordinary case (the WHOOP entry was already active). Refreshing only in
        // the other branch left the published name on its old value for the rest of the process, and the
        // screens that read it then said "connect a wearable" while the strap was streaming.
        refreshActiveDeviceName()
        return true
    }

    /**
     * More than one WHOOP answered a scan this install names no strap for, so nothing connected and the
     * wearer picks (`StrapClaim`). Null whenever there is nothing to ask, which is every ordinary scan.
     */
    val strapChoice: StateFlow<com.noop.ble.WhoopBleClient.StrapQuestion?> = ble.strapChoice

    /**
     * Pair the strap the wearer picked out of that question. It takes over the one WHOOP entry, exactly
     * as a strap picked in the Add-a-device wizard does, so the entry names this strap from now on and
     * the scan stops asking. The core falls back to a row of its own when there is no entry to take over.
     */
    fun pickStrap(model: WhoopModel, strap: com.noop.ble.WhoopBleClient.DiscoveredWhoop) {
        ble.clearStrapChoice()
        // The row is built by the one builder the pairing screens use (`forgeWhoopRow`), not by hand: a
        // second copy of "what a WHOOP row looks like" drifts from the first, and this one already had a
        // blank advertised name reaching the nickname instead of falling back to brand and model.
        registerWhoopInBackground(
            com.noop.ui.forge.forgeWhoopRow(strap, model, System.currentTimeMillis() / 1000),
            replaces = true, makeActive = true,
        )
    }

    /** Put the question away without naming a strap. Nothing connects until one is named: falling back
     *  to the loudest strap is the behaviour the question exists to end. */
    fun dismissStrapChoice() { ble.clearStrapChoice() }

    /** One WHOOP entry: whether the Devices screen offers to merge extra WHOOP entries, and which strap
     *  would stay connected. Read from the core, which decides it for both platforms. */
    suspend fun whoopMergeOffer(): com.noop.core.CoreDeviceData.MergeOffer? = withContext(Dispatchers.IO) {
        com.noop.core.CoreDeviceData.mergeOffer()
    }

    /** One WHOOP entry: how far a running merge has got. Lives on the application, so leaving the Devices
     *  screen does not stop it. */
    val whoopMerge: StateFlow<WhoopMergeRunner.State> get() = noopApp.whoopMerge.state

    /** The name of the safety copy the next merge writes, so a picked destination carries the same one. */
    fun whoopMergeBackupName(): String = noopApp.whoopMerge.backupName()

    /** Start the merge. [backup] writes the full `.noopbak` first; nothing moves if it fails. */
    fun startWhoopMerge(backup: WhoopMergeRunner.Backup) = noopApp.whoopMerge.start(backup)

    /**
     * Store the 16-byte Oura application install key for a ring (keyed by its registry device id) in the
     * encrypted, Keystore-backed [com.noop.ble.OuraInstallKeyStore]. The Add-Oura wizard's Advanced path
     * calls this with the user-supplied key so the live [com.noop.ble.OuraLiveSource]'s authKey closure can
     * read it on the next connect. The key is unsigned bytes 0..255; a wrong-length key is rejected by the
     * store. Mirrors the macOS OuraKeyStore.save. The key is never logged.
     */
    fun saveOuraInstallKey(deviceId: String, key: IntArray): Boolean =
        com.noop.ble.OuraInstallKeyStore.save(appContext, deviceId, key)

    /**
     * Arm (or clear) the one-shot adopt-intent for an Oura ring (keyed by its registry device id). The
     * Add-Oura wizard's DESTRUCTIVE factory-reset-and-adopt path calls this with true AFTER its
     * irreversible-consent gate and second destructive confirm, BEFORE registering the ring active, so the
     * [com.noop.ble.SourceCoordinator] consumes it when it builds the live source and permits the dangerous
     * post-factory-reset key install for that one session (OURA_PROTOCOL.md s3.2). The Advanced-key path
     * NEVER calls this (it authenticates with the user's own key and must not reset the ring). One-shot:
     * the source consumes it on the next connect.
     */
    fun armOuraAdopt(deviceId: String) =
        com.noop.ble.OuraInstallKeyStore.setPendingAdopt(appContext, deviceId, true)

    // Body profile (age/sex/weight/height + HR-max override) — the same SharedPreferences
    // store the Settings screen edits. Feeds the on-device scorer's HRmax/zones/calories.
    private val profileStore = ProfileStore.from(app.applicationContext)

    /** The active strap source id (raw streams + imported history live under this). Resolved once at
     *  startup from the device registry (see [NoopApplication.activeDeviceId]); falls back to the
     *  legacy "my-whoop", so behaviour is unchanged today. Public (not private) so the Today screen's
     *  workout union can follow a re-paired strap's fresh "whoop-<id>" instead of stranding its
     *  recordings under a read pinned to the literal "my-whoop" (#814 twin of the Workouts screen). */
    val deviceId = noopApp.activeDeviceId

    /** Last (bins, daysObserved) computed on the collector pass. Reused by the cycle-tracking
     *  re-evaluates below so they need no store read of their own — without this, flipping the
     *  cycle-tracking toggle would blank the body clock until the next collector tick.
     *
     *  Those sites now go through [freshCircadianBins], which reads the store ONLY when this cache is
     *  empty, and they sit inside `viewModelScope.launch`. On `Dispatchers.Main.immediate` a body that
     *  never suspends runs inline, so the populated-cache path is as immediate as the plain call it
     *  replaced; only the empty-cache case actually defers. (This comment previously said the
     *  re-evaluate was SYNCHRONOUS and had no coroutine — true before that change, not after.)
     *
     *  Not volatile and not synchronised, deliberately: the write resumes on `viewModelScope`
     *  (Dispatchers.Main.immediate) and the read is a UI-thread settings callback, so both touch it on
     *  the main thread. The Swift twin gets the same guarantee from `@MainActor` on AppModel. */
    private var lastCircadianBins: Pair<List<CircadianEngine.ActivityBin>, Int> =
        emptyList<CircadianEngine.ActivityBin>() to 0

    /**
     * The circadian bins, re-read first if the cache is empty.
     *
     * Only the main collect path refreshed [lastCircadianBins]; the cycle-tracking paths reused whatever
     * was cached, which starts as `emptyList() to 0` and returns to empty whenever a store read fails
     * (`circadianActivityBins` swallows that to an empty list). Either way a cycle re-evaluation would
     * then hand `V5HealthSignals` no bins, drop below its six-bin floor, and null out `bodyClock` — the
     * Health card disappearing on a device whose data is fine, which is exactly the symptom that started
     * this. Refreshing only when EMPTY keeps the cheap path cheap: a populated cache is left alone and
     * the collector stays the thing that keeps it current.
     */
    private suspend fun freshCircadianBins(): Pair<List<CircadianEngine.ActivityBin>, Int> {
        if (lastCircadianBins.first.isEmpty()) lastCircadianBins = circadianActivityBins()
        return lastCircadianBins
    }

    /**
     * Per-hour activity profile for the body clock (#852), from the last ~14 days of hourly HR buckets.
     * HR amplitude is a usable rest/activity rhythm proxy when raw motion is not to hand.
     *
     * Byte-for-byte mirror of Swift `AppModel.computeCircadianPhase`: 3600 s buckets, the >= 24-bucket
     * floor, pooling by LOCAL hour-of-day, and `daysObserved` as the count of distinct local days. The
     * binning lives here rather than in `CircadianEngine` precisely because Swift keeps it in AppModel —
     * the engine stays an untouched byte-for-byte mirror on both platforms.
     *
     * Returns an empty list when there is too little to read; the caller treats that as "no estimate".
     */
    private suspend fun circadianActivityBins(): Pair<List<CircadianEngine.ActivityBin>, Int> {
        val nowMs = System.currentTimeMillis()
        val now = nowMs / 1000L
        val from = now - 14L * 86_400L
        // hrBucketsUnion, not hrBuckets: the Swift twin's `repo.hrBuckets(from:to:)` UNIONs the active
        // strap with the canonical "my-whoop" (#814 read spine). Reading one id here would give Android
        // strictly less data than Apple after a strap re-add — enough to miss the 24-bucket floor and
        // render no estimate where Swift renders one. Single-WHOOP install resolves to one id either way.
        val buckets = runCatching { repository.hrBucketsUnion(deviceId, from, now, 3_600L) }
            .getOrDefault(emptyList())
        val tz = TimeZone.getDefault().getOffset(nowMs) / 1000L
        return circadianBinsFrom(buckets, tz)
    }

    /** Live connection + biometric snapshot, surfaced straight from the BLE client. */
    val live: StateFlow<LiveState> = ble.state
    /** Low-frequency projection for history consumers that need to refresh after an offload without
     *  collecting the full live state (which republishes every heart-rate packet). */
    val lastHistorySyncAt: StateFlow<Long?> = live
        .map { it.lastSyncAt }
        .stateIn(viewModelScope, SharingStarted.Eagerly, live.value.lastSyncAt)

    /**
     * Which strap the user is pairing — drives the scan filter in [connect].
     *
     * Seeded from the family service discovery actually recorded, which `WhoopBleClient.persistSelectedModel`
     * writes for BOTH branches at the moment the WHOOP4 or WHOOP5 service is found on the link. It used
     * to start at a hardcoded WHOOP4 and never consult that value, so an install whose only strap is a
     * 5/MG began every process believing it had a 4.0.
     *
     * That is not a label. This flows into `ble.connect(...)`, which starts a SERVICE-FILTERED scan, so
     * a wrong family makes every scan-based reconnect look for the wrong service and wait
     * `SCAN_FALLBACK_DELAY_MS`, eight seconds, before rotating, with the strap sitting right there.
     */
    private val _selectedModel = MutableStateFlow(
        resolveSelectedModel(noopApp.persistedWhoopModelOrNull(), NoopPrefs.lastDevice(appContext)?.second),
    )
    val selectedModel: StateFlow<WhoopModel> = _selectedModel.asStateFlow()
    fun setSelectedModel(model: WhoopModel) {
        if (model == _selectedModel.value) return
        _selectedModel.value = model
        // Switching straps: forget the saved one so launch auto-reconnect (#67) doesn't target the old strap.
        NoopPrefs.clearLastDevice(appContext)
        // Drop the previous strap's sticky bond/connection so the next scan targets the new family's
        // service and bonds it fresh (lets a user move between a WHOOP 4 and a 5/MG).
        ble.prepareForModelSwitch()
    }

    // MARK: - Smoothed BPM (median over a short window, mirrors AppModel.bpm)

    private val hrWindow = ArrayDeque<Int>()
    private val hrWindowSize = 5
    private val _bpm = MutableStateFlow<Int?>(null)
    /** Spike-filtered, smoothed heart rate for the hero number. Null until data arrives. */
    val bpm: StateFlow<Int?> = _bpm.asStateFlow()

    // MARK: - Illness watch banner

    private val _healthAlert = MutableStateFlow<String?>(null)
    /** Non-null when the illness watch flags an early-warning pattern. Drives the banner. */
    val healthAlert: StateFlow<String?> = _healthAlert.asStateFlow()

    // Declared BEFORE the init block on purpose: the recentDays collector launched from init
    // runs synchronously on Main.immediate and reads this on its very first (cached) emission —
    // a declaration after init would still be null there (JVM initializes fields in declaration
    // order) and crash the constructor. Opt-OUT, default ON (Android has always run the watch);
    // port of macOS behavior.illnessWatch, which is opt-in.
    private val _illnessWatchEnabled = MutableStateFlow(NoopPrefs.illnessWatch(appContext))
    /** Whether the illness early-warning runs (banner + notification). */
    val illnessWatchEnabled: StateFlow<Boolean> = _illnessWatchEnabled.asStateFlow()

    // Cycle awareness (v5 skin-temp suite) — OPT-IN, default OFF (manual-first). Declared BEFORE init for
    // the same reason as _illnessWatchEnabled: the recentDays collector reads it on its synchronous first
    // (cached) emission. Gates whether CycleTypes actually classifies in the v5 analytics pass.
    private val _cycleAwarenessHidden = MutableStateFlow(NoopPrefs.cycleAwarenessHidden(appContext))
    /** #hide-cycle: the user's "not for me" opt-out (never age-based). Twin of iOS AppModel.cycleAwarenessHidden. */
    val cycleAwarenessHidden: StateFlow<Boolean> = _cycleAwarenessHidden.asStateFlow()

    private val _cycleTrackingEnabled = MutableStateFlow(NoopPrefs.cycleTracking(appContext))
    /** Whether cycle-phase awareness is enabled (reads a coarse phase from nightly skin temperature). */
    val cycleTrackingEnabled: StateFlow<Boolean> = _cycleTrackingEnabled.asStateFlow()

    /** User-entered period-start days under the isolated local `noop-cycle` source, oldest first. */
    private val _periodStarts = MutableStateFlow<List<String>>(emptyList())
    val periodStarts: StateFlow<List<String>> = _periodStarts.asStateFlow()

    // The v5 Health-hub skin-temp-suite engine snapshot (Cycle / Body clock / Illness heads-up), recomputed
    // from the cached merged days each analytics pass and published for HealthScreen's skin-temp section.
    // Declared BEFORE init for the same first-emission-ordering reason as the toggles above.
    private val _v5Signals = MutableStateFlow<V5HealthSignals.Snapshot?>(null)
    /** Published engine RESULTS for the Health hub's skin-temp suite (null until the first pass runs). */
    val v5Signals: StateFlow<V5HealthSignals.Snapshot?> = _v5Signals.asStateFlow()

    // Battery alerts (low ≤15% + charge-complete 100%). Opt-OUT, default ON; the actual firing
    // happens in BatteryAlertNotifier off the live-state stream — this flag just gates it (#368).
    private val _batteryAlertsEnabled = MutableStateFlow(NoopPrefs.batteryAlerts(appContext))
    /** Whether strap low/full battery notifications fire. */
    val batteryAlertsEnabled: StateFlow<Boolean> = _batteryAlertsEnabled.asStateFlow()

    // Predictive ~24h-runtime warning: a sub-gate under batteryAlerts (default ON), so the naggier
    // once-per-discharge-cycle alert can be silenced without losing the 15% safety net.
    private val _predictiveBatteryAlertsEnabled = MutableStateFlow(NoopPrefs.predictiveBatteryAlerts(appContext))
    /** Whether the predictive ~24h-runtime warning fires (in addition to batteryAlertsEnabled). */
    val predictiveBatteryAlertsEnabled: StateFlow<Boolean> = _predictiveBatteryAlertsEnabled.asStateFlow()

    // Declared BEFORE the init block for the SAME reason as _illnessWatchEnabled above: the bond
    // collector launched from init runs synchronously on Main.immediate and reads _smartAlarmEnabled on
    // its first (cached) emission. A declaration after init is null there and NPEs the constructor on a
    // cold start where the strap is already bonded — the #84 "crashes once, fine on the retry" race on
    // fast devices (S24+). Port of macOS BehaviorStore (Swift two-phase init makes this safe for free).
    private val _smartAlarmEnabled = MutableStateFlow(NoopPrefs.smartAlarmEnabled(appContext))
    val smartAlarmEnabled: StateFlow<Boolean> = _smartAlarmEnabled.asStateFlow()
    private val _smartAlarmMinutes = MutableStateFlow(NoopPrefs.smartAlarmMinutes(appContext))
    val smartAlarmMinutes: StateFlow<Int> = _smartAlarmMinutes.asStateFlow()
    // Enabled weekdays for the strap alarm (Calendar.DAY_OF_WEEK 1=Sun…7=Sat). Empty = every day.
    // Declared alongside the other _smartAlarm* fields (above init) for the same #84 reason. Mirrors
    // macOS BehaviorStore.smartAlarmWeekdays (#539).
    private val _smartAlarmWeekdays = MutableStateFlow(NoopPrefs.smartAlarmWeekdays(appContext))
    val smartAlarmWeekdays: StateFlow<Set<Int>> = _smartAlarmWeekdays.asStateFlow()
    // Per-weekday wake-time OVERRIDES (#554 reimpl): DAY_OF_WEEK → minute-of-day; a day with no entry uses
    // the default time. Declared above init for the same #84 reason. Empty = no overrides (pre-#554).
    private val _smartAlarmDayOverrides = MutableStateFlow(NoopPrefs.smartAlarmDayOverrides(appContext))
    val smartAlarmDayOverrides: StateFlow<Map<Int, Int>> = _smartAlarmDayOverrides.asStateFlow()
    // "Use the phone's alarm" (`PhoneAlarmFollow`): the strap alarm follows the phone's own next alarm instead of the
    // schedule above. Declared above init for the same #84 reason: the bond collector reconciles on its first emission.
    private val _smartAlarmFollowsPhone = MutableStateFlow(NoopPrefs.smartAlarmFollowsPhone(appContext))
    val smartAlarmFollowsPhone: StateFlow<Boolean> = _smartAlarmFollowsPhone.asStateFlow()
    /** Outlives [viewModelScope]: a dropped alarm write is reconciled through the process's Bluetooth client after the
     *  screens are gone, and a change made just before closing the app still reaches the strap. Declared above the init
     *  block, whose bond collector uses it at once. */
    private val strapAlarmScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    /** Numbers the requests of [reconcileStrapAlarm]. Main thread only. */
    private var strapAlarmRequests = 0
    /** The phone alarm the strap follows (epoch seconds), as `SystemAlarmFollower` last kept it; null when none. */
    private val _followedPhoneAlarmEpochSec = MutableStateFlow(NoopPrefs.followedPhoneAlarmEpochSec(appContext))
    val followedPhoneAlarmEpochSec: StateFlow<Long?> = _followedPhoneAlarmEpochSec.asStateFlow()

    // HR-zone haptic coaching (persisted; zone-based, mirrors macOS AppModel.coachZone). Buzzes when you
    // climb into the top zone (ease off) and — if the recovery buzz is on — when you drop back to Zone 1.
    // Declared ABOVE the init block (like _smartAlarmEnabled) because the init HR collector calls
    // coachZone() on its synchronous first (cached) emission; a declaration after init is null there and
    // would NPE the constructor on a fast device where the strap is already bonded (the #84 class).
    // Reimplemented from @cbarrado's PR #350.
    private val _zoneCoaching = MutableStateFlow(NoopPrefs.zoneCoaching(appContext))
    val zoneCoaching: StateFlow<Boolean> = _zoneCoaching.asStateFlow()
    private val _zoneCoachRecovery = MutableStateFlow(NoopPrefs.zoneCoachRecovery(appContext))
    /** Whether to also buzz on recovering to Zone 1 (the macOS default; some users want only the top-zone buzz). */
    val zoneCoachRecovery: StateFlow<Boolean> = _zoneCoachRecovery.asStateFlow()
    /** Carries the heart-rate ceiling engine's memory between samples ([coachZone]). */
    private val hrCeilingMonitor = HrCeilingMonitor(appContext)

    // Double-tap action (parity since 4.2.8) — persisted in SharedPreferences (NoopPrefs). Default NONE,
    // manual-first. The Automations screen edits this; the live double-tap dispatch (init collector below)
    // reads it. Port of macOS BehaviorStore.doubleTapAction + AppModel.runMacAction (the Apple-applicable
    // subset only — no lockScreen / runShortcut on Android).
    private val _doubleTapAction =
        MutableStateFlow(DoubleTapAction.fromRaw(NoopPrefs.of(appContext).getString(DOUBLE_TAP_ACTION_KEY, null)))
    /** What a strap double-tap triggers. */
    val doubleTapAction: StateFlow<DoubleTapAction> = _doubleTapAction.asStateFlow()

    /** Last strap [LiveState.lastEvent] the double-tap dispatch acted on, so a single physical tap fires
     *  exactly once: a DOUBLE_TAP event lingers in lastEvent (it's the most-recent event) and the
     *  collector re-runs on every LiveState emission, so we only dispatch on a FRESH transition into a
     *  DOUBLE_TAP event. Mirrors the iOS AppModel debounce (lastDoubleTapAt). Seeded with whatever event
     *  is already current so a ViewModel recreated right after a double-tap (e.g. a screen rotation, the
     *  process-owned BLE client keeps the old lastEvent) treats it as already-handled, not a fresh tap. */
    private var lastDispatchedEvent: String? = ble.state.value.lastEvent

    /** Fork: set by the strength session while it is open and Settings › Training lets the strap log a set. */
    @Volatile var strapDoubleTapOverride: (() -> Unit)? = null

    /** Fork: writes a strength-session line to the strap log, as iOS's `strapLog`. */
    fun strapLog(line: String) = ble.externalLog(line)

    // PHONE smart alarm (#207) — distinct from the strap-firmware buzz alarm above. The state lives in
    // its own [SmartAlarmStore]; the GUARANTEED wake is an exact OS alarm via [SmartAlarmScheduler],
    // independent of Bluetooth, sleep detection, or this process being alive. The overnight watcher
    // (WhoopConnectionService) may only move it EARLIER within the window.
    private val phoneAlarmStore = SmartAlarmStore.from(appContext)
    private val _phoneAlarmEnabled = MutableStateFlow(phoneAlarmStore.enabled)
    /** Whether the phone smart alarm is armed (a guaranteed OS alarm is scheduled). */
    val phoneAlarmEnabled: StateFlow<Boolean> = _phoneAlarmEnabled.asStateFlow()
    /** #1858: per-weekday wake-time overrides for the PHONE alarm — the strap alarm's #554 feature,
     *  which this screen has shown beside it since then. Empty = every enabled day uses the single time. */
    private val _phoneAlarmDayOverrides = MutableStateFlow(phoneAlarmStore.targetOverrides)
    val phoneAlarmDayOverrides: StateFlow<Map<Int, Int>> = _phoneAlarmDayOverrides.asStateFlow()

    private val _phoneAlarmTargetMinutes = MutableStateFlow(phoneAlarmStore.targetMinutes)
    /** Earliest acceptable wake time, minutes since midnight. */
    val phoneAlarmTargetMinutes: StateFlow<Int> = _phoneAlarmTargetMinutes.asStateFlow()
    private val _phoneAlarmWindowMinutes = MutableStateFlow(phoneAlarmStore.windowMinutes)
    /** How long after the target the guaranteed hard deadline sits. */
    val phoneAlarmWindowMinutes: StateFlow<Int> = _phoneAlarmWindowMinutes.asStateFlow()
    private val _phoneAlarmWeekdays = MutableStateFlow(phoneAlarmStore.weekdays)
    /** Days the phone alarm fires on (Calendar.DAY_OF_WEEK). EMPTY = every day — see
     *  [SmartAlarmStore.weekdays]; same encoding as the strap alarm's `smartAlarmWeekdays`. */
    val phoneAlarmWeekdays: StateFlow<Set<Int>> = _phoneAlarmWeekdays.asStateFlow()
    // "Buzz WHOOP 4" companion (#536): arm the strap's firmware alarm at the phone alarm's EARLIEST wake
    // time, so the strap buzzes first and the OS alarm fires at the hard deadline as backup. Declared here
    // with the phone-alarm flows (BEFORE init) so the init bond collector can read it. Default OFF.
    private val _buzzWhoop4Enabled = MutableStateFlow(NoopPrefs.buzzWhoop4WithAlarm(appContext))
    /** Whether the strap should also buzz at the phone smart alarm's earliest wake time (#536). */
    val buzzWhoop4Enabled: StateFlow<Boolean> = _buzzWhoop4Enabled.asStateFlow()

    // Wind-down nudge (#207) — cross-platform, NON-safety-critical. A gentle evening notification
    // derived from the user's earliest wake time. Inexact daily alarm; no exact-alarm permission.
    private val windDownStore = WindDownStore.from(appContext)
    private val _windDownEnabled = MutableStateFlow(windDownStore.enabled)
    /** Whether the evening wind-down nudge is scheduled. */
    val windDownEnabled: StateFlow<Boolean> = _windDownEnabled.asStateFlow()

    // MARK: - Today's cached metrics

    private val _today = MutableStateFlow<DailyMetric?>(null)
    /** The resting heart rate today's Effort is scored against (core `EffortRestingHR`), refreshed with [_today]:
     *  a session saved today is scored against it so it sits on the same yardstick as its day. */
    @Volatile private var effortRestingHRToday: Double = StrainScorer.defaultRestingHR
    val today: StateFlow<DailyMetric?> = _today.asStateFlow()

    /**
     * #849: Today's heavy history-wide reload guard. The Today screen runs a couple of expensive
     * history-wide passes (the workouts/sources footer, which derives HR per imported workout from raw strap
     * samples, and the pinned Stress / Fitness-age / Vitality reads over the whole metric history). Those run
     * in screen-level `LaunchedEffect(days)` blocks, which re-fire on EVERY re-mount of the screen
     * (tab-away + return, or an Apple-Health import that recreates it) even when the underlying data is
     * unchanged (`remember`/`LaunchedEffect` reset on a fresh composition). That repeated full reload is the
     * lag users see returning to Today after an import. This holds the content signature of the `days` list
     * the footer was last loaded for; the screen skips the reload when the signature is unchanged. It lives
     * on the long-lived ViewModel (not in the screen's `remember`), so it SURVIVES the re-mount that resets
     * the screen's local state. `null` = never loaded this process. Pure load-bookkeeping; never drives UI.
     */
    var todayFooterLoadedSig: Int? = null

    /**
     * #849: the last computed Today footer state, cached so a re-mount can RESTORE it without recomputing.
     * The Android bottom-tab NavHost disposes + recreates the Today composable on a tab switch (its plain
     * `remember` state resets), so simply skipping the reload would blank the footer. Seeding the screen's
     * `footer` from this cache on first composition keeps it populated while the redundant heavy reload is
     * skipped. Updated in lockstep with [todayFooterLoadedSig]. `null` = nothing cached yet this process.
     */
    var todayFooterCache: TodayFooterState? = null

    /**
     * #849: the same re-mount guard for Today's pinned "Your cards" reads (Stress / Fitness age / Vitality),
     * which scan the whole metric history. Signature + last-computed values are cached on the ViewModel so a
     * re-mount restores them and skips the redundant reload, exactly like the footer above. `null` = not yet
     * loaded this process; the cached triple is restored into the screen's local state on first composition.
     */
    var todayCardsLoadedSig: Int? = null
    var todayStressCache: Double? = null
    var todayFitnessAgeCache: Double? = null
    var todayVitalityCache: Double? = null
    var todayVo2maxCache: Double? = null

    /**
     * Whether [recentDays] has answered at least once (W2-7): until then an empty list means "still loading", not "no
     * readings", and a page says so with placeholders (`ForgeLoadPhase`) rather than an empty-state sentence.
     */
    private val _recentDaysRead = MutableStateFlow(false)
    val recentDaysRead: StateFlow<Boolean> = _recentDaysRead

    /**
     * Recent daily metrics (newest last), backing the Today grid + illness watch.
     * MERGED: imported "my-whoop" rows win per day; on-device computed "my-whoop-noop"
     * rows (from the shared core's scoring pass) gap-fill, so recovery/strain/sleep populate from
     * the strap with no WHOOP import.
     */
    val recentDays: StateFlow<List<DailyMetric>> =
        // #797: bound the dashboard merge window. The unbounded daysMergedFlow re-merged the WHOLE daily
        // history on every DB change; a years-deep import made that a heavy refresh feeding Today / Trends /
        // illness watch. recentDaysMergedFlow caps each source to RECENT_DAYS_CAP most-recent days first, so
        // the merge stays bounded while every current surface (deepest Trends range, 7-day Fitness Age /
        // Vitality windows) keeps its data. Same oldest-first ordering as before.
        // Parity plan 1.3: with the Lab switch on, the same window is read from the shared core's merge
        // (`CoreDailyRows`), Room's flow serving only as the change signal; off, Room's merge as before.
        combine(repository.recentDaysMergedFlow(deviceId), com.noop.core.CoreShadow.dataRevision) { room, _ -> room }
            .map { room ->
                if (room.isEmpty() || !coreReadsReady()) room
                else com.noop.core.CoreDailyRows.rows(room.first().day, room.last().day, deviceId) ?: room
            }
            .flowOn(Dispatchers.IO)
            .onEach { _recentDaysRead.value = true }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Room's merge against the core's for the recent window: every disagreeing (day, field), for the Lab check. */
    suspend fun compareDailyRowsWithCore(): List<com.noop.core.CoreDailyRows.Deviation>? = withContext(Dispatchers.IO) {
        val room = repository.recentDaysMergedFlow(deviceId).first()
        if (room.isEmpty()) return@withContext emptyList()
        com.noop.core.CoreDailyRows.rows(room.first().day, room.last().day, deviceId)?.let {
            com.noop.core.CoreDailyRows.compare(room, it)
        }
    }

    /** The rows and epochs the Charge baselines resolve from, so any shown day resolves its own (AI-35). */
    data class ChargeBaselineInputs(
        val imported: List<DailyMetric>,
        val own: List<DailyMetric>,
        val todayKey: String,
        val hrvEpoch: Double,
        val recoveryEpoch: Double,
    ) {
        /** The baselines [day]'s Charge was scored against: the nights before it. Swift twin: `Repository.chargeBaselines(forDay:)`. */
        fun resolve(day: String): ChargeBaselines.Resolved =
            ChargeBaselines.resolve(imported, own, day, hrvEpoch, recoveryEpoch)
    }

    /**
     * #2525: the Charge baselines (HRV, resting HR, respiration) resolved with the engine's own rule from the
     * imported and own daily rows, read apart because the rule needs to know which nights are imported. The
     * single funnel every Charge readout below the headline reads (the "What shaped it" rows, the
     * calibration count, the confidence tier), so none of them can fold a different history than the score
     * was computed against. Since AI-35 these are the INPUTS: each shown day resolves its own baselines from
     * them ([ChargeBaselineInputs.resolve], the nights before it), with the two recalibration epochs read on
     * each emission exactly as the engine reads them per pass. The read range reaches the window before the
     * oldest day a screen shows; [ChargeBaselines.history] trims to each day's own. Mirrors the Swift
     * `Repository.chargeBaselines(forDay:)`.
     */
    val chargeBaselineInputs: StateFlow<ChargeBaselineInputs?> = run {
        val startSec = System.currentTimeMillis() / 1000L
        val startTz = java.util.TimeZone.getDefault().getOffset(startSec * 1000L) / 1000L
        // A shown day up to four months back still gets its full window of nights before it.
        val from = Baselines.cutoffKey(AnalyticsEngine.dayString(startSec, startTz), ChargeBaselines.windowDays + 120)
        combine(
            repository.importedDailyUnionFlow(deviceId, from, "9999-12-31"),
            repository.computedDailyUnionFlow(deviceId, from, "9999-12-31"),
        ) { imported, own ->
            val nowSec = System.currentTimeMillis() / 1000L
            val tz = java.util.TimeZone.getDefault().getOffset(nowSec * 1000L) / 1000L
            val prefs = NoopPrefs.of(appContext)
            ChargeBaselineInputs(
                imported = imported,
                own = own,
                todayKey = AnalyticsEngine.dayString(nowSec, tz),
                hrvEpoch = prefs.getLong(Baselines.hrvBaselineEpochKey, 0L).toDouble(),
                recoveryEpoch = prefs.getLong(Baselines.recoveryBaselineEpochKey, 0L).toDouble(),
            )
        }
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    }

    /** AI-35: the stored Rest traits of the wearer's nights, for every Rest rebuilt from a daily row. */
    val restTraits: StateFlow<com.noop.analytics.RestTraitLookup> = repository.restTraitsFlow(deviceId)
        .catch { emit(com.noop.analytics.RestTraitLookup.EMPTY) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, com.noop.analytics.RestTraitLookup.EMPTY)

    /** Today's Charge baselines (the nights before today, AI-35); a past day resolves through [chargeBaselineInputs]. */
    val chargeBaselines: StateFlow<ChargeBaselines.Resolved?> = chargeBaselineInputs
        .map { it?.resolve(it.todayKey) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /**
     * Today's measured steps follow the newest confirmed sleep-onset cycle, independently of the fixed
     * 04:00 presentation day used by the rest of the dashboard. The marker is persisted by the analytics
     * pass, so this survives process death and a delayed sleep detection can switch the tile retroactively.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    internal val activeDayCycle: StateFlow<ActiveDayCycle?> = activeStrapIdFlow
        .map { effectiveActiveStrapId(it, deviceId) }
        .distinctUntilChanged()
        .flatMapLatest { activeId ->
            repository.recentDaysMergedFlow(activeId).flatMapLatest days@{ days ->
                if (days.isEmpty()) return@days flowOf(null)
                val from = days.first().day
                val to = days.last().day
                combine(
                    repository.computedDailyUnionFlow(activeId, from, to),
                    repository.metricSeriesComputedUnionFlow(
                        activeId, DayCycleIntelligenceIntegration.ONSET_KEY, from, to,
                    ),
                ) { computed, markers ->
                    resolveActiveDayCycle(days, computed, markers, System.currentTimeMillis() / 1_000L)
                }
            }
        }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /**
     * #103: SpO₂ candidate @82 nightly mean per day, loaded from the "spo2_candidate" metricSeries
     * key (written by the core's scoring pass when the experimental display toggle is ON). Empty when the
     * toggle is OFF or no candidate data exists — the Blood O₂ tile then behaves exactly as before.
     * Mirrors the iOS HealthView loading `spo2_candidate` from the repository.
     */
    val spo2CandidateByDay: StateFlow<Map<String, Double>> =
        combine(recentDays, NoopPrefs.spo2CandidateDisplayFlow(appContext)) { days, toggleOn ->
            if (!toggleOn || days.isEmpty()) emptyMap()
            else {
                val from = days.first().day
                val to = days.last().day
                repository.metricSeriesComputedUnion(deviceId, "spo2_candidate", from, to)
                    .associate { it.day to it.value }
            }
        }.flowOn(Dispatchers.IO)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    /**
     * #1118: per-night HRV over-count flags (1/0), loaded from the "hrv_rr_overcount" metricSeries key
     * (written by the core's scoring pass for every scored night with in-sleep R-R). Drives the HRV tile's
     * "unverified · over-reports R-R" caveat on a WHOOP 4.0 over-counted night. Always loaded (no toggle,
     * unlike the SpO₂ candidate). Mirrors iOS HealthView loading `hrv_rr_overcount`.
     */
    val hrvOverCountByDay: StateFlow<Map<String, Double>> =
        recentDays.map { days ->
            if (days.isEmpty()) emptyMap()
            else repository.metricSeriesComputedUnion(deviceId, "hrv_rr_overcount", days.first().day, days.last().day)
                .associate { it.day to it.value }
        }.flowOn(Dispatchers.IO)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    /**
     * #386 self-heal: a "kick" the app-resume hook sends to wake the 15-min analyze loop early, so an
     * OEM-killed overnight re-score tick catches up the moment the user opens NOOP instead of showing a
     * stale Today card until the next sync/tick. The loop re-runs its EXISTING fingerprint-gated
     * analyzeRecent — a cheap no-op when the HR stream is unchanged, a real catch-up when a kill left
     * unscored data (the watermark only advances on a completed run). `recentDays` is a reactive Room
     * flow, so the caught-up rows refresh the card on their own.
     *
     * A CONFLATED Channel, deliberately (NOT a replay=0 SharedFlow): a kick sent while the loop is busy
     * scoring — outside its `receive()` window — is RETAINED and delivered on the next receive, so a
     * resume that races the score is never dropped. Conflation coalesces rapid resumes to one wake, and
     * `trySend` never suspends the main-thread resume callback.
     */
    private val analyzeKick = Channel<Unit>(Channel.CONFLATED)

    /**
     * #78 hole-4: the app-foreground hook for the bond-loop salvage probe. Every activity resume runs
     * [WhoopBleClient.salvageProbeIfBondLoopPaused], which no-ops unless the #747 give-up pause is
     * latched AND its 10-minute floor has passed - so this is one cheap StateFlow read per resume in the
     * healthy case, and the self-heal path for a paused strap the user has since freed. Registered on the
     * Application (no lifecycle-process dependency needed); unregistered in [onCleared]. The iOS twin
     * observes didBecomeActive inside BLEManager itself. Also emits [analyzeKick] (#386 self-heal).
     */
    private val salvageProbeLifecycleCallbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(activity: android.app.Activity) {
            ble.salvageProbeIfBondLoopPaused()
            // #386 self-heal: nudge the analyze loop so a night the killed overnight tick never scored is
            // caught up now. Gated + coalesced downstream, so a healthy resume costs one fingerprint read.
            analyzeKick.trySend(Unit)
        }
        override fun onActivityCreated(activity: android.app.Activity, savedInstanceState: android.os.Bundle?) {}
        override fun onActivityStarted(activity: android.app.Activity) {}
        override fun onActivityPaused(activity: android.app.Activity) {}
        override fun onActivityStopped(activity: android.app.Activity) {}
        override fun onActivitySaveInstanceState(activity: android.app.Activity, outState: android.os.Bundle) {}
        override fun onActivityDestroyed(activity: android.app.Activity) {}
    }

    init {
        // Multi-source coordinator (Phase 1B): reconcile the live source against the registry's active
        // device ONCE at launch. DORMANT for a single-WHOOP install (the default) — it no-ops and the
        // existing WHOOP flow below runs unchanged; it only acts when a non-WHOOP strap is the active
        // device. The Devices screen (next task) calls onActiveDeviceChanged after a setActive.
        noopApp.sourceCoordinator.start()
        // The SpO2 candidate's caption depends on the strap: verified on a 5.0/MG, unconfirmed on a 4.0.
        viewModelScope.launch {
            activeStrapIdFlow.collect { id ->
                val row = runCatching { pairedDevices() }.getOrDefault(emptyList()).firstOrNull { it.id == id }
                Spo2CandidateCaption.activeIsWhoop4 =
                    com.noop.protocol.DeviceFamily.forRegistryDevice(row?.model, row?.brand) ==
                        com.noop.protocol.DeviceFamily.WHOOP4
            }
        }
        // #1410: on the first launch after an update, append an APP_VERSION_CHANGED event so a single
        // export can answer "what ran when". Idempotent — the stored last-seen version only advances
        // once the transition is recorded, so a background-only launch is caught on the next UI open.
        viewModelScope.launch { recordAppVersionChange() }
        // The automatic max heart rate is the core's (measured, else Gellish), cached per age. Fill it once at
        // launch, before the first live sample reads zones or the ceiling, so they do not move mid-session when
        // the first daily pass would otherwise fill it.
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { com.noop.core.CoreProfile.refreshMaxHeartRate(profileStore) }
        }
        // #1121: re-arm the opt-in detailed-capture rolling log on launch, so a capture the user started
        // keeps going across the process being killed (this phone class is not battery-exempt and Android
        // kills the background BLE overnight — the very window a battery capture needs to span).
        if (NoopPrefs.detailedCapture(appContext)) ble.setDetailedCapture(true)
        // #78 hole-4: wire the app-foreground salvage probe (see salvageProbeLifecycleCallbacks above).
        noopApp.registerActivityLifecycleCallbacks(salvageProbeLifecycleCallbacks)
        // Resolve the active band's name for the Live screen header (MW-6). Falls back to "WHOOP" in the
        // UI until this first read lands.
        refreshActiveDeviceName()
        // #577 — surface the strap's smart-alarm wake as a local notification too (iOS AppModel.postSmartAlarm
        // twin), so a pocketed phone doesn't miss the wrist buzz. Self-gates on the wrist-alerts master.
        // The strap holds one moment and it has just passed, so the next day's goes out now, as on the iPhone. Without
        // it a strap that stayed connected all day had nothing set for the next morning.
        ble.onSmartAlarmFired = {
            com.noop.notif.SmartAlarmNotifier.onFired(appContext)
            reconcileStrapAlarm()
        }
        // A dropped alarm write (busy GATT stack) reconciles again, bounded per link in the client.
        ble.onAlarmWriteDropped = { reconcileStrapAlarm() }
        // "Use the phone's alarm": a phone alarm set, moved or deleted (the system broadcast, read by
        // SystemAlarmFollower) re-arms the strap while the app is open; otherwise the next bond does. Read once now too,
        // since the phone alarm may have changed while NOOP was closed.
        viewModelScope.launch {
            SystemAlarmFollower.revision.drop(1).collect {
                _followedPhoneAlarmEpochSec.value = NoopPrefs.followedPhoneAlarmEpochSec(appContext)
                reconcileStrapAlarm()
            }
        }
        if (_smartAlarmFollowsPhone.value) refreshFollowedPhoneAlarm()
        // Smooth HR from each LiveState emission, and re-arm the strap's firmware alarm whenever it
        // (re)bonds. A smart-alarm time changed while the strap was away never reached it — the send
        // is gated on bond — so the strap kept the OLD time and fired at it (#59). Gated on enabled so
        // a disabled alarm doesn't disarm on every reconnect.
        viewModelScope.launch {
            var lastBonded = false
            ble.state.collect { state ->
                state.heartRate?.let { ingestHr(it) }
                // #39 parity with iOS: clear the smoothed median on a true disconnect (no HR AND no R-R) so the
                // Health hero falls to "—" rather than freezing on the last value; a transient gap with R-R
                // still flowing keeps the median (matches AppModel.ingestHR's disconnect guard).
                if (state.heartRate == null && state.rr.isEmpty()) resetSmoothing()
                coachZone(state)
                dispatchDoubleTap(state)
                if (state.bonded && !lastBonded) {
                    // #59/#536: re-arm the strap on (re)bond. One reconcile covers BOTH the smart wake-alarm
                    // and the Buzz-WHOOP companion, arming the single slot to the earliest either wants (#5).
                    reconcileStrapAlarm()
                    // Remember this strap so we can reconnect to it directly on the next launch (#67),
                    // e.g. after an APK update restarts the process. The address and model must both
                    // describe the link that actually bonded: scan fallback / easy-connect can establish
                    // a different family from the picker, and saving the pick made the pair lie about its
                    // own address, then fed that lie back into every direct reconnect (#2068).
                    val establishedModel = ble.establishedModel
                    val address = ble.lastDeviceAddress
                    if (establishedModel != null && address != null) {
                        NoopPrefs.setLastDevice(appContext, address, establishedModel)
                    }
                }
                lastBonded = state.bonded
            }
        }
        // Multi-WHOOP identity adoption: feed the connected strap's BLE address into the coordinator so the
        // active WHOOP row adopts it on first connect (and a different-but-registered strap is logged, not
        // overwritten). The Kotlin analogue of Swift's `connectedPeripheralUUID.removeDuplicates().sink`
        // (SourceCoordinator.swift:111-114) — connectedPeripheralAddress is a StateFlow, which already only
        // emits distinct values (operator fusion), so no distinctUntilChanged is needed. Inert on the
        // single-WHOOP path: my-whoop simply learns its strap's address once.
        viewModelScope.launch {
            ble.connectedPeripheralAddress
                .collect { addr -> noopApp.sourceCoordinator.connectedPeripheralChanged(addr) }
        }
        // #1303: the 5/MG DIS read hands up the strap's OWN serial, so re-point this pairing from its
        // transient address-based id onto a stable `whoop-<serial>` id, through the SAME migration the ring
        // already uses (#771) — a re-pair or factory reset then stops forking one physical strap into a
        // second row and orphaning its history (#1193). Lives here rather than in SourceCoordinator, which
        // is deliberately inert on the WHOOP path and never touches WhoopBleClient internals; this class
        // already owns the registry handle and a scope. Twin of Swift `BLEManager.adoptWhoopSerialIdentity`.
        //
        // A WHOOP 4.0 reaches here by a different road: it exposes no DIS serial, so its serial is decoded
        // from the GET_HELLO_HARVARD response (`Whoop4HelloSerial`) and handed to this same callback only
        // after a SECOND sighting of the same value — see `WhoopBleClient.noteHarvardSerial` for why a 4.0
        // waits where a 5/MG adopts on the first read (#1193).
        ble.onSerial = { serial ->
            viewModelScope.launch {
                val serialId = com.noop.data.WhoopSerialIdentity.adoptedId(serial)
                val currentId = deviceRegistry.activeDeviceId()
                // Idempotent: once adopted the id already equals the serial id, so a reconnect costs one
                // string compare and no database work. A serial WhoopSerialIdentity refuses (blank,
                // truncated, non-serial prose) leaves the strap on its existing id — adopting onto a junk id
                // would migrate every device-scoped row onto a garbage key, worse than not adopting at all.
                if (serialId != null && currentId != null && currentId != serialId &&
                    com.noop.data.WhoopSerialIdentity.mayAdopt(currentId) &&
                    deviceRegistry.adoptSerialIdentity(currentId, serialId)
                ) {
                    // Prefix only. `serialId` embeds the full serial, which must never reach a shared log.
                    ble.logIdentity(
                        "WHOOP: adopted stable serial identity (serialPrefix=" +
                            com.noop.data.WhoopSerialIdentity.logSafe(serial) +
                            ") - history re-pointed off the transient pairing id (#1303)",
                    )
                    deviceRegistry.setActive(serialId)
                    // The process-wide handle too, not just the registry and the coordinator. It is read
                    // by the diagnostics export and threaded into the BLE client and the source
                    // coordinator at startup; leaving it behind meant the engine kept deriving days under
                    // the PRE-adoption id until the next cold start, splitting the computed history across
                    // both ids (field-confirmed on a 5/MG before this line existed).
                    noopApp.onActiveDeviceAdopted(serialId)
                    noopApp.sourceCoordinator.onActiveDeviceChanged(serialId)
                }
            }
        }
        // Re-arm the strap's firmware alarm once per process-alive day. The firmware alarm is a single
        // absolute instant with NO recurrence and was previously re-armed ONLY on the bond edge — so a
        // strap that stays continuously bonded (a phone in range overnight) would fire once and then
        // never re-arm, going silent from day two. While the process is alive this loop recomputes the
        // next future occurrence each day and re-arms it.
        //
        // SAFETY: this is only the SECONDARY strap-buzz cue — the GUARANTEED wake is a separate exact OS
        // alarm via [SmartAlarmScheduler], which re-arms itself daily and survives process death. So a
        // process-alive loop is the right minimal scope here (parity with macOS's live re-arm Timer and
        // iOS's foreground re-arm). [reconcileStrapAlarm] re-evaluates BOTH features and only ever arms a
        // FUTURE instant (today's wake, or tomorrow's if already passed), so the daily tick can only move
        // the armed time equal-or-later (and harmlessly re-asserts a disarm when neither feature is on).
        viewModelScope.launch {
            // `delay` does not count the time a phone sleeps, so a 24-hour one could end days later. The calendar
            // day is looked at every hour instead.
            var day = java.time.LocalDate.now()
            while (isActive) {
                delay(STRAP_ALARM_DAY_CHECK_MS)
                val today = java.time.LocalDate.now()
                if (today == day) continue
                day = today
                reconcileStrapAlarm()  // #5/#59/#536: one reconcile covers both strap-alarm features
            }
        }
        // Recompute the illness banner + today's row whenever cached days change.
        viewModelScope.launch {
            recentDays.collect { days ->
                // Only treat a row as "today" if its date is the phone's ACTUAL local calendar day.
                // Was days.lastOrNull() — the newest stored row regardless of date — so after importing
                // historical data the newest import (e.g. months old) showed as today's synthesis (#23).
                // Resolve via the LOGICAL day (rolls at 04:00 local), so between midnight and 4am we keep
                // showing the prior logical day's row instead of an empty new-calendar-day row (#144).
                // Presentation-only: stored row keys are untouched.
                //
                // Non-UTC pre-04:00 carve-out (#304): a user who sleeps before midnight and wakes before
                // the 04:00 rollover has the just-finished night banked under the NEW local calendar day
                // (sleep is keyed by the local wake-day), while the logical key still points at yesterday.
                // So: if the local calendar day differs from the logical day AND a row for the local day
                // has a banked night (totalSleepMin != null), prefer it; otherwise fall back to the
                // logical-day row, preserving the #144 anti-blank guard (no night yet ⇒ keep yesterday's).
                val logicalKey = logicalDayKeyNow()       // ISO yyyy-MM-dd, local logical day
                val localKey = java.time.LocalDate.now().toString()
                _today.value = resolveTodayRow(days, logicalKey, localKey)
                effortRestingHRToday = kotlinx.coroutines.withContext(Dispatchers.IO) {
                    com.noop.core.CoreLiveEffort.effortRestingHR(logicalKey)
                } ?: effortRestingHRToday
                // The banner reads the one illness reading in the core (`health.illness`), the one the Heads-Up card
                // and the iPhone read: a raised or already-unwell level, with "probably your cycle" when the
                // wearer's own second-half rise lowered it (Q70). The Kotlin rule it replaces is gone (Q76).
                _healthAlert.value = illnessAlertMessage(days)
                // EVERY evaluation is reported, raised or clear. The clear-to-raised edge now lives in
                // the notifier's PERSISTED state (#2586): `_healthAlert` starts null on every ViewModel
                // build, so gating here made a cold start look like a transition, and the day gate then
                // allowed a notification about an alert that had simply stayed raised. That is why the
                // `previousAlert == null` gate this change arrived with is NOT restored: it is the gate
                // the persisted edge replaced, and reinstating it would bring the cold start back.
                // A loading/error emission with fewer than 14 days cannot establish a real clear.
                if (days.size >= 14) {
                    val alert = _healthAlert.value
                    // The heads-up goes through the messages list and the core's budget, a blocking call.
                    kotlinx.coroutines.withContext(Dispatchers.IO) { IllnessAlertNotifier.onEvaluated(appContext, alert) }
                }
                // Training Load plan, phase 2, Q22 rule 1: a raised illness alert turns the morning advice to rest.
                com.noop.core.TrainingGuidancePrefs.illnessRaised = _healthAlert.value != null
                com.noop.notif.MorningAdviceNotifier.postIfDue(appContext)
                // Last night missing, or a night that just arrived taking that message back (messages page plan B1).
                kotlinx.coroutines.withContext(Dispatchers.IO) { com.noop.notif.MissingNightNotifier.check(appContext) }
                // Morning recap (#517) — opt-in, default OFF. Once today's row carries a banked night
                // (totalSleepMin != null), post a one-per-day Charge + Rest recap. recovery == Charge;
                // Rest is recomputed from the night's totals via RestScorer (the same single source of
                // truth Trends/Insights use). The notifier's persisted day gate makes this safe to call
                // on every republish. Honest: a night with only one of the two scores omits the other.
                // Both nudges ask the core whether they may speak, so they run off this collector's main thread.
                _today.value?.let { todayRow ->
                    if (todayRow.totalSleepMin != null) withContext(Dispatchers.IO) {
                        ScheduledReportNotifier.onMorning(
                            context = appContext,
                            // Key the once-per-recap gate on the banked NIGHT's day, not the calendar day —
                            // otherwise the midnight rollover re-fires last night's recap for late-nighters (#567).
                            reportDay = todayRow.day,
                            chargePct = todayRow.recovery.scorePctOrNull(),
                            restPct = RestScorer.restFromDaily(todayRow, restTraits.value).scorePctOrNull(),
                        )
                    }
                    // #593: once-a-day optimal-strain-reached nudge. Convert the stored 0-100 Effort to the
                    // 0-21 coupled axis with the SHIPPED formatter (so it matches every Effort read-out), and
                    // gate against the LOW end of today's recovery-derived optimal band (#43). The notifier's
                    // persisted day gate makes this safe to fire on every republish; null recovery (calibrating)
                    // yields a null band → no target → no notification.
                    withContext(Dispatchers.IO) {
                        StrainTargetNotifier.onStrainTarget(
                            context = appContext,
                            day = todayRow.day,
                            dayStrain21 = todayRow.strain?.let { UnitFormatter.effortValue(it, EffortScale.WHOOP) },
                            // Today's band as the morning advice capped it (Training Load plan, Q14).
                            target21 = com.noop.core.CoreTrainingGuidance.adviceOfDay()?.band21Low
                                ?: optimalStrainRange(todayRow.recovery)?.low,
                        )
                    }
                }
                // Parity plan 2.3: the goal notifications iOS sends after each goals refresh (a goal reached, a
                // streak in danger, a badge, a milestone), decided by the shared core. Nothing while every kind is off.
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching {
                        com.noop.notif.GoalNoticeNotifier.evaluate(
                            appContext, com.noop.ui.forge.dismissedTrainingWorkouts(appContext),
                            workoutInProgress = activeWorkout.value != null,
                        )
                    }
                    // Activity detection: the recent days' suggestions, and a notification for a new one.
                    runCatching { com.noop.ui.forge.ActivitySuggestionState.reload(appContext) }
                }
                // v5 skin-temp suite: run the Cycle / Body-clock / Illness-heads-up engines over the same
                // cached history and publish their RESULTS for the Health hub. The richer IllnessSignalEngine
                // here is the v5 replacement for AppModel.evaluateIllness's body (the macOS Result analogue);
                // the banner above reads the same core reading. Best-effort — never let a signals hiccup kill
                // the collector.
                runCatching {
                    lastCircadianBins = circadianActivityBins()
                    val loggedPeriodStarts = CycleTrackingStore(repository).starts()
                    _periodStarts.value = loggedPeriodStarts
                    _v5Signals.value = v5Snapshot(days, lastCircadianBins.first, lastCircadianBins.second)
                }
                // Keep the home-screen widget fresh while the app is open — covers users who turned
                // the background service off (the service is the widget's heartbeat otherwise).
                // Throttled + no-op without a placed widget; never let a Glance hiccup kill the collector.
                runCatching {
                    val live = ble.state.value
                    // #911: resolve BOTH widget rows through the SHARED `widgetRows`, the same selector the
                    // background-service producer (WhoopConnectionService) uses, so the two producers can
                    // never drift. Charge may carry the freshest STRICTLY-PRIOR scored day while today is
                    // unscored; Rest (Schlaf) and Effort (Belastung) MUST come from today's own row — they are
                    // today's accumulation, and last night's numbers there are a false statement.
                    val rows = widgetRows(days, logicalKey, localKey)
                    // Today's rings as Today shows them (`TodayScores`); the Room rows only when there is no core.
                    val rings = WidgetSnapshotStore.scoresToShow(appContext)
                    // #2040: today's stress curve for the stress widget. Do not even fingerprint the
                    // day's HR when nobody has placed one; scoring is the only expensive widget field.
                    // Null also leaves whatever curve is already stored alone, so a newly placed widget
                    // fills on the next pass without disturbing the other widget snapshots.
                    val stressCurve = if (WidgetSnapshotStore.hasStressWidget(appContext)) {
                        com.noop.widget.StressWidgetProducer.todayCurve(
                            repo, activeStrapId,
                            personalBaseline = NoopPrefs.stressPersonalBaseline(appContext),
                        )
                    } else {
                        null
                    }
                    WidgetSnapshotStore.push(
                        appContext,
                        WidgetSnapshot(
                            recoveryPct = if (rings != null) rings.charge?.roundToInt() else rows.recoveryRow?.recovery?.roundToInt(),
                            // Rest = the sleep_performance composite from TODAY's banked stage figures and
                            // Effort = TODAY's 0–100 strain, never the carried Charge row's. (#516)
                            restPct = if (rings != null) rings.rest?.roundToInt()
                                      else rows.metricRow?.let { RestScorer.restFromDaily(it, restTraits.value)?.roundToInt() },
                            effortPct = if (rings != null) rings.effort?.roundToInt() else rows.metricRow?.strain?.roundToInt(),
                            effortScore = if (rings != null) rings.effort else rows.metricRow?.strain,
                            // The nights a carried Charge and Rest come from, so the widgets name their age.
                            chargeDay = rings?.chargeCarriedDay,
                            restDay = rings?.restCarriedDay,
                            heartRate = live.heartRate,
                            // The ACTIVE device's charge (#2075): a ring reports its own and does not
                            // funnel into live.batteryPct, so publishing that put the strap's number on
                            // the widget while a ring was active.
                            //
                            // Deliberately `ble.activeDeviceIsWhoop` rather than the [activeIsWhoop] flow
                            // beside it. TWO producers write this one field, this and the BLE service,
                            // and they must not disagree or the widget would flicker between a strap's
                            // charge and a ring's. The flow exists for Compose, which needs something to
                            // recompose on; the producers share the coordinator's flag.
                            batteryPct = LiveConsoleReadout.batteryPercent(
                                activeIsWhoop = ble.activeDeviceIsWhoop,
                                whoopPct = live.batteryPct,
                                ringPct = noopApp.sourceCoordinator.ouraBatteryPct.value,
                            ),
                            connected = live.connected,
                            stressSeries = stressCurve?.points ?: emptyList(),
                            stressDay = stressCurve?.epochDay,
                            updatedAtMs = System.currentTimeMillis(),
                        ),
                    )
                }
            }
        }

        // Turn the strap's offloaded raw data into dashboard scores on launch and every
        // 15 minutes, so recovery / strain / sleep populate from the strap itself with no
        // import. The core's scoring pass computes, persists under "my-whoop-noop", and the
        // merged daysMergedFlow above republishes the freshly computed scores to the UI.
        // Mirrors macOS AppModel's launch + 15-min analyze loop.
        viewModelScope.launch {
            delay(FIRST_OFFLOAD_GRACE_MS) // give the first offload a moment
            // One-shot on-upgrade #547 timestamp heal: a bad strap clock/flash (pikapik) wrote raw +
            // computed rows with garbage timestamps (far-past / a 2027 spike / a future date) BEFORE the
            // ingest gate existed — one ~12h polluted block was re-attributed to every day (the repeated
            // 721-min sleep block) and a future-dated row surfaced as "last night · 12 Jul". Purge those
            // rows ONCE so the analyzeRecent pass below recomputes the real days cleanly. Guarded by a
            // persisted flag (re-running is harmless — the deletes are idempotent). Runs BEFORE the rescore.
            runCatching {
                // Run when the one-shot heal hasn't run yet OR a sync just flagged a re-heal (#547
                // re-pollution): a wandering-clock strap re-sends bad-dated records across syncs, so a single
                // on-upgrade pass can't be the only defence. The pending flag is cleared once the re-heal runs.
                if (!NoopPrefs.tsHealDone(appContext) || NoopPrefs.tsHealPending(appContext)) {
                    val purged = repository.healImplausibleTimestamps()
                    if (purged > 0) {
                        ble.externalLog(
                            "Heal #547: purged $purged row(s) with an implausible timestamp " +
                                "(bad strap clock - far-past or future-dated); rescoring clean days.",
                        )
                    }
                    NoopPrefs.setTsHealDone(appContext)
                    NoopPrefs.setTsHealPending(appContext, false)
                }
            }.onFailure { if (it is kotlin.coroutines.cancellation.CancellationException) throw it }
            while (isActive) {
                // #547 RE-POLLUTION: a sync since the last tick may have flagged a re-heal (its ingest gate
                // dropped bad-clock records). Re-run the purge BEFORE this tick's rescore so the affected days
                // recompute clean — not gated behind the one-shot done flag. Idempotent on a clean DB.
                runCatching {
                    if (NoopPrefs.tsHealPending(appContext)) {
                        val purged = repository.healImplausibleTimestamps()
                        if (purged > 0) {
                            ble.externalLog(
                                "Heal #547: purged $purged row(s) with an implausible timestamp " +
                                    "(bad strap clock detected this sync); rescoring clean days.",
                            )
                        }
                        NoopPrefs.setTsHealPending(appContext, false)
                    }
                }.onFailure { if (it is kotlin.coroutines.cancellation.CancellationException) throw it }
                // #836 parity (Android): the 15-min tick is a backstop, not a data-driven refresh. Every real
                // update (sync, import, edit, recalibrate, the #547 heal above) rescores via its own path and
                // moves the complete raw-input fingerprint, so skip the heavy 21-day rescore when every scoring stream is unchanged
                // since the last COMPLETED run. Mirrors the Swift analyzeRecent(force:false) gate; the watermark
                // advances only on success (below), so an interrupted run can never hide unscored data.
                val analyzeFp = repository.analysisFingerprint()
                // #1538: attribute the tick that is about to run. An idle-tick pass previously emitted NO
                // trigger line at all — a "re-score: done" with nothing before it — so a strap log could not
                // be read by pairing trigger->done, and a stalled background pass was easy to misattribute to
                // the post-offload caller. Only logged when the gate lets the pass through, so a skipped tick
                // stays silent and the 15-min cadence does not pad the log. newData is necessarily yes here:
                // the gate IS the fingerprint-changed test. Twin of the Swift analyzeRecent(force:)
                // attribution. Read the watermark ONCE — the gate and the log line must agree, and a second
                // read could straddle a concurrent write from a completing pass.
                val analyzeHasNewData = analyzeFp != NoopPrefs.analyzeWatermark(appContext)
                if (analyzeHasNewData) ble.externalLog("re-score: trigger=idle newData=yes")
                // The core scores the days in its own pass (CoreShadow); the watermark and the stamp below still
                // record that this tick saw the raw inputs move.
                if (analyzeHasNewData) {
                    NoopPrefs.setAnalyzeWatermark(appContext, analyzeFp)
                    // #1735: the watermark says WHAT was scored, never WHEN. "re-score: done" goes only to
                    // the live log, so hours later the rolling buffer has dropped it and an export cannot
                    // tell a pass that ran from one that never did - which is half of "my ride still is not
                    // showing". Stamp the completion; AndroidDiagnostics renders it beside "Data write".
                    runCatching {
                        NoopPrefs.of(appContext).edit()
                            .putLong("score.lastPassAt", System.currentTimeMillis() / 1000).apply()
                    }
                }
                // Opt-in writeback: push the freshly computed nights into Health Connect so other
                // apps see them. Idempotent (clientRecordId per metric+day), so re-running every
                // cycle just upserts. Never let an HC hiccup (perm revoked mid-flight, provider
                // update) break the analysis loop.
                if (_hcWriteback.value) {
                    // Off the main thread (#81): the writer reads the core synchronously, and a core call parked on
                    // the main thread can wait on work that needs that same thread.
                    withContext(Dispatchers.IO) { runCatching { HealthConnectWriter.write(appContext, repository, deviceId) } }
                    refreshHcWritebackStatus()   // #660: reflect the outcome the writer just persisted
                }
                // 15-min backstop cadence, but wake EARLY on an app-resume kick (#386 self-heal) so a
                // night the overnight tick was killed before scoring catches up the moment the user opens
                // NOOP. The next iteration's fingerprint gate makes an unnecessary wake a cheap no-op.
                withTimeoutOrNull(ANALYZE_INTERVAL_MS) { analyzeKick.receive() }
            }
        }

        // Apply the persisted "Continuous HRV capture" intent so the BLE client holds the dense realtime
        // stream armed once bonded (the reconciler arms it post-bond). Only effective with background
        // connection on — without it there's nothing keeping the link up to stream over, so a continuous
        // want would be meaningless. Pushed BEFORE autoReconnectOnLaunch so a launch reconnect arms it.
        ble.setKeepStreamForData(continuousHrvEffective())

        // #477: push the persisted Power-saving prefs so the battery-adaptive levers apply from launch.
        applyPowerSaving()

        // Reconnect to the strap we last bonded to, so the user doesn't have to tap Connect after an
        // app update / restart (#67). Self-gates on the keep-connected pref + a saved strap + permission.
        autoReconnectOnLaunch()
    }

    /** Push the persisted BLE-behaviour prefs to the client. The #477 Power-saving levers: the
     *  offload-cadence stretch uses the battery-% threshold (0 = off when the master is off); the HRV pause
     *  is its own Battery-Saver toggle. The riskier connection-priority idle throttle is deliberately NOT
     *  exposed here — it stays dormant pending on-strap validation (#478). Also pushes the independent
     *  #533 "Faster history sync" experiment (its own toggle, NOT gated on the Power-saving master: it is a
     *  sync-speed lever, not a power-saving one). */
    private fun applyPowerSaving() {
        val on = NoopPrefs.powerSaving(appContext)
        // #533: the SAFE half of #477's connection-priority management shipped fully implemented but
        // DORMANT — nothing ever called this, so refreshConnectionPriority early-returned and EVERY
        // historical offload ran at the stack default. Behind the experimental toggle it escalates to HIGH
        // for the bounded offload burst (faster backlog drain). The RISKY idle→LOW_POWER half stays at 0
        // (still dormant, #478), and live-HR does not escalate (see WhoopBleClient.escalateForLiveHr) —
        // realtimeArmed covers the overnight capture window, which would otherwise hold HIGH for hours.
        // #477/#1005: the RISKY idle->LOW_POWER half was hard-coded to 0 here, so it was dormant for
        // everyone and its own validation plan could never run. Reads the pref now; still 0 by default,
        // so this changes nothing for anyone who has not deliberately set it.
        ble.setConnectionPriorityManagement(
            enabled = NoopPrefs.fastHistorySync(appContext),
            idleThrottleBatteryPct = NoopPrefs.idleThrottleBatteryPct(appContext),
        )
        // #533: the second, orthogonal sync-speed lever — prefer LE 2M around the offload burst. Also
        // independent of the Power-saving master, and its own toggle so a field report can tell the two
        // apart (they have opposite battery profiles). No-op unless on.
        ble.setFastLinkPhy(NoopPrefs.fastLinkPhy(appContext))
        // Low refresh is a sub-option too: only in effect while the master is on. Unlike the levers
        // around it, it is NOT battery-gated once chosen — it moves the BASE cadence to hourly.
        ble.setLowRefreshMode(on && NoopPrefs.lowRefresh(appContext))
        ble.setLowBatteryOffloadThrottle(if (on) NoopPrefs.powerSavingBatteryPct(appContext) else 0)
        // HRV pause is a sub-option: only effective while the master is on (defaults on when it is), and
        // now battery-%-aware like the offload lever — pass the same threshold.
        ble.setPauseCaptureOnPowerSave(
            on && NoopPrefs.pauseHrvOnPowerSave(appContext),
            NoopPrefs.powerSavingBatteryPct(appContext),
        )
    }

    /** Flip "Power saving" (Settings). Persists + applies immediately. */
    fun setPowerSaving(enabled: Boolean) {
        NoopPrefs.setPowerSaving(appContext, enabled)
        applyPowerSaving()
    }

    /** Set the power-saving battery-% threshold (Settings). Persists + applies immediately. */
    fun setPowerSavingBatteryPct(pct: Int) {
        NoopPrefs.setPowerSavingBatteryPct(appContext, pct)
        applyPowerSaving()
    }

    /** Flip "Low refresh" (Settings). Persists + applies immediately. */
    fun setLowRefresh(enabled: Boolean) {
        NoopPrefs.setLowRefresh(appContext, enabled)
        applyPowerSaving()
    }

    /** Flip "Pause HRV capture in Battery Saver" (Settings). Persists + applies immediately. */
    fun setPauseHrvOnPowerSave(enabled: Boolean) {
        NoopPrefs.setPauseHrvOnPowerSave(appContext, enabled)
        applyPowerSaving()
    }

    /** Flip the experimental "Faster history sync" (#533). Persists + applies immediately, so the next
     *  offload burst uses the new priority without waiting for a reconnect. */
    fun setFastHistorySync(enabled: Boolean) {
        NoopPrefs.setFastHistorySync(appContext, enabled)
        applyPowerSaving()
    }

    /** Flip the experimental LE 2M PHY preference (#533). Persists + pushes it to the client; it applies
     *  at the next offload burst, and switching it off releases an already-2M link back to 1M. */
    fun setFastLinkPhy(enabled: Boolean) {
        NoopPrefs.setFastLinkPhy(appContext, enabled)
        applyPowerSaving()
    }

    /** The effective continuous-HRV want: the user's "Continuous HRV capture" preference AND
     *  "Keep connected in the background" — the latter is what holds the link up for the stream to ride,
     *  so continuous capture is meaningless without it. */
    private fun continuousHrvEffective(): Boolean =
        NoopPrefs.continuousHrv(appContext) && NoopPrefs.backgroundConnection(appContext)

    /**
     * On launch, reconnect DIRECTLY to the strap we last bonded to (no scan), so the connection
     * survives an app update / restart without the user tapping Connect (#67). Gated on "Keep
     * connected in the background" (the user's keep-it-on intent) and a previously-bonded strap; the
     * BLE client itself no-ops if already connected or the runtime permission isn't granted yet.
     */
    private fun autoReconnectOnLaunch() {
        val saved = NoopPrefs.lastDevice(appContext) ?: return
        // No picker restore here any more. This used to assign `_selectedModel` from `saved.second`,
        // which is what let a wrong family survive every restart and re-store itself. `_selectedModel`
        // is now seeded from the recorded family at construction, and this runs from the tail of the
        // same init block, off the same two prefs, so re-deriving it here could only ever recompute the
        // identical value. The property the old line was protecting (#78 fork) is preserved and widened:
        // a field initializer is unconditional, so the picker and scan family now survive a restart even
        // for a user with background connection off AND for one with no saved strap at all, which is
        // exactly the 5/MG case, since a strap that cannot bond (#1635) never becomes the saved device
        // and so never reached this line in the first place.
        if (!NoopPrefs.backgroundConnection(appContext)) return
        // APK updates tear down the old foreground service along with the old process. Re-promote it
        // on the first launch after update/restart before reconnecting, so the persistent notification
        // and long-lived connection both come back without the user toggling the setting again.
        WhoopConnectionService.start(appContext)
        // The PAIR, deliberately, not the seeded picker value. `setLastDevice` writes address and family
        // in one call, so `saved.second` describes THIS address; the recorded family describes whatever
        // advertised last, which need not be the same strap. `reconnectToAddress` assigns the client's
        // `selectedModel` for the whole link and service discovery never writes that back (it sets
        // `connectedFamily` instead), so a family borrowed from the other source would stick. A household
        // with a 4.0 and a 5/MG makes them disagree routinely: the 5/MG cannot bond (#1635) so it never
        // becomes the saved device, while every attempt at it re-records WHOOP5_MG.
        ble.reconnectToAddress(saved.first, saved.second)
    }

    /** Snapshot the user's body profile from SharedPreferences as an analytics [UserProfile]. */
    private fun currentProfile(): UserProfile = profileStore.toUserProfile()

    // MARK: - HR smoothing (median filter)

    private fun ingestHr(raw: Int) {
        if (raw <= 0) return
        hrWindow.addLast(raw)
        while (hrWindow.size > hrWindowSize) hrWindow.removeFirst()
        val sorted = hrWindow.sorted()
        _bpm.value = sorted[sorted.size / 2]
        // The controller can still be null HERE: the HR collector in the first init block can fire ingestHr
        // INLINE during construction (a StateFlow replays its current value to a new collector), before the
        // [workoutsController] field's initializer has run — the JVM field-init footgun. The safe-call tolerates
        // that one-shot race; once constructed it is never null. (Fixes the NPE in @maddognik's ADB:
        // captureWorkoutSample -> getValue on null.)
        @Suppress("UNNECESSARY_SAFE_CALL")
        workoutsController?.captureWorkoutSample(_bpm.value!!)
    }

    // MARK: - Manual workout tracking
    //
    // Lets a user start/stop a workout themselves rather than relying on auto-detection (a top request).
    // Holds the start time + the live HR collected since; on End the window is scored via StrainScorer
    // and saved as a WorkoutRow (source "manual"), which then shows in the Workouts screen. The day's
    // strain already counts this HR (same live stream the store persists), so it's a per-session
    // annotation, not a double-count. Mirrors macOS AppModel.
    //
    // The state and the work live in [WorkoutsController] (with the Workouts list and the detail reads); this
    // ViewModel owns it and forwards the members the screens call.

    /** A manual workout in progress. [samples] accumulate from the smoothed live bpm; [liveStrain] is
     *  recomputed as the window grows so the active card shows strain building in real time. */
    data class ActiveWorkout(
        val startMs: Long,
        val sport: Sport,
        val gpsEnabled: Boolean,
        val samples: List<HrSample> = emptyList(),
        val track: List<RouteMath.LatLng> = emptyList(),
        val distanceM: Double = 0.0,
        val paceSecPerKm: Double? = null,
        val liveStrain: Double = 0.0,
        val avgHr: Int = 0,
        val peakHr: Int = 0,
        val pausedAtMs: Long? = null,
        val pausedDurationMs: Long = 0L,
        /** The zone (1 to 5) the wearer aims for, as iOS's target zone; null without one. */
        val targetZone: Int? = null,
        /** Paused by auto-pause rather than by the wearer, so moving again may resume it. */
        val autoPaused: Boolean = false,
        /** The guided plan's state as the core keeps it (`workout.guide`), null without a plan. */
        val guidance: String? = null,
        val guideCoach: String? = null,
        val guide: GuideView? = null,
    )

    /** What the live screen shows of the guided plan, all from the core. */
    data class GuideView(val title: String?, val index: Int, val count: Int, val remaining: Double?,
                         val remainingIsMeters: Boolean, val paceText: String?, val complete: Boolean,
                         val hasPlan: Boolean = true, val pacerTitle: String? = null, val pacerGoal: String? = null,
                         val pacerLine: String? = null, val pacerAhead: Double? = null,
                         /** The pulse a pulse phase waits for, nil for a timed or distance phase. */
                         val untilBpm: Int? = null,
                         /** That pulse as the screen says it ("Until pulse 120"), worded by the core. */
                         val untilLine: String? = null)

    /** The fitness test running inside the active workout (Q78), as iOS's `AppModel.fitnessTest`. */
    data class FitnessTestRun(val kind: String, val startMs: Long, val line: String = "", val vo2max: Double? = null,
                              val failed: Boolean = false) {
        val finished: Boolean get() = vo2max != null || failed
    }

    /** The workout state and actions, on this ViewModel's scope. Declared here, after [live], [profileStore],
     *  [hrCeilingMonitor] and [deviceId], which it takes at construction; what is declared later is read
     *  through functions when needed. */
    private val workoutsController = WorkoutsController(
        appContext = appContext,
        scope = viewModelScope,
        ble = ble,
        repository = repository,
        profileStore = profileStore,
        live = live,
        hrCeilingMonitor = hrCeilingMonitor,
        deviceId = deviceId,
        currentBpm = { _bpm.value },
        todayRestingHr = { _today.value?.restingHr?.toDouble() },
        effortRestingHRToday = { effortRestingHRToday },
        hcWriteback = { _hcWriteback.value },
        buzz = { loops, gate -> buzz(loops, gate) },
        writebackHealthConnectNow = { everything -> writebackHealthConnectNow(everything) },
        coreReadsReady = { coreReadsReady() },
        rescoreAfterEdit = { rescoreAfterEdit() },
    )

    val activeWorkout: StateFlow<ActiveWorkout?> get() = workoutsController.activeWorkout
    val lastWorkout: StateFlow<WorkoutRow?> get() = workoutsController.lastWorkout
    val presentActiveWorkout: StateFlow<Boolean> get() = workoutsController.presentActiveWorkout
    val fitnessTest: StateFlow<FitnessTestRun?> get() = workoutsController.fitnessTest

    fun openActiveWorkout() = workoutsController.openActiveWorkout()
    fun consumeActiveWorkoutRequest(): Boolean = workoutsController.consumeActiveWorkoutRequest()
    fun startFitnessTest(kind: String, onStarted: () -> Unit = {}) = workoutsController.startFitnessTest(kind, onStarted)
    fun startWorkout(sport: Sport = WorkoutSport.default, gpsEnabled: Boolean = false,
                     targetZone: Int? = WorkoutVoicePrefs.targetZone(appContext), onStarted: () -> Unit = {}) =
        workoutsController.startWorkout(sport, gpsEnabled, targetZone, onStarted)
    fun skipWorkoutPhase() = workoutsController.skipWorkoutPhase()
    fun extendWorkoutPhase() = workoutsController.extendWorkoutPhase()
    fun toggleWorkoutPause() = workoutsController.toggleWorkoutPause()
    fun discardWorkout() = workoutsController.discardWorkout()
    fun endWorkout() = workoutsController.endWorkout()

    // Workouts screen and detail sheet.
    val workouts: StateFlow<List<WorkoutRow>> get() = workoutsController.workouts
    val workoutsRead: StateFlow<Boolean> get() = workoutsController.workoutsRead

    fun loadWorkouts() = workoutsController.loadWorkouts()
    suspend fun compareWorkoutsWithCore(): List<com.noop.core.CoreWorkoutRows.Deviation>? =
        workoutsController.compareWorkoutsWithCore()
    fun seedWorkoutReportFrontier() = workoutsController.seedWorkoutReportFrontier()
    suspend fun workoutHrBuckets(from: Long, to: Long, source: String = "",
                                 rowDeviceId: String = deviceId): List<com.noop.data.HrBucket> =
        workoutsController.workoutHrBuckets(from, to, source, rowDeviceId)
    suspend fun workoutZoneMinutes(from: Long, to: Long, source: String = "",
                                   rowDeviceId: String = deviceId): List<Double>? =
        workoutsController.workoutZoneMinutes(from, to, source, rowDeviceId)
    suspend fun workoutHeartRateRecovery(from: Long, to: Long, source: String = "",
                                         rowDeviceId: String = deviceId): com.noop.analytics.HeartRateRecovery.Result? =
        workoutsController.workoutHeartRateRecovery(from, to, source, rowDeviceId)
    suspend fun workoutSteps(from: Long, to: Long): Int? = workoutsController.workoutSteps(from, to)
    fun saveManualWorkout(row: WorkoutRow, replacing: WorkoutRow? = null) =
        workoutsController.saveManualWorkout(row, replacing)
    fun relabelDetected(row: WorkoutRow, sport: String) = workoutsController.relabelDetected(row, sport)
    fun dismissDetected(row: WorkoutRow) = workoutsController.dismissDetected(row)
    fun deleteWorkout(row: WorkoutRow) = workoutsController.deleteWorkout(row)
    fun removeImportedWorkout(row: WorkoutRow, onRemoved: () -> Unit = {}) =
        workoutsController.removeImportedWorkout(row, onRemoved)
    fun replaceImportedWorkout(edited: WorkoutRow, original: WorkoutRow) =
        workoutsController.replaceImportedWorkout(edited, original)
    fun mergeWorkouts(rows: List<WorkoutRow>, sport: String? = null) = workoutsController.mergeWorkouts(rows, sport)
    fun bulkDeleteWorkouts(rows: List<WorkoutRow>) = workoutsController.bulkDeleteWorkouts(rows)
    /** The undo bar's commit for workouts: deletes now and answers whether it was written. */
    suspend fun deleteWorkoutsNow(rows: List<WorkoutRow>): Boolean = workoutsController.deleteWorkoutsNow(rows)

    // MARK: - Sleep edits (bed and wake times · delete · undo · naps)

    /** Persist a bed/wake-time edit for one sleep session (delete-then-upsert at the new window), then
     *  re-score the affected day immediately so Charge / Rest / recovery and the persisted
     *  sleep_performance honor the corrected window without waiting for the 15-min loop — matching Swift
     *  SleepView, which calls analyzeRecent() right after editSleepTimes. Swallows persist failures — the
     *  Sleep screen already applied the change optimistically. */
    suspend fun updateSleepSessionTimes(session: com.noop.data.SleepSession, newStartTs: Long, newEndTs: Long) {
        runCatching { repository.updateSleepSessionTimes(session, newStartTs, newEndTs) }
        rescoreAfterEdit()
    }

    /**
     * Correct the bed and wake times of the night on screen, through the shared core.
     *
     * [blocks] are the night's OWN rows, as the core named them when it built the night
     * (`CoreRead.Night.blocks`). That is the whole point of this path: the previous version looked the
     * group up a second time in the imported lane alone, so a night NOOP had computed itself could not be
     * corrected at all, in silence. Every attempt now writes one line to the strap log and answers with a
     * named outcome, so the screen can say what happened instead of closing as if it had worked.
     */
    suspend fun editSleepNight(blocks: List<com.noop.core.CoreRead.Night.Block>,
                               newStartTs: Long, newEndTs: Long,
                               method: String, motionAwareWake: Boolean,
                               relocating: Boolean = false, recipe: String = "standard"): com.noop.core.CoreSleepEdit.Answer {
        val answer = withContext(Dispatchers.IO) {
            com.noop.core.CoreSleepEdit.editTimes(blocks, newStartTs, newEndTs, activeStrapId,
                                                  method, motionAwareWake, allowRelocation = relocating,
                                                  recipe = recipe)
        }
        finishSleepChange("Sleep edit", blocks.size, "${clockForLog(newStartTs)} → ${clockForLog(newEndTs)}",
                          answer)
        return answer
    }

    /** Take the night on screen out of the store, every block of it, through the same path as the edit. */
    suspend fun deleteSleepNight(blocks: List<com.noop.core.CoreRead.Night.Block>): com.noop.core.CoreSleepEdit.Answer {
        val answer = withContext(Dispatchers.IO) { com.noop.core.CoreSleepEdit.deleteNight(blocks) }
        finishSleepChange("Sleep delete", blocks.size, "", answer)
        return answer
    }

    /**
     * Put back what the last retirement took out. The rows themselves are held by the core under [token];
     * the deletion markers are lifted here, because this platform is where they are kept.
     */
    suspend fun undoSleepRetirement(token: String,
                                    retired: List<com.noop.core.CoreSleepEdit.Retired>): Boolean {
        val answer = withContext(Dispatchers.IO) { com.noop.core.CoreSleepEdit.undo(token) }
        // The markers come off only once the rows are actually back. Lifting them first and then failing
        // leaves the worst of both: the night still deleted, and nothing left to stop the next analysis
        // pass re-detecting it with the detector's own bounds.
        if (answer.ok) {
            for (row in retired.filter { it.writesTombstone }) {
                runCatching { repository.allowSleepReDetection(row.deviceId, row.startTs) }
            }
        }
        ble.externalLog("Sleep undo: ${retired.size} block(s) — ${answer.outcome.raw}")
        if (answer.ok) {
            com.noop.core.CoreShadow.noteDataChanged()
            launchRescoreAfterEdit()
        }
        return answer.ok
    }

    /**
     * The half of a sleep change that is this platform's own: write the deletion markers the core asked
     * for, say in the strap log what was attempted and what came of it, and score the day again.
     *
     * The log line is written for EVERY attempt, the refusals included. A correction is a handful of taps
     * a week, so saying so costs nothing, and it is exactly what was missing when a tester reported that
     * editing a night did nothing at all: his log held not one word about it.
     */
    private suspend fun finishSleepChange(what: String, blocks: Int, window: String,
                                          answer: com.noop.core.CoreSleepEdit.Answer) {
        for (row in answer.retired.filter { it.writesTombstone }) {
            runCatching { repository.markSleepDismissed(row.deviceId, row.startTs, row.endTs) }
        }
        val detail = buildString {
            append("$what: $blocks block(s)")
            if (window.isNotEmpty()) append(", $window")
            append(if (answer.ok) " — saved" else " — refused: ${answer.outcome.raw}")
            // What the store observed, so a refusal names its cause (a database swapped by a restore, a row a
            // concurrent pass replaced, an SQLite error) instead of one word for all of them.
            answer.detail?.let { append(" ($it)") }
            if (answer.retired.isNotEmpty()) append(" (${answer.retired.size} retired)")
        }
        ble.externalLog(detail)
        if (answer.ok) {
            // The write happened inside the core, so nothing on this side has told the screens that the
            // store moved. Without this the correction lands in the database and the Sleep tab keeps
            // drawing the old night until something else happens to bump the revision — saved, and
            // apparently not, which is the shape this whole change is about. Found in the emulator; no
            // unit test reaches it.
            com.noop.core.CoreShadow.noteDataChanged()
            launchRescoreAfterEdit()
        }
    }

    private fun clockForLog(ts: Long): String =
        java.time.Instant.ofEpochSecond(ts).atZone(java.time.ZoneId.systemDefault())
            .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))

    /** Delete one sleep session, then re-score the affected day immediately so the dashboard aggregates
     *  recompute as if the misread night were never recorded — matching Swift SleepView's analyzeRecent()
     *  after deleteSleepSession. Swallows persist failures — the Sleep screen already removed it
     *  optimistically, so the day recomputes without the misread night either way. (#281) */
    suspend fun deleteSleepSession(session: com.noop.data.SleepSession) {
        runCatching { repository.deleteSleepSession(session) }
        launchRescoreAfterEdit()
    }

    /** Undo the most recent sleep delete (#65): restore the row into its ORIGINAL namespace, lift the
     *  tombstone, then re-score so the day recomputes WITH the night again, matching Swift SleepView's
     *  analyzeRecent() after undoDeleteSleepSession. Swallows persist failures. */
    suspend fun undoDeleteSleepSession(session: com.noop.data.SleepSession) {
        runCatching { repository.undoDeleteSleepSession(session) }
        launchRescoreAfterEdit()
    }

    /** Re-open one deliberately deleted sleep window (#515): remove its durable tombstone first, then
     *  immediately run the normal detector/scorer over the stored raw data. Unlike optimistic edits, this
     *  returns false when the marker could not be removed — rescoring while it is still present would keep
     *  suppressing the night and make a successful-looking button a no-op. */
    suspend fun recomputeDeletedSleep(marker: com.noop.data.DismissedSleep): Boolean {
        val cleared = runCatching {
            repository.allowSleepReDetection(marker.deviceId, marker.startTs)
        }.isSuccess
        if (!cleared) return false
        rescoreAfterEdit()
        return true
    }

    /** Hide an unwanted deleted-sleep row from the persistent recompute card while preserving its
     *  detector tombstone. This is deliberately separate from [recomputeDeletedSleep], which removes the
     *  tombstone and can therefore allow that mistaken sleep to return (#515). */
    suspend fun hideDeletedSleepWindow(marker: com.noop.data.DismissedSleep): Boolean =
        runCatching {
            repository.hideDeletedSleepWindow(marker.deviceId, marker.startTs)
        }.getOrDefault(false)

    /** Manually add a missed nap as its OWN session (#508) — staged from raw, written under the computed
     *  source with userEdited=true so the recompute guard keeps it and it's never folded into main sleep —
     *  then re-score the affected day immediately so the day's aggregates pick up the new session, matching
     *  Swift SleepView's analyzeRecent() after addManualNap. Swallows persist failures; the Sleep screen
     *  recomputes from the persisted rows on its next reload. */
    suspend fun addManualNap(startTs: Long, endTs: Long) {
        runCatching { repository.addManualNap(deviceId, startTs, endTs) }
        launchRescoreAfterEdit()
    }

    // --- On-device short-nap detection (PR #569 reimpl under NoopApp). Candidates are detected on the
    // offload hook (WhoopBleClient.maybeDetectNaps) and queued in NapStore; this is the review surface. ---

    /** Whether on-device nap detection is enabled (opt-in, default OFF). */
    val napDetectionEnabled: StateFlow<Boolean> get() = _napDetectionEnabled
    private val _napDetectionEnabled = MutableStateFlow(com.noop.analytics.NapPrefs.enabled(appContext))

    fun setNapDetectionEnabled(enabled: Boolean) {
        _napDetectionEnabled.value = enabled
        com.noop.analytics.NapPrefs.setEnabled(appContext, enabled)
    }

    private val napReviewActions = kotlinx.coroutines.sync.Mutex()

    /** Recheck when the review opens or analysis stores new sleep. */
    val pendingNaps = combine(com.noop.data.NapStore.observePending(appContext), com.noop.core.CoreShadow.dataRevision) { _, _ ->
        com.noop.core.CoreRead.open(appContext)
        com.noop.data.NapStore.refresh(appContext).pending
    }.flowOn(Dispatchers.IO).distinctUntilChanged()

    /** Recheck against recorded sleep before accepting, and keep the question if the write fails. */
    suspend fun acceptDetectedNap(candidate: com.noop.analytics.NapCandidate) = napReviewActions.withLock {
        withContext(Dispatchers.IO) {
            val store = com.noop.data.NapStore
            val current = store.refresh(appContext, store.idFor(candidate)).selected ?: return@withContext
            val saved = runCatching { repository.addManualNap(deviceId, current.start, current.end) }
                .onFailure { if (it is kotlin.coroutines.cancellation.CancellationException) throw it }
                .getOrDefault(false)
            if (saved) {
                store.remove(appContext, store.idFor(current))
                store.refresh(appContext)
                launchRescoreAfterEdit()
            }
        }
    }

    fun dismissDetectedNap(candidate: com.noop.analytics.NapCandidate) {
        viewModelScope.launch(Dispatchers.IO) {
            napReviewActions.withLock {
                val store = com.noop.data.NapStore
                store.dismiss(appContext, store.idFor(candidate))
            }
        }
    }

    /**
     * Re-score recent days right after an edit that changes them (a sleep edit / delete / add-nap, or a
     * manually-added workout — #598), so daily recovery + the
     * persisted sleep_performance recompute and [recentDays] (daysMergedFlow) republishes to Today the
     * same instant the Sleep tab updates — closing the up-to-15-min staleness where Charge / Rest on Today
     * disagreed with the Sleep tab after an edit (audit #2/#3/#4). The args are kept byte-identical to the
     * launch + 15-min analyze loop above (so a manual re-score and the loop produce the same scores);
     * mirrors Swift SleepView, which calls intelligence.analyzeRecent() after each edit. Best-effort —
     * a failure here just leaves the loop to catch up; never throws into the edit caller. CancellationException
     * is rethrown so a ViewModel teardown mid-edit isn't swallowed (matches the loop's #125 handling).
     */
    private suspend fun rescoreAfterEdit() {
        // The shared core scores the days. Until 2026-12-02 this called the Kotlin engine, which returns at once
        // while the core owns the scores, so an edited night kept its old figures (DX23876/noop#67). Passes asked
        // for in quick succession become one in the core (`AnalysisRuns`).
        withContext(Dispatchers.IO) {
            com.noop.core.CoreAnalysisMaintenance.rescore(appContext, repository, deviceId)
        }
    }

    /**
     * The same for a sleep change, without waiting for it: the pass takes seconds, and the undo offer and the closing
     * dialog must not stand behind it. The screens follow the data revision the pass raises when it is done.
     */
    private fun launchRescoreAfterEdit() {
        viewModelScope.launch {
            rescoreAfterEdit()
        }
    }

    /**
     * The whole merged daily history (Swift `Repository.days`): with the Lab switch on, the shared core's merge over
     * the days Room knows (parity plan 1.3), else Room's own. Room still names the range until its writes end.
     */
    suspend fun mergedDays(deviceId: String): List<com.noop.data.DailyMetric> = withContext(Dispatchers.IO) {
        val room = repository.daysMerged(deviceId)
        if (room.isEmpty() || !coreReadsReady()) room
        else com.noop.core.CoreDailyRows.rows(room.first().day, room.last().day, deviceId) ?: room
    }

    /**
     * The Lab switch (`CoreDailyRows.coreReads`), once the core's input lanes hold Room's rows: adopted first if
     * this process has not checked them yet, off while they are missing or wait for a repair, so the core's
     * imports never read as empty days or a short workout list.
     */
    private suspend fun coreReadsReady(): Boolean {
        if (!com.noop.core.CoreDailyRows.coreReads(appContext)) return false
        if (!com.noop.core.CoreInputLanes.ready) {
            runCatching { repository.ensureSharedJournalHydration() }
                .onFailure { if (it is kotlin.coroutines.cancellation.CancellationException) throw it }
        }
        return com.noop.core.CoreInputLanes.ready
    }

    /**
     * Drop the smoothing window and blank the hero number so a resume / re-attach shows "—" until a
     * genuinely fresh sample arrives, instead of republishing the stale pre-gap median. Called on
     * Live/Health screen entry (requestRealtimeHr 0->1), NOT on keep-alive re-arm, so steady-state
     * smoothing is untouched. Mirrors AppModel.resetSmoothing and the existing disconnect() clear.
     * Fixes #46 (HR jumped to a stale ~100 on reopen, then settled as fresh low samples refilled).
     */
    private fun resetSmoothing() {
        hrWindow.clear()
        _bpm.value = null
    }

    // MARK: - Strap controls (thin pass-throughs to the BLE client)

    fun connect(promoteService: Boolean = true) {
        // An explicit user-driven Connect must start the reconnect schedule fresh — never inherit a
        // backoff delay accumulated by a prior involuntary-reconnect loop (#48, iOS connect() parity).
        ble.resetReconnectBackoff()
        // A fresh user Connect also clears any lingering pairing-mode guidance + its refusal streak (#78),
        // so a hint from a previous attempt doesn't carry into the retry the user just kicked off. (Auto
        // reconnects deliberately don't, so the streak can accumulate to the threshold across drops.)
        ble.clearPairingHintForUserConnect()
        ble.connect(_selectedModel.value)
        // Keep the link alive when the app is closed, unless the user has opted out. Started from the
        // foreground (this is a user tap), so Android 12+'s background-start rule is satisfied.
        // Onboarding auto-connects before the user has finished setup and passes promoteService=false
        // so the persistent notification doesn't appear mid-flow; it promotes once on completion.
        if (promoteService && NoopPrefs.backgroundConnection(appContext)) {
            WhoopConnectionService.start(appContext)
        }
    }

    /** Promote the background service now if a strap is live and the user hasn't opted out — used by
     *  onboarding to defer the foreground notification until the flow completes. */
    fun promoteBackgroundConnectionIfActive() {
        if (!NoopPrefs.backgroundConnection(appContext)) return
        if (ble.state.value.connected || ble.state.value.bonded) {
            WhoopConnectionService.start(appContext)
        }
    }

    fun disconnect() {
        // User asked to disconnect: drop the foreground promotion first, then the link itself.
        WhoopConnectionService.stop(appContext)
        ble.disconnect()
        hrWindow.clear()
        _bpm.value = null
    }

    /** Restart the connected strap (user-initiated, confirmation-gated in DevicesScreen). Non-destructive —
     *  the strap keeps its data and re-advertises after boot; NOOP auto-reconnects. See WhoopBleClient.rebootStrap. */
    fun rebootStrap() = ble.rebootStrap()

    /** Send one WHOOP 4.0 reboot-probe candidate (Test Centre → Connection, 4.0 only). Confirmation-gated
     *  in DevicesScreen; finds the real 4.0 reboot frame when the production one is ignored (#235). */
    fun rebootProbe(variant: com.noop.protocol.RebootProbeVariant) = ble.rebootProbe(variant)

    /** #592 opcode probe: read-only GET_EXTENDED_BATTERY_INFO(98) with a full raw-response dump to the
     *  strap log. Confirmation-gated in DevicesScreen (Test Centre → Connection); settles the disputed
     *  battery-info opcode (98 vs an APK decompile's 87) from a normal strap-log export. */
    fun probeExtendedBatteryInfo() = ble.probeExtendedBatteryInfo()

    /** #592 probe result text (null until a reply lands; " waiting" sentinel while in flight). */
    val extendedBatteryProbe = ble.extendedBatteryProbe

    fun clearExtendedBatteryProbe() = ble.clearExtendedBatteryProbe()

    /** #690: read-only body-location/status probe (0x54). User-initiated, Test-Centre-gated in
     *  DevicesScreen; decodes revision/location/confidence/status to a diagnostic report + strap log.
     *  Never changes wear detection, sleep gating, or scoring. */
    fun probeBodyLocationAndStatus() = ble.probeBodyLocationAndStatus()

    /** #690 probe result text (null until a reply lands; waiting sentinel while in flight). */
    val bodyLocationProbe = ble.bodyLocationProbe

    fun clearBodyLocationProbe() = ble.clearBodyLocationProbe()

    /** Read-only battery-pack probe (cmd 151) — asks the strap for its pack's charge, serial and BT
     *  address. User-initiated, Test-Centre-gated in DevicesScreen; the decoded report goes to the
     *  dialog + strap log only, and feeds no live state. 5/MG only in practice (a 4.0 has no pack
     *  command), and whether a 5/MG answers at all is the hardware question being asked. */
    fun probeBatteryPackInfo() = ble.probeBatteryPackInfo()

    /** cmd-151 probe result text (null until a reply lands; waiting sentinel while in flight). */
    val batteryPackProbe = ble.batteryPackProbe

    /** #2338: the read-only advertising-name probe result, for the Settings strap-name section. */
    val advertisingNameProbe = ble.advertisingNameProbe

    fun clearBatteryPackProbe() = ble.clearBatteryPackProbe()

    /** #761: READ-ONLY feature-flag ENUMERATION probe (117 then repeated 118) — reads the flag NAMES the
     *  strap's own firmware knows and writes nothing (no SET_FF_VALUE, no value of any kind).
     *  User-initiated, Test-Centre-gated in DevicesScreen; the report goes to the dialog + strap log. */
    fun probeFeatureFlags() = ble.probeFeatureFlags()

    /** Stop an offload part-way through (#ABORT). Twin of Swift `AppModel`/`BLEManager.abortBackfill()`. */
    fun abortBackfill() = ble.abortBackfill()

    /** #761 probe report text (null until the walk finishes; waiting sentinel while it runs). */
    val featureFlagProbe = ble.featureFlagProbe

    fun clearFeatureFlagProbe() = ble.clearFeatureFlagProbe()

    /** #103: READ-ONLY device-config READ probe (GET_DEVICE_CONFIG_VALUE/121 + GET_FF_VALUE/128) — asks
     *  the strap for a config key's VALUE, the follow-up to #761's key-NAME enumeration. Writes nothing.
     *  User-initiated, Test-Centre-gated in DevicesScreen; the report goes to the dialog + strap log. */
    fun probeDeviceConfigValues() = ble.probeDeviceConfigValues()

    /** #103 probe report text (null until the plan finishes; waiting sentinel while it runs). */
    val deviceConfigProbe = ble.deviceConfigProbe

    fun clearDeviceConfigProbe() = ble.clearDeviceConfigProbe()

    /**
     * Flip the "keep connected in the background" preference (driven by Settings). Turning it on
     * while a strap is live promotes to the foreground immediately; turning it off drops the
     * foreground service (the connection stays up until the app is actually closed).
     */
    fun setBackgroundConnection(enabled: Boolean) {
        NoopPrefs.setBackgroundConnection(appContext, enabled)
        if (enabled) {
            if (ble.state.value.connected || ble.state.value.bonded) {
                WhoopConnectionService.start(appContext)
            }
        } else {
            WhoopConnectionService.stop(appContext)
        }
        // Continuous HRV capture is gated on background connection (it has nothing to stream over without
        // it), so a change here re-reconciles the keep-stream want: turning background off disarms the
        // continuous stream when no Live screen wants it; turning it back on re-arms it if the pref is on.
        ble.setKeepStreamForData(continuousHrvEffective())
    }

    /**
     * Flip "Continuous HRV capture" (driven by Settings → Strap). Persists the preference and pushes the
     * effective want to the BLE client so it takes effect immediately: turning it on while bonded +
     * backgrounded arms the dense realtime stream now; turning it off disarms it unless a Live screen
     * still wants it (the reconciler only sends the toggle on the false↔true edge). Gated on background
     * connection — it does nothing while that's off (there'd be no background link to stream over).
     */
    fun setContinuousHrv(enabled: Boolean) {
        NoopPrefs.setContinuousHrv(appContext, enabled)
        ble.setKeepStreamForData(continuousHrvEffective())
    }

    /**
     * Flip "Overnight only" for Continuous HRV capture (#927, driven by Settings → Strap). Persists the
     * preference and re-pushes the UNCHANGED keep-stream want, purely so the BLE reconciler re-derives
     * the window gate immediately: flipping it on outside the window disarms the stream now, flipping it
     * off re-arms it. The BLE client re-reads this preference at every arm site, so no stale value can
     * keep the stream armed outside the window between reconciles.
     */
    fun setContinuousHrvOvernight(enabled: Boolean) {
        NoopPrefs.setContinuousHrvOvernight(appContext, enabled)
        ble.setKeepStreamForData(continuousHrvEffective())
    }

    /**
     * Flip "Debug logging" (driven by Settings → Strap). Persists the preference and pushes it to the
     * live BLE client so it takes effect immediately. Default OFF: the strap log stays in the in-app
     * ring buffer (and the "Share strap log" export) but is not mirrored to logcat unless the user opts
     * in — so a normal user never writes the connection log to the system log. With it on, developers
     * can watch the connection live over `adb logcat -s WhoopBleClient`.
     */
    fun setDebugLogging(enabled: Boolean) {
        NoopPrefs.setDebugLogging(appContext, enabled)
        ble.debugLogcat = enabled
    }

    /** #polar-debug: toggle the Polar strap-identity diagnostic. Read live at connect by the strap source
     *  (via [SourceCoordinator]); no restart needed. Diagnostic-only — nothing gates behaviour on it. */
    fun setPolarDebugLogging(enabled: Boolean) {
        NoopPrefs.setPolarDebugLogging(appContext, enabled)
    }

    /** #1284 residual 3: toggle EXPERIMENTAL Oura 0x49-onset keying. Read live at persist by the Oura source
     *  (via [SourceCoordinator]); no restart needed. Off = the shipped end-anchored persist. */
    fun setOuraOnsetKeying(enabled: Boolean) {
        NoopPrefs.setOuraOnsetKeying(appContext, enabled)
    }

    /** Packed-notification A/B: toggle the EXPERIMENTAL `ff` SetNotification mask. Read by the Oura source
     *  once per connect (via [SourceCoordinator]), so it takes effect at the next connect, not the current one. */
    fun setOuraNotifyMaskFull(enabled: Boolean) {
        NoopPrefs.setOuraNotifyMaskFull(appContext, enabled)
    }

    /** #1121: toggle the opt-in rolling "detailed capture" strap-log file. Persisted so it survives a
     *  process kill (re-armed in [init] below). */
    fun setDetailedCapture(enabled: Boolean) {
        NoopPrefs.setDetailedCapture(appContext, enabled)
        ble.setDetailedCapture(enabled)
    }

    // --- Broadcast heart rate (NOOP acts as a standard BLE HR peripheral; gym kit reads the strap HR) ---
    //
    // OPT-IN, OFF BY DEFAULT, OFFLINE. When on, [HrBroadcaster] advertises the standard Heart Rate Service
    // (0x180D) and notifies 0x2A37 with each live strap HR, so a treadmill / Zwift / Peloton can read the
    // WHOOP HR NOOP receives. LOCAL Bluetooth only — nothing leaves the device. The broadcaster is a pure
    // CONSUMER of [ble.state].heartRate (fed in the state-collect loop in init); it never writes back into
    // the WHOOP path, so the strap connection and scoring can't regress.
    private val broadcaster = HrBroadcaster(appContext, log = { ble.externalLog(it) })

    private val _hrBroadcast = MutableStateFlow(NoopPrefs.hrBroadcast(appContext))
    /** Whether the "Broadcast heart rate" toggle is on. Default OFF. */
    val hrBroadcast: StateFlow<Boolean> = _hrBroadcast.asStateFlow()
    /** True while NOOP is actually advertising as an HR peripheral (radio on + permission granted). */
    val hrBroadcastAdvertising: StateFlow<Boolean> = broadcaster.advertising
    /** How many centrals (gym kit / apps) are subscribed to the broadcast right now. */
    val hrBroadcastSubscribers: StateFlow<Int> = broadcaster.subscriberCount
    /** A human-readable reason the broadcast can't run (Bluetooth off / no permission), or null. */
    val hrBroadcastStatus: StateFlow<String?> = broadcaster.statusNote

    init {
        // Re-broadcast the live strap HR whenever it changes, but only while the toggle is on. Kept as its
        // own collector so it's a clean pure-consumer of LiveState; [HrBroadcaster.update] itself no-ops
        // when broadcasting isn't wanted, so this is harmless when the toggle is off.
        viewModelScope.launch {
            ble.state.collect { state -> broadcaster.update(state.heartRate) }
        }
        // Resume broadcasting on launch if the user had it on (and the OS permission survives). If the
        // permission was revoked, [HrBroadcaster.start] degrades to a status note rather than crashing.
        if (_hrBroadcast.value) broadcaster.start()
    }

    /**
     * Flip "Broadcast heart rate" (driven by Data Sources). Persists the preference and starts/stops the
     * HR peripheral immediately. The Compose layer requests BLUETOOTH_ADVERTISE + BLUETOOTH_CONNECT before
     * calling this with `enabled = true` (Android 12+); if those aren't held, [HrBroadcaster.start]
     * surfaces a status note instead of broadcasting. Default OFF.
     */
    fun setHrBroadcast(enabled: Boolean) {
        _hrBroadcast.value = enabled
        NoopPrefs.setHrBroadcast(appContext, enabled)
        if (enabled) broadcaster.start() else broadcaster.stop()
    }

    // --- Health Connect periodic auto-sync (Samsung Health → Health Connect → NOOP) ---
    private val _hcAutoSync = MutableStateFlow(NoopPrefs.hcAutoSync(appContext))
    val hcAutoSync: StateFlow<Boolean> = _hcAutoSync.asStateFlow()
    private val _hcSyncHours = MutableStateFlow(NoopPrefs.hcSyncHours(appContext))
    val hcSyncHours: StateFlow<Int> = _hcSyncHours.asStateFlow()
    private val _hcLastSync = MutableStateFlow(NoopPrefs.hcLastSync(appContext))
    val hcLastSync: StateFlow<Long> = _hcLastSync.asStateFlow()

    /** Whether a Health Connect import is running ([syncHealthConnectIfStale], the pull gesture, a wearable pick). */
    private val _hcSyncing = MutableStateFlow(false)
    val hcSyncing: StateFlow<Boolean> = _hcSyncing.asStateFlow()
    private val _hcWriteback = MutableStateFlow(NoopPrefs.hcWriteback(appContext))
    val hcWriteback: StateFlow<Boolean> = _hcWriteback.asStateFlow()

    // Last writeback outcome (#660). Read from prefs (the writer persists it — including on the
    // background BLE path, which never touches this VM), so Data Sources shows a failing share
    // instead of a healthy-looking toggle. [refreshHcWritebackStatus] re-reads after each attempt.
    private val _hcWritebackStatus = MutableStateFlow(readHcWritebackStatus())
    val hcWritebackStatus: StateFlow<HcWritebackStatus> = _hcWritebackStatus.asStateFlow()
    private fun readHcWritebackStatus() = HcWritebackStatus(
        code = NoopPrefs.hcWritebackStatus(appContext),
        atMs = NoopPrefs.hcWritebackAt(appContext),
        written = NoopPrefs.hcWritebackWritten(appContext),
    )
    /** Re-read the persisted writeback outcome (a background BLE-path write updates prefs, not this VM). */
    fun refreshHcWritebackStatus() { _hcWritebackStatus.value = readHcWritebackStatus() }

    init {
        // On app open, catch up the Health Connect sync if it's overdue. This on-open import is the
        // ONLY auto-sync path: we deliberately skip a true-background worker — it needs a sensitive
        // background-health permission and is unreliable on Android 14+, and opening the app regularly
        // is enough for a personal health app.
        syncHealthConnectIfStale()

        // If a GPS workout is still tracking in the background (the screen was off and this VM was
        // recreated on reopen), rebuild its active-workout card from the process-level session. Placed
        // in THIS init — not the first one above — because it reads [workoutsController], which is declared
        // below the first init block and would still be null there (JVM field init order). (#215)
        workoutsController.rehydrateActiveGpsWorkout()
        // Then, if no GPS session claimed the card, rehydrate a NON-GPS manual workout from its durable
        // snapshot so an OS kill mid-session can still be ended + saved (#529). Order matters: a live GPS
        // session wins; the non-GPS path only fills in when no active workout is set yet.
        workoutsController.rehydrateActiveNonGpsWorkout()
    }

    /** Flip auto-sync. Persists and, on enable, kicks an immediate import; thereafter it catches up on
     *  app open via [syncHealthConnectIfStale]. */
    fun setHcAutoSync(enabled: Boolean) {
        _hcAutoSync.value = enabled
        NoopPrefs.setHcAutoSync(appContext, enabled)
        if (enabled) syncHealthConnectIfStale(force = true)
    }

    /** Change the sync interval (hours). Takes effect on the next on-open catch-up sync. */
    fun setHcSyncHours(hours: Int) {
        _hcSyncHours.value = hours
        NoopPrefs.setHcSyncHours(appContext, hours)
    }

    /** Disconnect Health Connect on its own, as iOS's "Disconnect Apple Health": stop reading and writing at once and
     *  give the permissions back, so nothing resumes at the next launch. Nothing stored is deleted, in NOOP or in Health
     *  Connect; connecting again asks for the permissions anew. Returns false when Android refused the revoke. */
    suspend fun disconnectHealthConnect(): Boolean {
        setHcAutoSync(false)
        setHcWriteback(false)
        return withContext(Dispatchers.IO) {
            runCatching { HealthConnectClient.getOrCreate(appContext).permissionController.revokeAllPermissions() }.isSuccess
        }
    }

    /** Flip Health Connect writeback (computed metrics → HC). Persists; the UI requests the write
     *  permissions and kicks the first write via [writebackHealthConnectNow]. While on, every 15-min
     *  recompute re-writes (idempotent — clientRecordId upserts). Default OFF. */
    fun setHcWriteback(enabled: Boolean) {
        _hcWriteback.value = enabled
        NoopPrefs.setHcWriteback(appContext, enabled)
    }

    /** One immediate writeback (permissions assumed granted — the UI gates on that). [everything] writes every
     *  record of the window, for the wearer's own requests; the post-workout write leaves it off and sends only
     *  what changed, mostly the new heart rate. */
    fun writebackHealthConnectNow(everything: Boolean = true) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                runCatching { HealthConnectWriter.write(appContext, repository, deviceId, everything = everything) }
            }
            refreshHcWritebackStatus()   // #660: surface the just-recorded outcome in Data Sources
        }
    }

    /**
     * Foreground catch-up import: when auto-sync is on and the last sync is older than the chosen
     * interval (or [force]), pull from Health Connect now. Health Connect background reads are
     * restricted, so opening the app is the guaranteed sync point. No-ops silently if Health Connect
     * is unavailable or its read permissions aren't granted (the UI requests them when enabling).
     */
    fun syncHealthConnectIfStale(force: Boolean = false) {
        if (!_hcAutoSync.value) return
        val intervalMs = _hcSyncHours.value.toLong() * 60 * 60 * 1000
        val last = _hcLastSync.value
        val now = System.currentTimeMillis()
        if (!force && last != 0L && now - last < intervalMs) return
        if (_hcSyncing.value) return
        // Issue 81: a catch-up that took the app down with it never recorded its sync, so every launch ran it
        // again and died again before the wearer could do anything. A run still marked as in flight at the next
        // catch-up died that way: automatic sync is switched off and the wearer starts the next one by hand.
        val flight = appContext.getSharedPreferences("noop_hc_catchup", android.content.Context.MODE_PRIVATE)
        if (!force && flight.getBoolean("in_flight", false)) {
            flight.edit().putBoolean("in_flight", false).commit()
            setHcAutoSync(false)
            return
        }
        viewModelScope.launch {
            flight.edit().putBoolean("in_flight", true).commit()
            try {
                runHealthConnectImport()
            } finally {
                flight.edit().putBoolean("in_flight", false).commit()
            }
        }
    }

    /** When today's steps were last topped up ([topUpTodaySteps]); in memory, so a cold start always asks. */
    private var stepsToppedUpAt: Long? = null

    /**
     * Today's Health Connect steps when the app comes to the foreground. An import is a snapshot and the catch-up
     * runs every twelve hours by default, so without this the day's count stands still between two imports. The
     * classic Today did it on every visit; the call went with that screen on 2026-12-08. One small read, at most
     * every five minutes, never beside an import, and only where the steps permission is granted.
     */
    fun topUpTodaySteps() {
        if (_hcSyncing.value) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (stepsToppedUpAt?.let { now - it < 5 * 60_000L } == true) return
        stepsToppedUpAt = now
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { HealthConnectImporter.refreshTodaySteps(appContext, repository) }
        }
    }

    /**
     * The wearer picked another wearable in Health Connect ([com.noop.core.WearableSourcePrefs]): its last four
     * months are read again, the window the core clears from the wearable read before (`HealthWearableSource`).
     * The iPhone twin re-reads 120 days on the same pick.
     */
    fun pickWearable(key: String) {
        com.noop.core.WearableSourcePrefs.setPreferred(appContext, key)
        viewModelScope.launch { runHealthConnectImport(months = 4) }
    }

    // MARK: - "Fetch now" from every connected source (the pull gesture)

    /** When each source was last asked, so the core's floor can hold off a drumbeat of pulls. In memory:
     *  a restart is allowed to ask again straight away. */
    private val lastAskedBySource = java.util.concurrent.ConcurrentHashMap<CoreSourceRefresh.Source, Long>()

    /** The services a pull could ask, re-read when a screen resumes; the strap is read live beside it. */
    private val _refreshServices = MutableStateFlow<Set<CoreSourceRefresh.Source>>(emptySet())
    val refreshServices: StateFlow<Set<CoreSourceRefresh.Source>> = _refreshServices.asStateFlow()

    /** Which services are connected right now. The permission read is IO, so this is not asked from a
     *  composable's gesture check; the screens read [refreshServices]. */
    fun refreshConnectedServices() {
        viewModelScope.launch {
            val found = withContext(Dispatchers.IO) {
                buildSet {
                    val healthReady = HealthConnectImporter.sdkStatus(appContext) == HealthConnectClient.SDK_AVAILABLE &&
                        runCatching {
                            val granted = HealthConnectImporter.client(appContext)
                                .permissionController.getGrantedPermissions()
                            HealthConnectImporter.anySelectedGranted(
                                HealthConnectImporter.selectedTypes(appContext), granted)
                        }.getOrDefault(false)
                    if (healthReady) add(CoreSourceRefresh.Source.HEALTH)
                    if (runCatching { CoreHevyImport.connected(appContext) }.getOrDefault(false)) {
                        add(CoreSourceRefresh.Source.HEVY)
                    }
                }
            }
            _refreshServices.value = found
        }
    }

    /**
     * What a pull does: ask every connected source that the core says may be asked, side by side, and
     * answer with the one line the core forms from what they brought.
     *
     * [strapReady] comes from the screen, which reads the live connection state; the strap is asked but
     * never decides the line, because an offload runs for minutes behind its own progress.
     */
    suspend fun refreshConnectedSources(strapReady: Boolean): CoreSourceRefresh.Verdict? {
        // #91: a pull to refresh is where the cache was seen to grow, so it is checked here as well as at launch.
        withContext(Dispatchers.IO) { runCatching { com.noop.storage.CacheJanitor.run(getApplication()) } }
        val connected = buildSet {
            addAll(_refreshServices.value)
            if (strapReady) add(CoreSourceRefresh.Source.STRAP)
        }
        val now = System.currentTimeMillis() / 1000L
        val askable = withContext(Dispatchers.IO) { CoreSourceRefresh.askable(connected, lastAskedBySource.toMap(), now) }
        val names = { set: Set<CoreSourceRefresh.Source> ->
            if (set.isEmpty()) "none" else set.map { it.raw }.sorted().joinToString(",")
        }
        if (askable.isEmpty()) {
            ble.logPull("Pull: connected ${names(connected)} — asked none")
            // Null says nothing at all, and `None` says no source is connected. Those are two different
            // facts and the floor produces the first: a second pull within thirty seconds must not tell
            // a wearer with three connected sources that they have none.
            if (connected.isNotEmpty()) return null
            // A strap that is paired and only out of reach is a source: "no source is connected" read as if it
            // had been lost, right after opening the app while the link was still coming up.
            return if (strapPaired()) CoreSourceRefresh.Verdict.StrapNotReady else CoreSourceRefresh.Verdict.None
        }
        for (source in askable) lastAskedBySource[source] = now

        // Null is a source left OUT of the line, not one that brought nothing: a source that is not set
        // up, or whose key the service itself rejects, is a matter for Data Sources, and naming it on
        // every pull is a complaint about something the wearer does not use (owner, 2026-11-22). The
        // iPhone draws the same distinction in `ForgeConnectedRefresh.Outcome.notAvailable`.
        val answers = kotlinx.coroutines.coroutineScope {
            askable.map { source ->
                async {
                    when (source) {
                        CoreSourceRefresh.Source.HEALTH -> when (val outcome = runHealthConnectImport(months = 1)) {
                            is HcImportOutcome.Done -> {
                                if (!outcome.succeeded) {
                                    ble.logPull("Pull: health declined — ${outcome.message}")
                                }
                                CoreSourceRefresh.Answer(source, brought = outcome.brought,
                                                         failed = !outcome.succeeded)
                            }
                            // An import already under way is the same fetch, a moment earlier.
                            HcImportOutcome.Busy -> CoreSourceRefresh.Answer(source, brought = null)
                            // Health Connect is missing, or no selected type is granted. Not a failure
                            // and not an answer: this source should not have been asked at all.
                            else -> {
                                ble.logPull("Pull: health declined — ${outcome.javaClass.simpleName}")
                                null
                            }
                        }
                        CoreSourceRefresh.Source.HEVY -> {
                            val status = runCatching { CoreHevyImport.sync(appContext) }.getOrNull()
                            val error = if (status == null) "storeUnavailable" else status.error
                            if (error != null) ble.logPull("Pull: hevy declined — $error")
                            when (error) {
                                null -> CoreSourceRefresh.Answer(
                                    source, brought = (status?.stored ?: 0) + (status?.updated ?: 0))
                                // A run already under way is the same fetch, a moment earlier.
                                "busy" -> CoreSourceRefresh.Answer(source, brought = null)
                                // No key, a key Hevy rejects, or an account its API does not serve.
                                // None of these is "could not be reached", and none changes between
                                // two pulls; the reason is already stated in Data Sources.
                                "notConnected", "unauthorized", "notPro" -> null
                                else -> CoreSourceRefresh.Answer(source, brought = 0, failed = true)
                            }
                        }
                        // Asked, not awaited: its own progress carries it to the end.
                        CoreSourceRefresh.Source.STRAP -> {
                            ble.syncNow()
                            CoreSourceRefresh.Answer(source)
                        }
                    }
                }
            }.mapNotNull { it.await() }
        }
        if (answers.any { (it.brought ?: 0) > 0 }) {
            com.noop.core.CoreShadow.noteDataChanged()
            // Not awaited (#98): the re-score waits for the core's whole queued daily pass, and the pull's
            // "Fetching…" card stayed until it ended, often long after the import was done. The verdict is about
            // what was fetched, so it answers now and the scores follow on their own.
            launchRescoreAfterEdit()
        }
        val verdict = withContext(Dispatchers.IO) { CoreSourceRefresh.verdict(answers) }
        ble.logPull("Pull: asked ${names(askable)} — ${describePull(verdict)}")
        // The core answers `None` when only the strap ran, or when every service was left out: a line
        // promising freshness the offload has not delivered yet would be a claim nobody made.
        return verdict.takeUnless { it is CoreSourceRefresh.Verdict.None }
    }

    /** Whether the device in use is a strap that has been paired. The seeded row carries no address until then. */
    private suspend fun strapPaired(): Boolean =
        runCatching { noopApp.deviceRegistry.all() }.getOrDefault(emptyList())
            .firstOrNull { it.status == com.noop.data.DeviceStatus.active.name }
            ?.let { com.noop.ble.SourceIdentity.isWhoop(it) && !it.peripheralId.isNullOrBlank() } ?: false

    /** The pull's verdict for the strap log, in the same words the iPhone writes. */
    private fun describePull(verdict: CoreSourceRefresh.Verdict): String = when (verdict) {
        CoreSourceRefresh.Verdict.None -> "nothing to say"
        is CoreSourceRefresh.Verdict.UpToDate -> "up to date"
        CoreSourceRefresh.Verdict.Refreshed -> "refreshed"
        CoreSourceRefresh.Verdict.StrapAsked -> "strap asked"
        CoreSourceRefresh.Verdict.StrapNotReady -> "strap not ready"
        is CoreSourceRefresh.Verdict.Brought -> "brought ${verdict.total}"
        is CoreSourceRefresh.Verdict.Partial ->
            "partial, failed ${verdict.failed.joinToString(",") { it.raw }}, brought ${verdict.brought}"
    }

    private sealed interface HcImportOutcome {
        data object Unavailable : HcImportOutcome
        data object NotGranted : HcImportOutcome
        /** Another import is running: the same fetch, already under way. */
        data object Busy : HcImportOutcome
        data class Done(val message: String, val succeeded: Boolean, val brought: Int = 0) : HcImportOutcome
    }

    /**
     * The one Health Connect import both the catch-up and an import asked for by hand run; records the
     * last sync on success.
     *
     * [months] is how far back to read: null leaves the wearer's chosen depth, which the catch-up wants.
     * A pull passes 1, because what someone just finished is always in the current month and a pull must
     * not start a run of minutes over a year of history.
     */
    private suspend fun runHealthConnectImport(months: Long? = null): HcImportOutcome {
        // One import at a time, whoever started it. A run that does not hold the slot must not end it either: its
        // `end` cleared the progress of the import that was running (DX23876/noop#72).
        if (!com.noop.ingest.ImportProgress.claim()) return HcImportOutcome.Busy
        _hcSyncing.value = true
        try {
            val outcome = withContext(Dispatchers.IO) {
                if (HealthConnectImporter.sdkStatus(appContext) != HealthConnectClient.SDK_AVAILABLE) {
                    return@withContext HcImportOutcome.Unavailable
                }
                val granted = runCatching {
                    HealthConnectImporter.client(appContext).permissionController.getGrantedPermissions()
                }.getOrDefault(emptySet())
                // Partial permissions are fine (#150): import as long as at least one selected type is granted.
                if (!HealthConnectImporter.anySelectedGranted(HealthConnectImporter.selectedTypes(appContext), granted)) {
                    return@withContext HcImportOutcome.NotGranted
                }
                // Pass the profile height so the importer can derive BMI (Health Connect has no BMI record).
                runCatching {
                    HealthConnectImporter.importAll(appContext, repository, profileStore.heightCm,
                                                    months = months)
                }
                    .fold({ HcImportOutcome.Done(it.message, succeeded = !it.failed,
                                                 brought = it.counts.values.sum()) },
                          { HcImportOutcome.Done(it.message ?: "Health Connect import failed", succeeded = false) })
            }
            if (outcome is HcImportOutcome.Done && outcome.succeeded) {
                val t = System.currentTimeMillis()
                NoopPrefs.setHcLastSync(appContext, t)
                _hcLastSync.value = t
            }
            return outcome
        } finally {
            // The importer begins its progress and leaves ending it to the caller, who holds the slot.
            com.noop.ingest.ImportProgress.end(appContext)
            _hcSyncing.value = false
        }
    }

    /** How many screens currently want the live HR stream (Live, Health Monitor, …). The stream stays
     *  on while ANY of them is visible, so navigating between them doesn't stop it (issue #18: leaving
     *  Live sent TOGGLE_REALTIME_HR=0, leaving Health Monitor with a frozen value). */
    private var realtimeWanters = 0

    /** A screen that shows live HR appeared. Arms the realtime stream on the 0→1 transition, and
     *  blanks the stale smoothing window so a resume shows "—" until a fresh sample lands (#46).
     *  Guarded on 0→1 so a second concurrent HR screen doesn't re-clear an already-live window. */
    fun requestRealtimeHr() {
        if (realtimeWanters++ == 0) {
            resetSmoothing()
            ble.startRealtime()
        }
        com.noop.tiles.LiveHeartRateTileHold.screens = realtimeWanters
    }

    /** A live-HR screen went away. Stops the realtime stream only when the last one leaves, and not while the
     *  Quick Settings tile holds it (`LiveHeartRateTileHold`). */
    fun releaseRealtimeHr() {
        realtimeWanters = (realtimeWanters - 1).coerceAtLeast(0)
        com.noop.tiles.LiveHeartRateTileHold.screens = realtimeWanters
        if (realtimeWanters == 0 && !com.noop.tiles.LiveHeartRateTileHold.held) ble.stopRealtime()
    }

    /** Refresh the battery reading. Reads the standard 0x2A19 characteristic (works on 5/MG, where the
     *  proprietary command is dropped) and also fires the legacy command on WHOOP 4. */
    fun getBattery() = ble.refreshBattery()

    /**
     * User-initiated "Sync now": kick a historical offload on demand (#93). A thin pass-through to the
     * BLE client's gated [WhoopBleClient.syncNow], which forwards to the same connected+bonded+
     * not-already-backfilling guard the auto-kick and 900s periodic timer use — so it's a safe no-op
     * when the strap isn't ready or a session is already running. Progress is unknowable from the
     * protocol, so the UI shows an indeterminate indicator + live.syncChunksThisSession, never a percent. */
    fun syncNow() = ble.syncNow()

    /** The not-ready Fitness Age card's refresh button: runs the core's pass now (the Kotlin recompute it once ran
     *  is gone, decisions 2026-12-17) and reports whether a Fitness Age is stored afterwards, so the card's
     *  "updated" or "not enough wear" is the store's answer, not a guess. */
    fun refreshFitnessAgeNow(onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            runCatching { rescoreAfterEdit() }
                .onFailure { if (it is kotlin.coroutines.cancellation.CancellationException) throw it }
            val stored = withContext(Dispatchers.IO) {
                runCatching { repository.latestMetricComputedUnion(activeStrapId, "fitness_age") != null }
                    .getOrDefault(false)
            }
            onResult(stored)
        }
    }

    // --- Smart alarm (persisted; arms the strap's firmware alarm). Port of macOS BehaviorStore +
    // AppModel.applySmartAlarm. The previous Android UI was a non-persisted mock-up (issue #51).
    // NOTE: the _smartAlarm* state fields are declared ABOVE the init block (next to _illnessWatchEnabled)
    // so the init bond-collector can't read them before they're initialized (#84). ---

    fun setSmartAlarmEnabled(enabled: Boolean) {
        _smartAlarmEnabled.value = enabled
        NoopPrefs.setSmartAlarmEnabled(appContext, enabled)
        reconcileStrapAlarm()
    }

    /** The wearer's yes to the 5.0/MG strap alarm, given beside the alarm itself; it is sent to the strap at once. */
    fun allowWhoop5StrapAlarm() {
        com.noop.ble.PuffinExperiment.from(appContext).isEnabled = true
        reconcileStrapAlarm()
    }

    fun setSmartAlarmMinutes(minutes: Int) {
        _smartAlarmMinutes.value = minutes.coerceIn(0, 24 * 60 - 1)
        NoopPrefs.setSmartAlarmMinutes(appContext, _smartAlarmMinutes.value)
        reconcileStrapAlarm()
    }

    /** Turn "use the phone's alarm" on or off. On reads the phone's next alarm first; both re-arm the strap. */
    fun setSmartAlarmFollowsPhone(on: Boolean) {
        _smartAlarmFollowsPhone.value = on
        NoopPrefs.setSmartAlarmFollowsPhone(appContext, on)
        if (on) refreshFollowedPhoneAlarm() else reconcileStrapAlarm()
    }

    /** Read the phone's next alarm again (the Alarms screen on open, the setting switched on); re-arms when it changed. */
    fun refreshFollowedPhoneAlarm() {
        viewModelScope.launch {
            val kept = withContext(Dispatchers.IO) { SystemAlarmFollower.refresh(appContext) }
            _followedPhoneAlarmEpochSec.value = kept
            reconcileStrapAlarm()
        }
    }

    /**
     * The strap alarm's next buzz and where its time came from: the ONE resolver the arming below and the Alarms screen
     * read, so the screen cannot name another moment than the strap is given. The decision (which time wins, nothing
     * when following and the phone has no alarm) is the core's `PhoneAlarmFollow.plan`. Waits for the core: call it
     * off the main thread.
     */
    fun strapAlarmPlan(nowMs: Long = System.currentTimeMillis()): CoreAlarm.Plan =
        resolveStrapAlarm(
            enabled = _smartAlarmEnabled.value, follows = _smartAlarmFollowsPhone.value, minutes = _smartAlarmMinutes.value,
            weekdays = _smartAlarmWeekdays.value, overrides = _smartAlarmDayOverrides.value,
            followedPhoneSec = _followedPhoneAlarmEpochSec.value, nowMs = nowMs,
        )

    /** Set which weekdays the strap alarm fires on (Calendar.DAY_OF_WEEK 1=Sun…7=Sat; empty = every
     *  day). Re-arms so the change takes effect immediately. Mirrors macOS (#539). */
    fun setSmartAlarmWeekdays(days: Set<Int>) {
        val clean = days.filter { it in 1..7 }.toSet()
        _smartAlarmWeekdays.value = clean
        NoopPrefs.setSmartAlarmWeekdays(appContext, clean)
        reconcileStrapAlarm()
    }

    /** Set a per-weekday wake-time override (#554 reimpl). [minutes] = null clears the override for [dow]
     *  (that day falls back to the default time). Persists + re-arms immediately so the next occurrence
     *  uses the new time. */
    fun setSmartAlarmDayOverride(dow: Int, minutes: Int?) {
        if (dow !in 1..7) return
        val next = _smartAlarmDayOverrides.value.toMutableMap()
        if (minutes == null) next.remove(dow) else next[dow] = minutes.coerceIn(0, 24 * 60 - 1)
        _smartAlarmDayOverrides.value = next
        NoopPrefs.setSmartAlarmDayOverrides(appContext, next)
        reconcileStrapAlarm()
    }

    // --- PHONE smart alarm (#207). The setters persist + (re)arm the GUARANTEED OS alarm via
    // [SmartAlarmScheduler]: scheduling the hard deadline FIRST, before any smart logic exists, so the
    // fallback is in place the instant the alarm is enabled. Whether the strap is connected is
    // irrelevant — that's the whole point. The exact-alarm permission is requested by the UI before
    // these are called on a fresh enable; if it's somehow missing, arm() returns null and the UI shows
    // the permission prompt. ---

    /** Enable/disable the phone smart alarm. Enabling arms the guaranteed hard-deadline alarm now;
     *  disabling cancels it. Returns false if exact alarms aren't permitted (the UI then routes the
     *  user to grant the permission and re-tries). */
    fun setPhoneAlarmEnabled(enabled: Boolean): Boolean {
        if (enabled && !SmartAlarmScheduler.canScheduleExact(appContext)) return false
        phoneAlarmStore.enabled = enabled
        _phoneAlarmEnabled.value = enabled
        if (enabled) SmartAlarmScheduler.arm(appContext, phoneAlarmStore)
        else SmartAlarmScheduler.cancel(appContext, phoneAlarmStore)
        return true
    }

    /** Change the earliest wake time (minutes since midnight). Re-arms while enabled so the new
     *  window takes effect immediately. */
    fun setPhoneAlarmTargetMinutes(minutes: Int) {
        phoneAlarmStore.targetMinutes = minutes
        _phoneAlarmTargetMinutes.value = phoneAlarmStore.targetMinutes
        if (phoneAlarmStore.enabled) SmartAlarmScheduler.arm(appContext, phoneAlarmStore)
        // The wind-down nudge is derived from the wake time, so keep it in step.
        if (windDownStore.enabled) WindDownScheduler.schedule(
            appContext, windDownStore, phoneAlarmStore.targetMinutes, phoneAlarmStore.targetOverrides,
        )
        // #536: re-arm the strap at the new earliest time when "Buzz WHOOP 4" is on. Routed through the
        // single reconciler so it can't clobber a smart-alarm the user still has on (#5).
        reconcileStrapAlarm()
    }

    /**
     * #1858: set or clear ONE weekday's wake-time override for the phone alarm.
     *
     * `null` clears, so a day can go back to following the single time without a second control. Re-arms
     * afterwards for the same reason every other alarm edit does: the scheduled deadline is computed from
     * these values, so leaving it stale would keep waking the user at the old time until something else
     * happened to re-arm. Mirrors `setSmartAlarmDayOverride` for the strap.
     */
    fun setPhoneAlarmDayOverride(dayOfWeek: Int, minutes: Int?) {
        val next = phoneAlarmStore.targetOverrides.toMutableMap()
        if (minutes == null) next.remove(dayOfWeek) else next[dayOfWeek] = minutes
        phoneAlarmStore.targetOverrides = next
        _phoneAlarmDayOverrides.value = phoneAlarmStore.targetOverrides
        if (phoneAlarmStore.enabled) SmartAlarmScheduler.arm(appContext, phoneAlarmStore)
        // The strap-buzz companion derives its buzz time FROM the phone alarm, so an override that moves a
        // wake time has to move the buzz with it. `setPhoneAlarmWeekdays` already reconciles for exactly
        // this reason; omitting it here would leave the strap armed for the old time until some unrelated
        // edit happened to reconcile — a strap buzzing at the wrong hour being worse than one not buzzing.
        reconcileStrapAlarm()
        // The wind-down nudge is anchored to the wake time this just moved, so it has to move too —
        // Apple's WindDownNudge has fanned out per-day since #554. Without this the reminder keeps
        // pointing at the old wake on exactly the day the user changed.
        if (windDownStore.enabled) {
            WindDownScheduler.schedule(
                appContext, windDownStore, phoneAlarmStore.targetMinutes, phoneAlarmStore.targetOverrides,
            )
        }
    }

    /** Set the days the phone alarm fires on. EMPTY = every day (see [SmartAlarmStore.weekdays]).
     *
     *  Re-arms while enabled so deselecting today's day moves the alarm to the next selected one
     *  immediately, rather than at the next fire. Also reconciles the strap: "Buzz WHOOP 4" arms the
     *  band at THIS alarm's time, so a day switched off here must not leave the strap buzzing on it. */
    fun setPhoneAlarmWeekdays(days: Set<Int>) {
        phoneAlarmStore.weekdays = days
        _phoneAlarmWeekdays.value = phoneAlarmStore.weekdays
        if (phoneAlarmStore.enabled) SmartAlarmScheduler.arm(appContext, phoneAlarmStore)
        reconcileStrapAlarm()
    }

    /** Toggle the "Buzz WHOOP 4/5" companion (#536). Routes through the single strap-alarm reconciler so
     *  enabling/disabling it never clobbers a smart wake-alarm sharing the one firmware slot (#5): on the
     *  reconcile re-evaluates BOTH flags and arms the earliest, off it re-evaluates and keeps the slot for
     *  the smart alarm if that's still on. */
    fun setBuzzWhoop4Enabled(enabled: Boolean) {
        _buzzWhoop4Enabled.value = enabled
        NoopPrefs.setBuzzWhoop4WithAlarm(appContext, enabled)
        reconcileStrapAlarm()
    }

    /** Change the window length (minutes after the target the hard deadline sits). Re-arms while
     *  enabled. */
    fun setPhoneAlarmWindowMinutes(minutes: Int) {
        phoneAlarmStore.windowMinutes = minutes
        _phoneAlarmWindowMinutes.value = phoneAlarmStore.windowMinutes
        if (phoneAlarmStore.enabled) SmartAlarmScheduler.arm(appContext, phoneAlarmStore)
    }

    /** Whether the OS will honour an exact alarm right now (API 31+ gates it behind a permission). */
    fun canScheduleExactAlarms(): Boolean = SmartAlarmScheduler.canScheduleExact(appContext)

    /** Enable/disable the evening wind-down nudge. Schedules the daily inexact reminder from the
     *  current earliest wake time, or cancels it. */
    fun setWindDownEnabled(enabled: Boolean) {
        windDownStore.enabled = enabled
        _windDownEnabled.value = enabled
        if (enabled) WindDownScheduler.schedule(
            appContext, windDownStore, phoneAlarmStore.targetMinutes, phoneAlarmStore.targetOverrides,
        )
        else WindDownScheduler.cancel(appContext)
    }

    // --- Illness watch (opt-out; the evaluation itself is the core's one illness reading).
    // State lives next to _healthAlert above (declaration-order constraint); setter here with
    // the other settings mutators. ---
    fun setIllnessWatchEnabled(enabled: Boolean) {
        _illnessWatchEnabled.value = enabled
        NoopPrefs.setIllnessWatch(appContext, enabled)
        // Recompute now — the recentDays collector only fires on data changes.
        val days = recentDays.value
        viewModelScope.launch {
            _healthAlert.value = illnessAlertMessage(days)
            // Reported like any other evaluation, because the persisted edge (#2586) is only correct if
            // EVERY change of state reaches it. Switching the watch off while an alert was raised used to
            // clear the banner here and leave the stored flag raised, so the next genuine transition —
            // possibly months later, after switching the watch back on — would be read as "already raised"
            // and silently suppressed.
            if (days.size >= 14) {
                val alert = _healthAlert.value
                kotlinx.coroutines.withContext(Dispatchers.IO) { IllnessAlertNotifier.onEvaluated(appContext, alert) }
            }
        }
    }

    /**
     * The early-warning banner's text from the core's one illness reading (`CoreIllness.read`), or null when the
     * watch is off, the history is short or the day is not today's, or the level is neither raised nor already
     * unwell. A level the cycle lowered says so ("probably your cycle"), as the card and the iPhone do.
     */
    private suspend fun illnessAlertMessage(days: List<DailyMetric>): String? {
        if (!_illnessWatchEnabled.value || _today.value == null || days.size < 14 ||
            days.lastOrNull()?.day != _today.value?.day) return null
        val text = kotlinx.coroutines.withContext(Dispatchers.IO) {
            com.noop.core.CoreIllness.alertMessage(appContext, days)
        } ?: return null
        return IllnessAlertNotifier.withWindow(appContext, text, days)
    }

    /** #hide-cycle: hide/show the cycle-awareness offer. Hiding also stops active tracking, so "hidden"
     *  means fully gone; showing re-offers it. Reversible. Twin of the iOS Automations master toggle. */
    fun setCycleAwarenessHidden(hidden: Boolean) {
        _cycleAwarenessHidden.value = hidden
        NoopPrefs.setCycleAwarenessHidden(appContext, hidden)
        if (hidden && _cycleTrackingEnabled.value) setCycleTrackingEnabled(false)
    }

    /** Flip cycle awareness (v5 skin-temp suite). Persists and recomputes the v5 signals immediately so
     *  the Health hub's Cycle card flips between its opt-in card and the live result without a data change. */
    fun setCycleTrackingEnabled(enabled: Boolean) {
        _cycleTrackingEnabled.value = enabled
        NoopPrefs.setCycleTracking(appContext, enabled)
        // Launched, like the sibling toggles, because the bins may need a store read before this snapshot
        // is safe to publish — evaluating straight off an empty cache is what erased `bodyClock`.
        viewModelScope.launch {
            val days = recentDays.value
            val bins = freshCircadianBins()
            runCatching {
                _v5Signals.value = v5Snapshot(days, bins.first, bins.second)
            }
        }
    }

    /** #103: Flip the SpO₂ candidate display toggle. Persists and immediately re-scores so the @82
     *  candidate is computed and persisted on this flip — without this the user waits up to 15 min
     *  for the next analyze loop, and the Blood Oxygen tile stays blank in the meantime. Mirrors the
     *  iOS SettingsView `.onChangeCompat` → `analyzeRecent()` pattern. */
    fun setSpo2CandidateDisplay(enabled: Boolean) {
        NoopPrefs.setSpo2CandidateDisplay(appContext, enabled)
        viewModelScope.launch { rescoreAfterEdit() }
    }

    /**
     * Lab: rated strength sessions add to Effort (#2438). As on iOS the flip scores the whole history again in the
     * core, unchanged days reused, so a store imported from an iPhone moves too, not only the last three weeks.
     */
    fun setEffortStrengthBonus(enabled: Boolean) {
        com.noop.core.CoreFeatures.setEffortStrengthBonus(appContext, enabled)
        rescoreHistoryReusingUnchangedDays()
    }

    /** Lab "Blood oxygen on a WHOOP 4.0" (#2945): the 4.0's unconfirmed candidate reaches the tile, as on iOS. The
     *  flip rescores the history with unchanged days reused; the value is never written to Health Connect. */
    fun setWhoop4Spo2Candidate(enabled: Boolean) {
        NoopPrefs.setWhoop4Spo2Candidate(appContext, enabled)
        rescoreHistoryReusingUnchangedDays()
    }

    /** One core pass over the whole history, reusing the days whose inputs did not move (a Lab switch flip). */
    private fun rescoreHistoryReusingUnchangedDays() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                com.noop.core.CoreShadow.ensureStarted(appContext, deviceId)
                val experiment = PuffinExperiment.from(appContext)
                val profile = currentProfile()
                com.noop.core.CoreShadow.analyze(
                    profile.age.toInt(), profile.sex, profile.weightKg, profile.heightCm,
                    profileStore.hrMaxOverride, effortBanister = false,
                    sleepStagerV2 = experiment.experimentalSleepV2,
                    motionAwareWake = experiment.motionAwareWake,
                    deepHrvWindow = UnitPrefs.hrvWindow(appContext) == HrvWindow.DEEP_SLEEP,
                    dayCycleMode = NoopPrefs.dayCycleMode(appContext).persistedValue,
                    healthspan = com.noop.core.CoreFeatures.healthspan(appContext),
                    rhythmAge = com.noop.core.CoreFeatures.rhythmAge(appContext),
                    extras = com.noop.core.CoreShadow.extras(appContext, profileStore,
                        dismissedSleep = repository.dismissedSleeps(deviceId).map { it.startTs to it.endTs },
                        dismissedWorkouts = repository.dismissedDetectedUnion(deviceId).map { it.startTs to it.endTs },
                        spo2CandidateDisplay = NoopPrefs.spo2CandidateDisplay(appContext),
                        historyRescore = true))
                com.noop.core.CoreShadow.awaitQueuedAnalysis()
            }
        }
    }

    /** Lab "Sleep stages (test)": stage V2-family nights with [recipe] and restage the whole history, as iOS does on
     *  the flip; the recipe re-keys every day, so nothing is reused. */
    fun setSleepStagingRecipe(recipe: String) {
        PuffinExperiment.from(appContext).sleepStagingRecipe = recipe
        NoopPrefs.setAnalyzeWatermark(appContext, "")
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                com.noop.core.CoreShadow.ensureStarted(appContext, deviceId)
                val experiment = PuffinExperiment.from(appContext)
                val profile = currentProfile()
                com.noop.core.CoreShadow.analyze(
                    profile.age.toInt(), profile.sex, profile.weightKg, profile.heightCm,
                    profileStore.hrMaxOverride, effortBanister = false,
                    sleepStagerV2 = experiment.experimentalSleepV2,
                    motionAwareWake = experiment.motionAwareWake,
                    deepHrvWindow = UnitPrefs.hrvWindow(appContext) == HrvWindow.DEEP_SLEEP,
                    dayCycleMode = NoopPrefs.dayCycleMode(appContext).persistedValue,
                    healthspan = com.noop.core.CoreFeatures.healthspan(appContext),
                    rhythmAge = com.noop.core.CoreFeatures.rhythmAge(appContext),
                    extras = com.noop.core.CoreShadow.extras(appContext, profileStore,
                        dismissedSleep = repository.dismissedSleeps(deviceId).map { it.startTs to it.endTs },
                        dismissedWorkouts = repository.dismissedDetectedUnion(deviceId).map { it.startTs to it.endTs },
                        spo2CandidateDisplay = NoopPrefs.spo2CandidateDisplay(appContext),
                        historyRescore = true))
                com.noop.core.CoreShadow.awaitQueuedAnalysis()
            }
        }
    }

    /** Recompute the selected sleep pipeline from stored data, including while offline. */
    fun setSleepStagerMethod(method: String) {
        val experiment = PuffinExperiment.from(appContext)
        experiment.sleepStagerMethod = method
        NoopPrefs.setAnalyzeWatermark(appContext, "")
        viewModelScope.launch {
            if (com.noop.core.CoreDailyRows.coreReads(appContext)) {
                withContext(Dispatchers.IO) {
                    com.noop.core.CoreShadow.ensureStarted(appContext, deviceId)
                    val profile = currentProfile()
                    com.noop.core.CoreShadow.analyze(
                        profile.age.toInt(), profile.sex, profile.weightKg, profile.heightCm,
                        profileStore.hrMaxOverride, effortBanister = false,
                        sleepStagerV2 = experiment.experimentalSleepV2,
                        motionAwareWake = experiment.motionAwareWake,
                        deepHrvWindow = UnitPrefs.hrvWindow(appContext) == HrvWindow.DEEP_SLEEP,
                        dayCycleMode = NoopPrefs.dayCycleMode(appContext).persistedValue,
                        healthspan = com.noop.core.CoreFeatures.healthspan(appContext),
                        rhythmAge = com.noop.core.CoreFeatures.rhythmAge(appContext),
                        extras = com.noop.core.CoreShadow.extras(appContext, profileStore,
                            dismissedSleep = repository.dismissedSleeps(deviceId).map { it.startTs to it.endTs },
                            dismissedWorkouts = repository.dismissedDetectedUnion(deviceId).map { it.startTs to it.endTs },
                            spo2CandidateDisplay = NoopPrefs.spo2CandidateDisplay(appContext)))
                    com.noop.core.CoreShadow.awaitQueuedAnalysis()
                }
            } else rescoreAfterEdit()
        }
    }

    /** Change the shared boundary used by additive daily metrics and immediately rebuild affected rows. */
    fun setDayCycleMode(mode: com.noop.analytics.DayCycleMode) {
        NoopPrefs.setDayCycleMode(appContext, mode)
        viewModelScope.launch { rescoreAfterEdit() }
    }

    /**
     * The skin-temp suite from the shared core (phase 3, Q54, Q70, Q76): the cycle phase (`CoreCycle.phase`, the one
     * gate and the one resolved phase; [com.noop.core.CycleTypes.unavailable] when tracking is on and the core has
     * none, null while tracking is off) and the illness heads-up (`CoreIllness.read`), with the body clock fitted
     * from the activity bins. No Kotlin fallback.
     */
    private suspend fun v5Snapshot(days: List<DailyMetric>, bins: List<com.noop.analytics.CircadianEngine.ActivityBin>,
                                   daysObserved: Int): V5HealthSignals.Snapshot = withContext(Dispatchers.IO) {
        val cycle = if (_cycleTrackingEnabled.value) {
            runCatching { com.noop.core.CoreCycle.phase(appContext) }.getOrNull() ?: com.noop.core.CycleTypes.unavailable
        } else null
        val illness = runCatching { com.noop.core.CoreIllness.read(appContext, com.noop.core.CoreIllness.journalContext(days)) }.getOrNull()
        V5HealthSignals.evaluate(cycle = cycle, illness = illness, activityBins = bins, daysObserved = daysObserved)
    }

    /** Reads the logged starts and the phase again after a log written through the core. */
    fun refreshCycle() {
        viewModelScope.launch { reloadPeriodStartsAndCycle(CycleTrackingStore(repository)) }
    }

    /** Log one local day as cycle day 1, then immediately re-run the classifier with the new anchor. */
    fun logPeriodStart(day: String = CycleTrackingStore.todayKey()) {
        viewModelScope.launch {
            val store = CycleTrackingStore(repository)
            store.logStart(day)
            reloadPeriodStartsAndCycle(store)
        }
    }

    /** Remove one logged start and immediately update the tracker + cycle estimate. */
    fun deletePeriodStart(day: String) {
        viewModelScope.launch {
            val store = CycleTrackingStore(repository)
            store.deleteStart(day)
            reloadPeriodStartsAndCycle(store)
        }
    }

    /** Delete all period-start history after the UI's explicit confirmation. */
    fun deleteAllPeriodStarts() {
        viewModelScope.launch {
            val store = CycleTrackingStore(repository)
            store.deleteAll()
            reloadPeriodStartsAndCycle(store)
        }
    }

    private suspend fun reloadPeriodStartsAndCycle(store: CycleTrackingStore) {
        val starts = store.starts()
        _periodStarts.value = starts
        val days = recentDays.value
        val bins = freshCircadianBins()
        _v5Signals.value = v5Snapshot(days, bins.first, bins.second)
    }

    /** Build today's fused multi-device record for [FusedRecordScreen] (v5 Local Multi-Device Fusion).
     *  Reads each source's banked row for the logical day and runs the pure FusionResolver per metric;
     *  no core-waterfall change. Suspend so the screen calls it from a LaunchedEffect. */
    suspend fun fusedRecordForToday(): FusedRecord =
        // SPINE / #814: the strap + computed reads follow the registry's ACTIVE strap id (the same id the
        // live read path resolves to), not a hardcoded "my-whoop", so a non-WHOOP active band fuses its OWN
        // data. A single-WHOOP install resolves to "my-whoop", so this is byte-identical there.
        FusionDayAdapter.buildFor(repository, logicalDayKeyNow(), activeStrapId = deviceId)

    /** Toggle strap low/full battery notifications (#368). The notifier reads NoopPrefs on each
     *  live-state update, so persisting is all that's needed — no stream to re-arm. */
    fun setBatteryAlertsEnabled(enabled: Boolean) {
        _batteryAlertsEnabled.value = enabled
        NoopPrefs.setBatteryAlerts(appContext, enabled)
    }

    /** Toggle the predictive ~24h-runtime warning on its own; same persist-only mechanics as above. */
    fun setPredictiveBatteryAlertsEnabled(enabled: Boolean) {
        _predictiveBatteryAlertsEnabled.value = enabled
        NoopPrefs.setPredictiveBatteryAlerts(appContext, enabled)
    }

    /** Re-evaluate the strap's single firmware-alarm slot from BOTH features that want it (#5).
     *
     *  The "Strap wake-alarm" (_smartAlarmEnabled) and the "Buzz WHOOP 4/5" companion (_buzzWhoop4Enabled)
     *  both target the ONE firmware slot. Previously each armed/disarmed it independently, so turning one
     *  off disarmed a slot the other still wanted, and whichever ran last won the time. This is now the
     *  SOLE caller of ble.armStrapAlarm / ble.disableStrapAlarm: it computes each feature's requested wake
     *  epoch (null when that feature is off or has no valid firing day) and arms the slot to the EARLIEST
     *  of the two, or disarms when neither wants it.
     *
     *  Needs the strap connected (if it isn't, send() logs "ignored, not connected" and the reconcile
     *  takes effect next time you connect + change a setting; the bond-edge re-arm also calls this).
     *
     *  The plan is the core's and is asked for off the main thread: the app opening on a bonded strap reconciles while
     *  this ViewModel is still being built, and waiting there froze the app until the core was up. Only the latest
     *  request reaches the strap, still from the main thread. */
    private fun reconcileStrapAlarm() {
        strapAlarmScope.launch {
            val request = ++strapAlarmRequests
            val plan = withContext(Dispatchers.IO) { strapAlarmPlan() }
            if (request == strapAlarmRequests) armStrapAlarm(plan)
        }
    }

    private fun armStrapAlarm(plan: CoreAlarm.Plan) {
        // Smart wake-alarm's requested time (honours weekdays + per-day overrides), or null when off /
        // no valid firing day.
        // With "use the phone's alarm" on, the phone alarm's time instead (`strapAlarmPlan`, the core's decision).
        val smartEpoch = plan.fireEpochSec
        // Buzz-WHOOP-4 companion's requested time: the phone alarm's EARLIEST wake time, next occurrence
        // ON A DAY THAT ALARM ACTUALLY FIRES. This routes through the same weekday-aware resolver the
        // smart alarm uses rather than an unconditionally daily schedule: leaving it daily
        // would buzz the strap on a morning the phone alarm is switched off, which is precisely the day the
        // user asked to sleep in. An empty weekday set still means every day.
        //
        // #1858: the per-day overrides go through TOO. This companion exists to buzz the strap at the phone
        // alarm's earliest wake time, so a day whose wake time was moved must move the buzz with it — the
        // comment here used to say "the phone alarm has none", which stopped being true the moment it got
        // them, and a strap buzzing at the old time is worse than one not buzzing at all.
        val buzzEpoch = if (_buzzWhoop4Enabled.value) {
            nextSmartAlarmEpochSec(
                phoneAlarmStore.targetMinutes,
                phoneAlarmStore.weekdays,
                dayOverrides = phoneAlarmStore.targetOverrides,
            )
        } else null

        val epochSec = earliestStrapAlarmEpochSec(smartEpoch, buzzEpoch)
        if (epochSec == null) {
            // Neither feature wants the slot (both off, or the smart set is corrupted), so disarm. Mirrors
            // macOS's disarm-rather-than-arm-a-misleading-time stance.
            ble.disableStrapAlarm()
            return
        }
        ble.armStrapAlarm(epochSec)
    }

    /** Fire a haptic buzz on the strap (requires a bonded connection). Scheduled cues only; for a
     *  user-facing "buzz the strap now" action use [buzzStrapOnce] instead (#921). */
    fun buzz(loops: Int = 2) = ble.buzz(loops)

    fun testChannelAlert(appId: String, channelId: String) = ble.playChannelAlert(appId, channelId, test = true)
    fun buzzWristAlert(pulses: Int) = ble.buzzWristAlert(pulses)

    /** Session-specific choices survive disabling wrist alerts. */
    fun buzz(loops: Int, gate: String) {
        if (HapticPrefs.enabled(appContext, gate)) ble.buzzCue(loops, gate)
    }

    /** One-shot user buzz (#921): the confirmed pattern + RUN_ALARM sequence, written acknowledged
     *  (RUN_ALARM only where the family gate allows it). Drives the Live-screen Buzz button. */
    fun buzzStrapOnce() = ble.buzzStrapOnce()

    /** Tell the strap to stop an in-progress haptic pattern (#769). Best-effort; no-op when not connected
     *  or on a 5/MG (cmd 122 isn't confirmed on its 0x13 path). Used by the Breathe session teardown. */
    fun stopHaptics() = ble.stopHaptics()

    // --- Double-tap action (parity since 4.2.8). Persisted via NoopPrefs; dispatched from the init
    // LiveState collector on a fresh DOUBLE_TAP event. Port of macOS BehaviorStore.doubleTapAction +
    // AppModel.handleDoubleTap / runMacAction (Apple-applicable subset only). ---

    /** Set the double-tap action (driven by the Automations screen) and persist it. */
    fun setDoubleTapAction(action: DoubleTapAction) {
        _doubleTapAction.value = action
        NoopPrefs.of(appContext).edit().putString(DOUBLE_TAP_ACTION_KEY, action.name).apply()
    }

    /** Run the configured double-tap action NOW (the Automations "Test action" button). Mirrors the iOS
     *  AutomationsView "Test action" calling model.runMacAction directly. */
    fun testDoubleTapAction() = runDoubleTapAction(_doubleTapAction.value)

    /**
     * Dispatch the double-tap action when the strap reports a FRESH double-tap. The BLE client already
     * surfaces the gesture as [LiveState.lastEvent] = "DOUBLE_TAP(14)" (WhoopBleClient onInbound) — it
     * does NOT change the decode; this just consumes the event it already publishes. Debounced on the
     * event identity: [lastEvent] keeps its last value across many LiveState emissions, so without the
     * [lastDispatchedEvent] guard a single tap would fire on every subsequent emission. Mirrors the iOS
     * AppModel.handleDoubleTap (which debounces on a 1.2s window over the same onDoubleTap closure).
     */
    private fun dispatchDoubleTap(state: LiveState) {
        val ev = state.lastEvent
        if (ev == lastDispatchedEvent) return       // not a fresh event since we last looked
        lastDispatchedEvent = ev
        if (ev == null || !ev.startsWith("DOUBLE_TAP")) return
        // Fork: a running strength session claims the gesture to log its next set (iOS strapDoubleTapOverride).
        strapDoubleTapOverride?.let { override ->
            ble.externalLog("Double-tap -> strength session: next set")
            override()
            return
        }
        val action = _doubleTapAction.value
        if (action == DoubleTapAction.NONE) return
        ble.externalLog("Double-tap -> ${action.label}")
        runDoubleTapAction(action)
    }

    /** Execute one double-tap action using the primitives that already exist on Android. In-app side
     *  effects (buzz / log / sleep mark) stay on-device; there is no lockScreen / Shortcuts action on
     *  Android (those Apple-only cases were dropped from [DoubleTapAction]). */
    private fun runDoubleTapAction(action: DoubleTapAction) {
        when (action) {
            DoubleTapAction.NONE -> {}
            DoubleTapAction.BUZZ_BACK -> ble.buzz(1)
            DoubleTapAction.MARK_MOMENT -> markMoment()
            DoubleTapAction.SLEEP_MARK -> markSleep()
            DoubleTapAction.HAPTIC_CLOCK -> ble.buzzTimeNow(is24h = localeUses24HourClock())
        }
    }

    /** Record a "moment" (a double-tap marker) with a confirming buzz. The time also goes to [MomentsStore]
     *  (the "Recent moments" list in Settings); matching the iOS markMoment's user-visible effect (a buzz + a greppable log line)
     *  — this writes a timestamped line into the shareable strap log and buzzes once. */
    private fun markMoment() {
        val clock = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date())
        ble.externalLog("Moment marked @ $clock")
        MomentsStore.add(appContext, System.currentTimeMillis())
        ble.buzz(1)
    }

    /** Record a "sleep mark" via the existing [SleepMark] analytics + the shareable strap log, with a
     *  confirming buzz — the same logging-only path the Sleep screen's mark card uses (#461). A double-tap
     *  can't pick bedtime vs wake, so it defaults to bedtime ([SleepMark.nowDefault]). */
    private fun markSleep() {
        val mark = SleepMark.nowDefault()
        ble.externalLog(mark.logLine())
        ble.buzz(1)
        viewModelScope.launch {
            // Use the SAME "my-whoop" series source the Sleep screen's mark card writes (SleepScreen.kt)
            // and reads back from, so a double-tap mark lands in the same place a tapped one does.
            runCatching { repository.upsertMetricSeries(listOf(mark.metricPoint("my-whoop"), mark.instantRow("my-whoop"))) }
        }
    }

    /** Whether the device's locale formats time on a 24-hour clock — drives the Haptic Clock's hour
     *  encoding so a double-tap buzzes the time the way the user reads it. Mirrors macOS
     *  AppModel.localeUses24HourClock. */
    private fun localeUses24HourClock(): Boolean {
        val pattern = (java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT) as? java.text.SimpleDateFormat)
            ?.toPattern() ?: "h:mm a"
        return !pattern.contains('a', ignoreCase = true)
    }

    // --- HR-zone haptic coaching setters + behaviour. State (_zoneCoaching/_zoneCoachRecovery/hrCeilingMonitor)
    // is declared ABOVE the init block (see the note there) so the synchronous first emission is safe. ---

    fun setZoneCoaching(enabled: Boolean) {
        _zoneCoaching.value = enabled
        NoopPrefs.setZoneCoaching(appContext, enabled)
    }

    fun setZoneCoachRecovery(enabled: Boolean) {
        _zoneCoachRecovery.value = enabled
        NoopPrefs.setZoneCoachRecovery(appContext, enabled)
    }

    /**
     * The heart-rate ceiling (Wrist alerts › Health): each smoothed live sample goes to the core's
     * `alerts.hrCeiling`, which decides whether the strap buzzes a warning or confirms the recovery; the buzz itself is
     * the unchanged [ble]`.buzz`. Before the Settings parity work this was a triple buzz on entering Zone 5; the default
     * ceiling (the start of Zone 5) fires at the same place. Unverified without a strap.
     */
    private fun coachZone(state: LiveState) {
        val hr = _bpm.value?.takeIf { state.bonded && state.worn }
        hrCeilingMonitor.onSample(
            scope = viewModelScope, profile = profileStore, bpm = hr, nowSec = System.currentTimeMillis() / 1000L,
            switchOn = _zoneCoaching.value && NotifPrefs.getBool(appContext, NotifPrefs.MASTER, false),
            linked = state.bonded && state.worn,
            // The first LiveState emission can arrive before `workoutsController` is declared (the #84 class), so a
            // read that finds it missing counts as no workout.
            workoutRunning = runCatching { activeWorkout.value != null }.getOrDefault(false) ||
                LiveSessionRunner.active.value != null,
            confirmRecovery = _zoneCoachRecovery.value, buzz = { loops -> if (_zoneCoaching.value) ble.buzzCue(loops) },
        )
    }

    override fun onCleared() {
        super.onCleared()
        // #78 hole-4: drop the app-foreground salvage-probe hook with this ViewModel (the next Activity's
        // ViewModel re-registers its own), so a cleared VM can never leak resume callbacks.
        noopApp.unregisterActivityLifecycleCallbacks(salvageProbeLifecycleCallbacks)
        // The BLE client is process-owned (NoopApplication) and may be held up by
        // WhoopConnectionService, so we never shut it down here. Only drop the connection when the
        // user hasn't opted into background streaming — otherwise closing the UI would defeat the
        // foreground service. (We deliberately do NOT call ble.shutdown(): the client outlives the
        // ViewModel and is reused by the next Activity.)
        if (!NoopPrefs.backgroundConnection(appContext)) {
            ble.disconnect()
        }
        // Release the HR-broadcast radio when this ViewModel goes away — the broadcast is a foreground
        // convenience (read your strap HR on nearby gym kit), not a background service. A relaunch
        // re-resumes it from the persisted toggle.
        broadcaster.stop()
    }

    private companion object {
        /** Grace before the first scoring pass, letting the first BLE offload land. */
        const val FIRST_OFFLOAD_GRACE_MS = 6_000L
        /**
         * On-device BACKSTOP scoring cadence — 30 min (#836 battery). This loop's watermark gate can't
         * skip while the strap is connected and streaming live HR, because the HR fingerprint
         * (count:maxTs) advances every second — so it re-ran a full 21-day analyzeRecent every 15 min over
         * a large DB even though only TODAY's daytime HR changed (a real-capture CPU drain: ~6-7 full
         * passes/hour). It is purely a BACKSTOP — every real update (sync-with-rows, import, edit,
         * recalibrate, the #547 heal) rescores via its OWN forced path, and an app-resume kick (#386,
         * [analyzeKick]) still wakes it EARLY the moment the user opens NOOP — so halving its cadence only
         * delays the idle refresh of Today's live Effort/steps (recovery/sleep are night-computed and
         * unaffected), never a real data update. Android-only tuning; the Swift AppModel loop is a parity
         * follow-up.
         */
        const val ANALYZE_INTERVAL_MS = 30 * 60 * 1_000L
        /** How often the strap alarm's daily re-arm looks whether a new day has begun. */
        const val STRAP_ALARM_DAY_CHECK_MS = 60 * 60 * 1_000L
        /** SharedPreferences key for the persisted double-tap action (stored as the enum NAME). */
        const val DOUBLE_TAP_ACTION_KEY = "noop.doubleTapAction"
    }
}

/**
 * What a strap double-tap does on Android (parity promised since 4.2.8). Mirrors the Apple-applicable
 * subset of iOS `MacActionKind` (Strand/System/MacActions.swift): the macOS-only `lockScreen` and the
 * Shortcuts-only `runShortcut` cases are deliberately DROPPED — Android has neither. Persisted by raw
 * value (the enum NAME) in NoopPrefs; default [NONE] keeps it manual-first. The dispatch lives in
 * [AppViewModel] (the Android analogue of iOS AppModel.runMacAction).
 */
enum class DoubleTapAction {
    NONE,         // do nothing (default — manual-first)
    BUZZ_BACK,    // a single confirming buzz
    MARK_MOMENT,  // log a timestamped "moment" to the strap log
    SLEEP_MARK,   // log a sleep mark (#461)
    HAPTIC_CLOCK; // buzz the current time out on the strap (#460)

    /** The picker label, mirroring the iOS `MacActionKind.label` wording for the same cases. */
    val label: String
        get() = when (this) {
            NONE -> "Nothing"
            BUZZ_BACK -> "Buzz back (confirm)"
            MARK_MOMENT -> "Mark a moment"
            SLEEP_MARK -> "Log a sleep mark"
            HAPTIC_CLOCK -> "Buzz the time"
        }

    companion object {
        /** Decode a persisted name back to an action; tolerant of an unknown/blank value (→ [NONE]). */
        fun fromRaw(raw: String?): DoubleTapAction =
            entries.firstOrNull { it.name == raw } ?: NONE
    }
}

/**
 * HR-zone coaching buzz decision (pure; mirrors macOS AppModel.coachZone). Returns how many haptic
 * loops to fire on a zone change, or 0 for none:
 *  - Climbing into the top zone (5) from below → 3 loops ("ease off").
 *  - Dropping back to Zone 1 or below from above → 1 loop, only when [recoveryEnabled].
 * No buzz on the first observation ([previousZone] == -1) or when the zone is unchanged.
 * Reimplemented from @cbarrado's PR #350.
 */
internal fun zoneCoachBuzzLoops(previousZone: Int, zone: Int, recoveryEnabled: Boolean): Int {
    if (previousZone == -1 || zone == previousZone) return 0
    return when {
        zone == 5 && previousZone < 5 -> 3
        zone <= 1 && previousZone > 1 && recoveryEnabled -> 1
        else -> 0
    }
}

/**
 * The strap alarm's next buzz from its settings: [AppViewModel.strapAlarmPlan] hands in the ones it holds, the Tonight
 * widget the stored ones, since it draws with the app closed. Waits for the core: call it off the main thread.
 */
internal fun resolveStrapAlarm(enabled: Boolean, follows: Boolean, minutes: Int, weekdays: Set<Int>, overrides: Map<Int, Int>,
                               followedPhoneSec: Long?, nowMs: Long): CoreAlarm.Plan {
    val schedule = if (enabled) nextSmartAlarmEpochSec(minutes, weekdays, nowMs = nowMs, dayOverrides = overrides) else null
    return CoreAlarm.plan(enabled, follows, followedPhoneSec, schedule, nowMs / 1000)
        // A build without the core (the JVM tests) arms the own schedule only, as before the setting existed.
        ?: CoreAlarm.Plan(if (follows) null else schedule, follows)
}

/**
 * Next strap-alarm fire time as absolute UTC seconds, honouring the weekday selection (#539). Pure +
 * side-effect-free so it can be unit-tested against a fixed clock. Mirrors macOS
 * `AppModel.nextSmartAlarmDate`.
 *
 *  - [minuteOfDay]: target wake time, minutes since local midnight.
 *  - [weekdays]: Calendar.DAY_OF_WEEK numbers (1=Sun…7=Sat) the alarm may fire on. Empty = every day.
 *    Numbers outside 1…7 are ignored.
 *  - [nowMs]/[calendarFactory]: injected for tests; default to the real clock + local calendar.
 *
 * Scans today through +7 days for the next strictly-future occurrence on an enabled weekday. Returns
 * null only when no valid weekday falls in that range (i.e. the set held nothing in 1…7).
 */
internal fun nextSmartAlarmEpochSec(
    minuteOfDay: Int,
    weekdays: Set<Int>,
    nowMs: Long = System.currentTimeMillis(),
    calendarFactory: () -> java.util.Calendar = { java.util.Calendar.getInstance() },
    dayOverrides: Map<Int, Int> = emptyMap(),
): Long? {
    val valid = weekdays.filter { it in 1..7 }.toSet()
    // An EMPTY input means "every day" (backward compatible). A non-empty selection that filters to
    // nothing (only out-of-range numbers) has no valid day to fire on, so it's null, not a daily alarm.
    if (weekdays.isNotEmpty() && valid.isEmpty()) return null
    // Per-weekday OVERRIDES (#554): only valid (day 1…7, minute in-range) entries count; a day without an
    // override uses the default [minuteOfDay]. When the map is empty this is byte-for-byte the old path.
    val cleanOverrides = dayOverrides.filterKeys { it in 1..7 }.filterValues { it in 0 until 24 * 60 }
    for (offset in 0..7) {
        // Resolve this calendar day's weekday first, so the per-day override time is applied BEFORE the
        // strictly-future check (a later override time can make today's occurrence still pending).
        val probe = calendarFactory().apply {
            timeInMillis = nowMs
            add(java.util.Calendar.DAY_OF_YEAR, offset)
        }
        val dow = probe.get(java.util.Calendar.DAY_OF_WEEK)
        // Skip days the alarm doesn't fire on (empty weekdays = every day).
        if (weekdays.isNotEmpty() && !valid.contains(dow)) continue
        val wakeMin = cleanOverrides[dow] ?: minuteOfDay
        val cal = calendarFactory().apply {
            timeInMillis = nowMs
            add(java.util.Calendar.DAY_OF_YEAR, offset)
            set(java.util.Calendar.HOUR_OF_DAY, wakeMin / 60)
            set(java.util.Calendar.MINUTE, wakeMin % 60)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        if (cal.timeInMillis <= nowMs) continue
        return cal.timeInMillis / 1000
    }
    return null
}

/**
 * The strap has ONE firmware-alarm slot but two features can want it (#5): the smart wake-alarm and the
 * "Buzz WHOOP 4/5" companion. Given each feature's requested wake epoch (null = that feature is off or
 * has no valid firing day), return the EARLIEST that is non-null, or null when neither wants the slot.
 * Pure so the clobber scenario (both on, turn one off → slot stays armed to the other's time) is unit-
 * testable without the BLE stack.
 */
internal fun earliestStrapAlarmEpochSec(smartEpoch: Long?, buzzEpoch: Long?): Long? =
    when {
        smartEpoch == null -> buzzEpoch
        buzzEpoch == null -> smartEpoch
        else -> minOf(smartEpoch, buzzEpoch)
    }

/**
 * Elapsed-workout clock from a whole-second count: M:SS up to an hour, H:MM:SS once an hour has passed (so a
 * 90-minute session reads "1:30:00", not "90:00"). Negative inputs clamp to zero ("0:00"). Pure so every
 * surface showing an in-flight workout — the Today card, the Live card, the Workouts-tab banner and the
 * full-screen live screen — shares ONE format, and the iOS-parity H:MM:SS roll-over is unit-testable
 * without composing any UI.
 *
 * Twin of Swift `ActiveWorkoutClock.clock`. (It used to name ActiveWorkoutIndicatorModel.elapsed, which
 * no longer owns the formatting — that now delegates, like everything else, so the reference moved with
 * the code rather than being left pointing at a caller.)
 */
internal fun elapsedClock(elapsedS: Long): String {
    val total = elapsedS.coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) {
        java.lang.String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        java.lang.String.format(java.util.Locale.US, "%d:%02d", m, s)
    }
}

/**
 * Which strap family the picker should sit on, given the two things the app remembers.
 *
 * [recorded] is what service discovery actually saw on the link — `WhoopBleClient.persistSelectedModel`
 * writes it for BOTH the WHOOP4 and the WHOOP5 branch at the moment that family's service is found, so
 * it is positive per-link evidence and it wins. [remembered] is the family half of the saved
 * last-device pair, which only ever stores whatever the picker happened to hold when a strap last
 * bonded; it is a fallback for installs that predate [recorded], not a source of truth, because reading
 * it back into the picker lets a wrong value re-store itself on every restart.
 *
 * The same precedence, for the same reason, is already reasoned out in `AndroidDiagnostics.reportedModel`,
 * which picks `detected ?: remembered` so a report cannot invent a model. Note that `NoopPrefs.lastDevice`
 * widens a MISSING family to WHOOP4 before it ever reaches [remembered], so a null here means "no strap
 * remembered at all", never "remembered without a family" — this function cannot recover the difference
 * and does not try, because both land on WHOOP4 anyway.
 *
 * WHOOP4 remains the last resort so a fresh install behaves as it always has.
 *
 * Pure on purpose: both inputs are read from SharedPreferences at the call sites, and there is no
 * Robolectric in this module, so the decision itself is only testable once it is separated from the
 * `Context` that supplies it.
 */
internal fun resolveSelectedModel(recorded: WhoopModel?, remembered: WhoopModel?): WhoopModel =
    recorded ?: remembered ?: WhoopModel.WHOOP4
