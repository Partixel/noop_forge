import Foundation
import StrandAnalytics
import StrandCore
import StrandTraining
import WhoopProtocol
import WhoopStore

/// One door for the Android screens into the shared code (Android parity plan 1.2): an operation name and its
/// arguments as a JSON object in, a JSON answer out, so a new screen adds an operation here instead of a JNI
/// function. Runs against the store the shadow session opened; `{"error": …}` when there is none.
public enum CoreCall {

    public static func run(_ op: String, _ argsJSON: String) async -> String {
        // The catalogue's words are read while a Compose screen draws, one call per text: pure, so they skip the
        // defaults snapshot below, which would otherwise copy and compare every stored setting on the UI thread.
        if op == "l10n.format" {
            let args = (try? JSONSerialization.jsonObject(with: Data(argsJSON.utf8)) as? [String: Any]) ?? [:]
            return CoreCatalogText.run(args)
        }
        // What a chart says to TalkBack: pure as well, and asked once per chart of an opened page.
        if op == "read.chartSpeech" {
            let args = (try? JSONSerialization.jsonObject(with: Data(argsJSON.utf8)) as? [String: Any]) ?? [:]
            return CoreChartSpeech.run(args)
        }
        // The wrist alerts ask while a notification arrives or a repeat ticks, often on the main thread: pure, so they
        // skip the defaults snapshot as well (`CoreWrist`).
        if op.hasPrefix("wrist.") {
            let args = (try? JSONSerialization.jsonObject(with: Data(argsJSON.utf8)) as? [String: Any]) ?? [:]
            return CoreWrist.run(op, args) ?? #"{"error":"unknownOp"}"#
        }
        // The strap's clock exchange steps on every reply while a link comes up: pure as well.
        if op == "strap.clock" {
            let args = (try? JSONSerialization.jsonObject(with: Data(argsJSON.utf8)) as? [String: Any]) ?? [:]
            return CoreStrap.clockStep(args) ?? #"{"error":"unknownEvent"}"#
        }
        // Whatever the shared code wrote to UserDefaults during the call reaches the disk (`CoreDefaults`).
        defer { CoreDefaults.save() }
        guard sharesReads(op) else { return await perform(op, argsJSON) }
        return await WhoopStore.sharingReads { await perform(op, argsJSON) }
    }

    /// The operations that answer one screen from the store: their parts share what they read (`SharedReads`), and a
    /// write inside one, its own or a sync's, makes the next read ask the store again. The long passes (analysis,
    /// imports, backup) and the coach's turns, which wait on a provider, stay out so they hold no rows for minutes.
    static func sharesReads(_ op: String) -> Bool {
        guard let group = op.split(separator: ".").first else { return false }
        return ["read", "today", "momentum", "goals", "food", "weight", "training", "widgets", "longview", "journal",
                "sleep"].contains(group)
    }

    private static func perform(_ op: String, _ argsJSON: String) async -> String {
        if op == "training.plates" {
            // The plate calculator's loading per side (`PlateCalculator`); null below the bar weight.
            let args = (try? JSONSerialization.jsonObject(with: Data(argsJSON.utf8)) as? [String: Any]) ?? [:]
            let plates = (args["platesKg"] as? [NSNumber])?.map(\.doubleValue) ?? []
            guard let total = (args["totalKg"] as? NSNumber)?.doubleValue, let bar = (args["barKg"] as? NSNumber)?.doubleValue,
                  let loading = PlateCalculator.loading(totalKg: total, barKg: bar, availablePairsKg: plates) else { return "null" }
            struct Wire: Encodable { let platesPerSideKg: [Double]; let achievableTotalKg: Double; let remainderKg: Double }
            return CoreRead.json(Wire(platesPerSideKg: loading.platesPerSideKg,
                                      achievableTotalKg: loading.achievableTotalKg, remainderKg: loading.remainderKg))
        }
        if op == "plan.asksPregnancy" {
            // Whether the plan board asks about pregnancy (`CycleAudience.asksPregnancy`); `sex` absent when never set.
            let args = (try? JSONSerialization.jsonObject(with: Data(argsJSON.utf8)) as? [String: Any]) ?? [:]
            let asks = CycleAudience.asksPregnancy(sex: args["sex"] as? String,
                                                   bodyFormulaSex: args["bodyFormulaSex"] as? String ?? "")
            return asks ? "true" : "false"
        }
        if op == "tile.delta" {
            // A Today measure tile's change against the wearer's usual and its colour (`MeasureTileReading`).
            let args = (try? JSONSerialization.jsonObject(with: Data(argsJSON.utf8)) as? [String: Any]) ?? [:]
            let key = args["key"] as? String ?? ""
            let values = (args["values"] as? [NSNumber])?.map(\.doubleValue) ?? []
            struct Wire: Encodable { let delta: String?; let tone: String?; let summary: MeasureTileReading.Summary? }
            return CoreRead.json(Wire(delta: MeasureTileReading.delta(key: key, values: values),
                                      tone: MeasureTileReading.tone(key: key, values: values)?.rawValue,
                                      summary: MeasureTileReading.summary(key: key, values: values)))
        }
        if op == "tile.facts" {
            // What a measure tile knows about itself beyond today's figure (`MeasureFacts`), so the week is
            // averaged once for both phones rather than once per platform.
            let args = (try? JSONSerialization.jsonObject(with: Data(argsJSON.utf8)) as? [String: Any]) ?? [:]
            let days = (args["days"] as? [String]) ?? []
            let values = (args["values"] as? [NSNumber])?.map(\.doubleValue) ?? []
            let points = zip(days, values).map { MeasureFacts.Point(day: $0, value: $1) }
            let key = args["key"] as? String ?? ""
            // A goal the screen did not hand in is the stored one, read from the goal image: the step goal's one
            // store on this platform, which Settings writes and the goal sync keeps (`CorePrefs.storedTarget`).
            var target = (args["target"] as? NSNumber)?.doubleValue
            if target == nil { target = await CorePrefs.storedTarget(forKey: key, store: ShadowSession.storeAndPath?.store) }
            let facts = MeasureFacts.read(points: points,
                                          today: args["today"] as? String ?? LogicalDay.key(Date()),
                                          target: target,
                                          direction: MeasureFacts.direction(forKey: key))
            // Formatted here as well as computed here: a figure rounded once on each phone is a figure
            // that can read differently on the two, which is the thing this whole reading exists to stop.
            func text(_ value: Double?) -> String? {
                value.map { MeasureTileReading.figure(key: key, value: $0) }
            }
            struct Wire: Encodable {
                let today: Double?, weekAverage: Double?, weekTotal: Double?
                let lastValue: Double?, lastValueText: String?, lastDay: String?, daysSinceLast: Int?
                let weekChange: Double?, quarterChange: Double?, target: Double?, targetLeft: Double?
                let todayText: String?, weekAverageText: String?, weekTotalText: String?
                let weekChangeText: String?, quarterChangeText: String?, targetLeftText: String?
                let best: Double?, bestDay: String?, bestText: String?
                let daysAboveTarget: Int?, weekDaysWithEntry: Int, daysWithEntry: Int
                let aboveUsualRecently: Int?
                /// What the row-wide form puts under its chart, chosen and formatted in one place so both
                /// phones say the same things in the same order (`MeasureFacts.strip`).
                let strip: [MeasureFacts.StripEntry]
            }
            return CoreRead.json(Wire(today: facts.today, weekAverage: facts.weekAverage, weekTotal: facts.weekTotal,
                                      lastValue: facts.lastValue, lastValueText: text(facts.lastValue),
                                      lastDay: facts.lastDay,
                                      daysSinceLast: facts.daysSinceLast, weekChange: facts.weekChange,
                                      quarterChange: facts.quarterChange,
                                      target: facts.target, targetLeft: facts.targetLeft,
                                      todayText: text(facts.today), weekAverageText: text(facts.weekAverage),
                                      weekTotalText: text(facts.weekTotal),
                                      weekChangeText: text(facts.weekChange.map(abs)),
                                      quarterChangeText: text(facts.quarterChange.map(abs)),
                                      targetLeftText: text(facts.targetLeft),
                                      best: facts.best, bestDay: facts.bestDay, bestText: text(facts.best),
                                      daysAboveTarget: facts.daysAboveTarget,
                                      weekDaysWithEntry: facts.weekDaysWithEntry,
                                      daysWithEntry: facts.daysWithEntry,
                                      aboveUsualRecently: facts.aboveUsualRecently,
                                      strip: MeasureFacts.strip(key: key, facts: facts, values: values)))
        }
        if op == "momentum.day" {
            return CoreRead.json(["day": LogicalDay.key(Date())])
        }
        if op == "ble.strapChoice" {
            // Which strap a scan may take while the WHOOP entry names none (`StrapClaim`). Pure: the host
            // collects the advertisements and holds the timer, the rule lives in one place for both apps.
            let args = (try? JSONSerialization.jsonObject(with: Data(argsJSON.utf8)) as? [String: Any]) ?? [:]
            let heard = (args["heard"] as? [[String: Any]])?.map {
                HeardStrap(address: $0["address"] as? String ?? "", name: $0["name"] as? String,
                           rssi: ($0["rssi"] as? NSNumber)?.intValue ?? 0)
            } ?? []
            let choice = StrapClaim.choose(heard: heard.filter { !$0.address.isEmpty },
                                           claimed: args["claimed"] as? String)
            struct Wire: Encodable { let verdict: String; let address: String?; let choices: [HeardStrap] }
            return CoreRead.json(Wire(verdict: choice.verdict.rawValue, address: choice.address,
                                      choices: choice.choices))
        }
        if op == "core.setResources" {
            // Validate the protocol asset before any notification can reach the collector. Android has no
            // SwiftPM bundle; asking Bundle.module on the first bonded event otherwise terminates the app.
            let args = (try? JSONSerialization.jsonObject(with: Data(argsJSON.utf8)) as? [String: Any]) ?? [:]
            guard let dir = args["dir"] as? String else { return #"{"error":"resourceDirectoryMissing"}"# }
            // Foundation finds Application Support and UserDefaults' file under HOME, which an Android app process
            // lacks; the coach keeps its conversations and settings there.
            if let home = args["home"] as? String, !home.isEmpty {
                setenv("HOME", home, 1)
                setenv("XDG_DATA_HOME", home + "/share", 1)
                setenv("XDG_CONFIG_HOME", home + "/config", 1)
                // Foundation does not create the folder its UserDefaults file goes in, and drops every write
                // without one; and a store made before HOME was set would keep its old path.
                for dir in ["/share", "/config"] {
                    try? FileManager.default.createDirectory(atPath: home + dir, withIntermediateDirectories: true)
                }
                CoreDefaults.load(from: URL(fileURLWithPath: home + "/config/defaults.plist"))
            }
            let directory = URL(fileURLWithPath: dir)
            do {
                try installSchema(from: directory.appendingPathComponent("whoop_protocol.json"))
                BundledExerciseCatalog.resourceDirectory = directory
                FoodCatalog.resourceDirectory = directory
                // The wearer's language for the text the shared code writes; none keeps the English source.
                // The tag comes with it, because the coach's reply language is the same fact and this
                // platform has nowhere else to read it from.
                CoreLocalization.load((args["l10n"] as? String).map { URL(fileURLWithPath: $0) },
                                      language: args["lang"] as? String)
                CoreLocalization.setConventions(region: args["region"] as? String, uses24Hour: args["clock24"] as? Bool)
                return #"{"ok":true}"#
            } catch {
                return #"{"error":"protocolSchemaUnavailable"}"#
            }
        }
        if op == "shadow.devices" {
            // The active strap and every registered WHOOP (archived ones too), from Android's device registry;
            // without "registered" only the active strap moves.
            let args = (try? JSONSerialization.jsonObject(with: Data(argsJSON.utf8)) as? [String: Any]) ?? [:]
            ShadowSession.setDevices(activeDeviceId: args["active"] as? String ?? "",
                                     registeredWhoopIds: args["registered"] as? [String])
            return #"{"ok":true}"#
        }
        if op == "core.setLanguage" {
            // A language picked in Settings, applied without a restart.
            let args = (try? JSONSerialization.jsonObject(with: Data(argsJSON.utf8)) as? [String: Any]) ?? [:]
            CoreLocalization.load((args["l10n"] as? String).map { URL(fileURLWithPath: $0) },
                                  language: args["lang"] as? String)
            CoreLocalization.setConventions(region: args["region"] as? String, uses24Hour: args["clock24"] as? Bool)
            return #"{"ok":true}"#
        }
        let args = (try? JSONSerialization.jsonObject(with: Data(argsJSON.utf8)) as? [String: Any]) ?? [:]
        // The fitness tests (`FitnessFieldTests`) as Android stores them, so every read sees the same list (Q78).
        CoreFitness.sync(args)
        if op.hasPrefix("math."), let answer = CoreMath.run(op, args) { return answer }
        if op.hasPrefix("workout.voice."), let answer = CoreWorkoutVoice.run(op, args) { return answer }
        // The running workout's journal (#529) and the daily stress score need no store: a workout is kept, and a
        // day scored, even while the database is closed.
        if op.hasPrefix("workout.journal."), let answer = CoreWorkoutJournal.run(op, args) { return answer }
        if op == "stress.daily" { return CoreStress.daily(args) }
        // The search (`SearchWords`) and the strap alarm that follows the phone alarm (`PhoneAlarmFollow`) need no
        // store either.
        // The pages and the tabs' lists (`AppPages`) need only the switches Kotlin names.
        if op == "pages.all", let answer = CoreAppPages.all(args) { return answer }
        if op == "search.hits", let answer = CoreSearch.hits(args) { return answer }
        // The week's HRV against the usual (`HRVWeek`) reads the nights the page hands over.
        if op == "hrv.week", let answer = CoreHRVWeek.read(args) { return answer }
        if op.hasPrefix("alarm."), let answer = CoreAlarm.run(op, args) { return answer }
        // The undo bar's rule (`UndoDelete`) needs no store either.
        if op.hasPrefix("undo."), let answer = CoreUndoDelete.run(op, args) { return answer }
        // The Roadmap page needs no store and no session: it reads two files from the repository.
        if op.hasPrefix("project."), let answer = await CoreProject.run(op, args) { return answer }
        if op.hasPrefix("donation."), let answer = await CoreDonation.run(op, args) { return answer }
        if op.hasPrefix("analysis.") || op == "store.revisions",
           let answer = await CoreAnalysisMaintenance.run(op, args) { return answer }
        if op == "log.percent" {
            // The bar's rule is the core's, so both platforms move it the same way.
            let percent = LogBuildFlow(rawValue: args["flow"] as? String ?? "").flatMap { flow in
                LogBuildStep(rawValue: args["step"] as? String ?? "").map {
                    flow.percent($0, part: (args["part"] as? NSNumber)?.doubleValue ?? 0)
                }
            }
            return CoreRead.json(["percent": percent ?? 0])
        }
        // The self-hosted push and its agent inbox (`StrandPush`); the store only for a run's snapshots.
        if op.hasPrefix("push."), let answer = await CorePush.run(op, args, store: ShadowSession.storeAndPath?.store) {
            return answer
        }
        if op.hasPrefix("storage."), let answer = await CoreStorage.run(op, args) { return answer }
        if op.hasPrefix("export.readable."), let answer = await CoreReadableExport.run(op, args) { return answer }
        if op.hasPrefix("strap."), let answer = await CoreStrap.run(op, args) { return answer }
        // Records from before a strap was paired: the question and its two answers.
        if op.hasPrefix("older."), let answer = await CoreOlderStrapData.run(op, args) { return answer }
        if op.hasPrefix("about."), let answer = CoreAcknowledgements.run(op, args) { return answer }
        if op.hasPrefix("accuracy."), let answer = CoreAccuracy.run(op, args) { return answer }
        if op.hasPrefix("trends.window."), let answer = CoreTrendWindow.run(op, args) { return answer }
        if op.hasPrefix("page.layout."), let answer = CorePageLayout.run(op, args) { return answer }
        // A sensor under diagnosis in the Test Centre; nothing of it is stored.
        if op.hasPrefix("sensors."), let answer = CoreMeasures.sensors(op, args) { return answer }
        // The Backup page's checked list and its words (`BackupChecks`); no store needed.
        if op.hasPrefix("backup.") {
            if let answer = CoreBackupChecks.run(op, args) { return answer }
            if let answer = await CoreBackupChecks.runAsync(op, args) { return answer }
        }
        func string(_ k: String) -> String { args[k] as? String ?? "" }
        func int(_ k: String, _ fallback: Int) -> Int { (args[k] as? NSNumber)?.intValue ?? fallback }
        func double(_ k: String, _ fallback: Double) -> Double { (args[k] as? NSNumber)?.doubleValue ?? fallback }
        func ok(_ done: Bool) -> String { done ? #"{"ok":true}"# : #"{"ok":false}"# }
        switch op {
        case "healthPlatform.chooseInSetup":
            // Setup ended with the watch chosen: it is the device now where it may, not after the first import.
            guard let (store, _) = ShadowSession.storeAndPath else { return #"{"error":"noStore"}"# }
            let id = string("deviceId").isEmpty ? HealthPlatformDevice.healthConnectWatch : string("deviceId")
            guard let active = try? await HealthPlatformIngest.chooseInSetup(
                deviceId: id, brand: "Health Connect", model: "Watch", sourceKind: .healthConnectWatch, store: store)
            else { return #"{"error":"failed"}"# }
            return active ? #"{"ok":true,"active":true}"# : #"{"ok":true,"active":false}"#
        case "healthPlatform.ingest":
            // A watch read through Health Connect (NOOP without a strap): its single readings and nights,
            // stored under the health-platform device by the core's mapping, as on Apple.
            guard let (store, _) = ShadowSession.storeAndPath else { return #"{"error":"noStore"}"# }
            guard let payload = args["input"], JSONSerialization.isValidJSONObject(payload),
                  let data = try? JSONSerialization.data(withJSONObject: payload),
                  let input = try? JSONDecoder().decode(HealthPlatformIngest.Input.self, from: data)
            else { return #"{"error":"invalid"}"# }
            let id = string("deviceId").isEmpty ? HealthPlatformDevice.healthConnectWatch : string("deviceId")
            guard HealthPlatformDevice.isHealthPlatform(id) else { return #"{"error":"invalid"}"# }
            do {
                let r = try await HealthPlatformIngest.ingest(input, deviceId: id, store: store)
                try await HealthPlatformIngest.register(r, deviceId: id, hasHrv: !(input.hrv ?? []).isEmpty,
                                                        store: store)
                // What was read and what was found beside it, for Android's picker and its next read.
                struct Answer: Encodable {
                    let heartRate: Int, nights: Int, switched: Bool
                    let source: String?, sourceName: String?
                    let candidates: [HealthWearableSource.Candidate]
                }
                return CoreRead.json(Answer(heartRate: r.heartRate, nights: r.nights, switched: r.switched,
                                            source: r.source?.key, sourceName: r.source?.name,
                                            candidates: r.candidates))
            } catch { return #"{"error":"writeFailed"}"# }
        case "device.deleteData":
            // "Delete this device's data" and "Forget": the core's copy goes first, as `DeviceRegistry.forget`
            // does on Apple, so a failure leaves both stores holding the device.
            let id = string("id")
            guard !id.isEmpty else { return #"{"error":"invalid"}"# }
            guard let (store, _) = ShadowSession.storeAndPath else { return #"{"error":"noStore"}"# }
            do { try await store.deleteAllData(deviceId: id); return #"{"ok":true}"# }
            catch { return #"{"error":"deleteFailed"}"# }
        case "sleep.restage":
            // A night the wearer added or edited, staged from the strap's raw streams with the wearer's stager,
            // as the Apple apps do (`EditedSleepHeal.restage`); null when the window has too little raw data.
            guard let (store, _) = ShadowSession.storeAndPath else { return #"{"error":"noStore"}"# }
            let method = SleepStager.Method(rawValue: string("method")) ?? .v2
            let stages = await EditedSleepHeal.restage(
                store: store, deviceId: string("deviceId"), start: int("start", 0), end: int("end", 0),
                staging: .init(method: method, motionAwareWake: args["motionAwareWake"] as? Bool ?? false,
                               recipe: .resolved(rawValue: args["recipe"] as? String)))
            return CoreRead.json(["stages": stages])
        case "sleep.addSeed":
            // Where the "add a sleep" pickers open, by the one rule both platforms use.
            let seed = ManualSleepPlan.seed(
                dayStart: Date(timeIntervalSince1970: TimeInterval(int("dayStart", Int(Date().timeIntervalSince1970)))),
                hasMainSleep: args["hasMainSleep"] as? Bool ?? false,
                now: Date(timeIntervalSince1970: TimeInterval(int("now", Int(Date().timeIntervalSince1970)))))
            return CoreRead.json(["start": "\(seed.start)", "end": "\(seed.end)"])
        case "sleep.addPreflight":
            // What adding a sleep by hand over [start, end] would do, decided by `ManualSleepPlan`, which
            // the Apple side asks the same question. Android reads the rows through here rather than
            // keeping its own copy of the rule.
            guard let (store, _) = ShadowSession.storeAndPath else { return #"{"error":"noStore"}"# }
            let start = int("start", 0), end = int("end", 0)
            let now = int("now", Int(Date().timeIntervalSince1970))
            let computedId = string("computedDeviceId")
            let rows = (try? await store.sleepSessions(deviceId: computedId,
                                                       from: start - 86_400, to: end + 86_400, limit: 200)) ?? []
            let method = SleepStager.Method(rawValue: string("method")) ?? .v2
            let staged = await EditedSleepHeal.restage(
                store: store, deviceId: string("deviceId"), start: start, end: end,
                staging: .init(method: method, motionAwareWake: args["motionAwareWake"] as? Bool ?? false,
                               recipe: .resolved(rawValue: args["recipe"] as? String)))
            let outcome = ManualSleepPlan.decide(
                start: start, end: end, now: now,
                existing: rows.map { SleepEditGuard.Span(start: $0.effectiveStartTs, end: $0.endTs) },
                hasRawData: staged != nil)
            switch outcome {
            case .ok: return CoreRead.json(["outcome": "ok"])
            case .noRawData: return CoreRead.json(["outcome": "noRawData"])
            case .invalidWindow: return CoreRead.json(["outcome": "invalidWindow"])
            case .blocked(let s, let e):
                return CoreRead.json(["outcome": "blocked", "start": "\(s)", "end": "\(e)"])
            }
        case "nap.review":
            guard let reader = ShadowSession.reader,
                  let rows = args["candidates"],
                  let data = try? JSONSerialization.data(withJSONObject: rows),
                  let candidates = try? JSONDecoder().decode([NapDetector.Candidate].self, from: data)
            else { return #"{"error":"napReviewUnavailable"}"# }
            let windows = await reader.napReviewSleep(now: int("now", 0))
            let pending = NapDetector.reconcileReview(candidates, dismissedIds: args["dismissed"] as? [String] ?? [],
                                                       recordedSleep: windows)
            struct Review: Encodable {
                let pending: [NapDetector.Candidate]
                let selected: NapDetector.Candidate?
            }
            let selected = NapDetector.ReviewSpan(string("selected"))
            return CoreRead.json(Review(pending: pending, selected: pending.first {
                guard let selected else { return false }
                return $0.reviewSpan.overlaps(selected)
            }))
        case "nap.evaluate":
            // Android's nap review card (CORE-ONLY-PLAN, decision 6): the core's NapDetector over the strap's
            // gravity and heart rate in [from, to], with the wearer's settings.
            guard let (store, _) = ShadowSession.storeAndPath else { return #"{"error":"noStore"}"# }
            let id = string("deviceId"), from = int("from", 0), to = int("to", 0)
            let gravity = (try? await store.gravitySamples(deviceId: id, from: from, to: to, limit: 200_000)) ?? []
            let hr = (try? await store.hrSamples(deviceId: id, from: from, to: to, limit: 200_000)) ?? []
            let config = NapDetector.Config(
                enabled: args["enabled"] as? Bool ?? false, minNapMinutes: int("minNapMinutes", 20),
                maxNapMinutes: int("maxNapMinutes", 90),
                stillThresholdG: (args["stillThresholdG"] as? NSNumber)?.doubleValue ?? 0.08,
                hrSettleMarginBpm: int("hrSettleMarginBpm", 8),
                smoothWindowSeconds: (args["smoothWindowSeconds"] as? NSNumber)?.doubleValue ?? 120)
            let resting = (args["restingHr"] as? NSNumber)?.intValue
            let d = NapDetector.evaluate(gravity: gravity, hr: hr, restingHr: resting, config: config)
            struct Wire: Encodable {
                let verdict: String; let gravityRows: Int
                let start: Int?; let end: Int?; let meanHr: Int?; let confidence: Double?
            }
            return CoreRead.json(Wire(verdict: d.verdict.rawValue, gravityRows: gravity.count,
                                      start: d.candidate?.start, end: d.candidate?.end,
                                      meanHr: d.candidate?.meanHr, confidence: d.candidate?.confidence))
        case "import.file":
            guard let (store, _) = ShadowSession.storeAndPath else { return #"{"error":"noStore"}"# }
            return await CoreImport.run(kind: string("kind"), path: string("path"), deviceId: string("deviceId"), store: store)
        case "import.problemText": return CoreImport.problemText(args)
        case "sql.query": return await CoreSql.query(args)
        case "sql.exec": return await CoreSql.exec(args)
        case "store.adoptRoom":
            // Android without Room (CORE-ONLY-PLAN): a live install's Room file, copied into the core once. The
            // tombstone tables merge into the defaults lists the shared code reads.
            let path = string("path")
            guard path.hasPrefix("/") else { return #"{"error":"invalid"}"# }
            guard let (store, _) = ShadowSession.storeAndPath else { return #"{"error":"noStore"}"# }
            do {
                let report = try await store.adoptRoomStore(atPath: path)
                CoreBackup.applyTombstones(report, replacing: false)
                struct Wire: Encodable { let ok: Bool; let roomVersion: Int?; let copied: [String: Int]; let skipped: [String: String] }
                return CoreRead.json(Wire(ok: true, roomVersion: report.roomVersion, copied: report.copiedRows,
                                          skipped: report.skipped))
            } catch RoomStoreAdoption.AdoptionError.notRoom {
                return #"{"error":"notRoom"}"#
            } catch {
                return CoreRead.json(["error": "adoptFailed", "detail": error.localizedDescription])
            }
        case "device.reKey":
            let from = string("from"), to = string("to")
            guard !from.isEmpty, !to.isEmpty else { return #"{"error":"invalid"}"# }
            guard let (store, _) = ShadowSession.storeAndPath else { return #"{"error":"noStore"}"# }
            do { try await store.reKeyDeviceData(from: from, to: to); return #"{"ok":true}"# }
            catch { return #"{"error":"reKeyFailed"}"# }
        case "device.whoopMergeOffer":
            // One WHOOP entry: whether extra WHOOP entries can be folded in, and which strap stays
            // connected. The rule is `WhoopRowFold.keeper`, the same one the Apple Devices screen asks.
            guard let (store, _) = ShadowSession.storeAndPath else { return #"{"error":"noStore"}"# }
            struct Wire: Encodable { let needed: Bool; let keeperId: String?; let keeperName: String?; let identityFrom: String? }
            do {
                let offer = try DeviceRegistryStore(dbQueue: store.registryWriter).whoopFoldOffer()
                return CoreRead.json(Wire(needed: offer.needed, keeperId: offer.keeperId,
                                          keeperName: offer.keeperName, identityFrom: offer.identityFrom))
            } catch { return #"{"error":"offerFailed"}"# }
        case "device.whoopMergeBind":
            // Step 1 of the merge: the canonical row adopts the keeper's strap BEFORE any row moves, so
            // the live link can be re-targeted and nothing is written under an id being emptied.
            guard let (store, _) = ShadowSession.storeAndPath else { return #"{"error":"noStore"}"# }
            let identity = args["identityFrom"] as? String
            let writer = store.registryWriter
            do {
                try await Task.detached { try WhoopRowFold.bind(writer: writer, identityFrom: identity) }.value
                return #"{"ok":true}"#
            } catch { return #"{"error":"bindFailed"}"# }
        case "device.whoopMergeStep":
            // One chunk of the merge. A chunk at a time rather than one call with a progress closure,
            // which cannot cross this bridge; `done` says when to stop asking. Interrupting between
            // steps is safe, the next step continues.
            guard let (store, _) = ShadowSession.storeAndPath else { return #"{"error":"noStore"}"# }
            let identity = args["identityFrom"] as? String
            let chunk = max(1, int("chunk", WhoopRowFold.defaultChunkSize))
            let writer = store.registryWriter
            struct Wire: Encodable { let moved: Int; let done: Bool }
            do {
                let step = try await Task.detached(priority: .utility) {
                    try WhoopRowFold.foldStep(writer: writer, identityFrom: identity, chunkSize: chunk)
                }.value
                return CoreRead.json(Wire(moved: step.moved, done: step.done))
            } catch { return #"{"error":"mergeFailed"}"# }
        case "device.whoopTakeOver":
            // One WHOOP entry at pairing: the strap that replaces the previous one takes over the
            // canonical row instead of becoming a second card.
            let peripheralId = string("peripheralId")
            guard !peripheralId.isEmpty else { return #"{"error":"invalid"}"# }
            guard let (store, _) = ShadowSession.storeAndPath else { return #"{"error":"noStore"}"# }
            struct Wire: Encodable { let took: Bool; let retarget: Bool }
            do {
                let outcome = try WhoopRowFold.takeOver(writer: store.registryWriter, peripheralId: peripheralId,
                                                        model: string("model"), nickname: args["nickname"] as? String,
                                                        makeActive: args["makeActive"] as? Bool ?? false)
                return CoreRead.json(Wire(took: outcome.took, retarget: outcome.needsRetarget))
            } catch { return #"{"error":"takeOverFailed"}"# }
        case "media.configure":
            guard let root = args["root"] as? String, root.hasPrefix("/") else { return #"{"error":"mediaRootMissing"}"# }
            return CoreRead.json(await CoreExerciseMedia.shared.configure(root: URL(fileURLWithPath: root), disabled: args["disabled"] as? Bool ?? false))
        case "media.info": return CoreRead.json(await CoreExerciseMedia.shared.info())
        case "media.install":
            return CoreRead.json(await CoreExerciseMedia.shared.install(archive: URL(fileURLWithPath: string("archive"))))
        case "media.cancel": await CoreExerciseMedia.shared.cancel(); return ok(true)
        case "media.disabled": await CoreExerciseMedia.shared.setDisabled(args["disabled"] as? Bool ?? false); return ok(true)
        case "media.delete": return ok(await CoreExerciseMedia.shared.delete())
        case "build.freshness":
            // How old the installed build is and whether a published release is newer (`BuildFreshness`), so
            // About and the update check on Android say what the iPhone says. Answered without the store.
            let stamp = BuildFreshness.parse(args["stamp"] as? String)
            let today = args["today"] as? String ?? BuildFreshness.utcDay(Date())
            struct Wire: Encodable {
                let channel: String?; let day: String?; let ageDays: Int?; let stale: Bool; let releaseNewer: Bool?
                let builtAfterRelease: Bool?
            }
            let latest = args["latestVersion"] as? String
            return CoreRead.json(Wire(
                channel: stamp?.channel, day: stamp?.day,
                ageDays: stamp.flatMap { BuildFreshness.ageDays(buildDay: $0.day, today: today) },
                stale: BuildFreshness.isStale(stamp, today: today),
                releaseNewer: latest.map {
                    BuildFreshness.releaseIsNewer(latestVersion: $0, publishedAt: args["publishedAt"] as? String,
                                                  currentVersion: string("currentVersion"), stamp: stamp)
                },
                builtAfterRelease: BuildFreshness.builtAfterRelease(publishedAt: args["publishedAt"] as? String,
                                                                    stamp: stamp)))
        case "tile.units":
            // The unit each measure is written in, from the one catalogue. Asked once and held, like the
            // colours. Without it Android's catalogue tiles stood with no unit at all: "91" beside the
            // iPhone's "91 g", on one account (2026-11-19).
            // `uniquingKeysWith`, not `uniqueKeysWithValues`: the same measure offered under two gallery
            // sections is a display question, and a trap inside the core would answer it by taking the
            // app down on the first tile that asks for its unit.
            return CoreRead.json(Dictionary(TileMeasures.keys.compactMap { key in
                MetricCatalog.all.first { $0.key == key }.map {
                    (key, MeasureTileReading.clockKeys.contains(key) ? "h" : $0.unit)
                }
            }, uniquingKeysWith: { first, _ in first }))
        case "tile.retiredAges":
            // Measures whose saved Today tile becomes the AgeLess card (Q32).
            return CoreRead.json(Array(TileMeasures.retiredAgeKeys).sorted())
        case "tile.tints":
            // Which colour each measure is drawn in, by name. The palette is each phone's own; which
            // measure gets which name is one decision, and it is `TileMeasures.tint`. Asked once and
            // held, because it never changes while the app runs.
            return CoreRead.json(Dictionary(TileMeasures.keys.map { ($0, TileMeasures.tint(forKey: $0).rawValue) },
                                            uniquingKeysWith: { first, _ in first }))
        case "demo.person":
            // The demo account's body, from the shared dataset, so the emulator's profile and the
            // iPhone's hold one person. Kotlin writes it into its own prefs file; the figures are not
            // its to choose.
            return CoreRead.json(DemoDataset.person())
        case "prefs.read": return await CorePrefs.readJSON(store: ShadowSession.storeAndPath?.store)
        case "prefs.write":
            return ok(await CorePrefs.write(key: string("key"), value: args["value"], store: ShadowSession.storeAndPath?.store))
        case "provider.defaults": return CoreRead.json(CoreExerciseProvider.Defaults())
        case "provider.invalidate": await CoreExerciseProvider.shared.invalidate(); return ok(true)
        case "hevy.verify":
            do { try await CoreHevyClient(key: string("key")).verify(); return ok(true) }
            catch let error as HevyImportError { return CoreRead.json(["error": error.rawValue]) }
            catch { return #"{"error":"network"}"# }
        case "hevy.autoImport":
            // Whether the automatic import is due (`HevyAutoImport`): Kotlin's worker wakes on the chosen period and
            // asks, so a pull by hand a moment earlier is not repeated. Pure policy, answered without the store.
            struct AutoImport: Encodable { let interval: String; let seconds: Int?; let due: Bool; let nextDue: Int? }
            let interval = HevyAutoImport.interval(args["interval"] as? String)
            let now = int("now", Int(Date().timeIntervalSince1970))
            let last = ((args["lastRun"] as? NSNumber)?.intValue).flatMap { $0 > 0 ? $0 : nil }
            return CoreRead.json(AutoImport(interval: interval.rawValue, seconds: interval.seconds,
                                            due: HevyAutoImport.isDue(lastRun: last, now: now, interval: interval),
                                            nextDue: HevyAutoImport.nextDue(lastRun: last, now: now, interval: interval)))
        case "hevy.syncStatus": return CoreRead.json(await CoreHevy.shared.read())
        case "hevy.cancelSync": return CoreRead.json(await CoreHevy.shared.cancel(id: string("id")))
        case "hevy.stopSync":
            await CoreHevy.shared.cancelAndWait()
            await CoreHevyRoutines.shared.invalidate()
            return ok(true)
        default: break
        }
        // The pull gesture's rules: pure policy, answered before the store is needed, because a wearer
        // can pull on a phone whose store has not opened yet.
        if let answer = CoreSourceRefresh.run(op, args) { return answer }
        // The Profile page's facts (maximum heart rate, the VO₂max hint, the zone editor) need no open session.
        if op.hasPrefix("profile."), let answer = await CoreProfile.run(op, args) { return answer }
        // The alert settings' decisions (Training Load alert, heart-rate ceiling) are pure too.
        if op.hasPrefix("alerts."), let answer = CoreAlerts.run(op, args) { return answer }
        // The one message list (`AppMessages.swift`): words, adding and the list's marks, all pure.
        if op.hasPrefix("messages."), let answer = CoreMessages.run(op, args) { return answer }
        // The Sleep page's note while last night is not in yet, pure as well.
        if op == "sleep.freshness" { return CoreSleepFreshness.run(args) }
        // Today's one Effort target from the advice and Charge (`TodaySnapshot.effortTarget`), pure.
        if op == "today.effortTarget" { return CoreRead.json(CoreTodaySnapshot.target(args)) }
        if op == "workout.sportName" { return CoreRead.json(["name": CoreSportName.name(args["sport"] as? String ?? "")]) }
        // How old a widget's scores are, by the watch's and the iPhone widgets' rule (`ScoreFreshness`), pure.
        if op == "widgets.scoreAge" { return CoreWidgetAge.run(args) }
        guard let (store, _) = ShadowSession.storeAndPath, let reader = ShadowSession.reader else {
            return #"{"error":"noStore"}"#
        }
        // The goal screens below read the goal keys from the goal image; values an earlier build's Settings left in
        // UserDefaults move there first. Returns at once when there are none, which is every call after the first.
        await CorePrefs.adoptLegacyDefaults(into: store)
        // Correcting, retiring and restoring a night, on the rows the night itself names (`CoreSleepEdit`).
        if let answer = await CoreSleepEdit.run(op, args, store: store, reader: reader) { return answer }
        if op == "demo.seed" {
            // The whole demo account, written once and only into a store that has no days of its own, so it
            // can never overwrite a real one. The caller gates it to a debug build.
            let wrote = (try? await DemoDataset.seedIfEmpty(store: store)) ?? false
            // Four weeks of meals, as the Apple demo has (`AppleDemoSeeder`).
            await FoodDemoSeed.seedIfEmpty(store: store, days: 28)
            // The journal after the mornings it leans on; a journal that already holds answers is left alone.
            await JournalDemoSeed.seedIfEmpty(store: store)
            // The pages the account alone leaves empty, as the iPhone demo fills them (`DemoExtrasSeed`).
            await DemoExtrasSeed.seedIfNeeded(store: store)
            // Meals and workouts into the journal at once, not only at the next daily pass.
            await JournalSources.run(reader: reader)
            return CoreRead.json(["seeded": wrote])
        }
        // The Training Studio (`CoreStudio`): the shared `StudioController` and every Studio page.
        if op.hasPrefix("studio.") { return await CoreStudio.run(op, args, reader: reader) }
        if op.hasPrefix("input.") || op.hasPrefix("lanes.") { return await CoreUserInputs.run(op, json: argsJSON, store: store) }
        if op.hasPrefix("journal.") { return await CoreJournal.run(op, args: args, json: argsJSON, reader: reader) }
        // The fasting timer (`FastingTimer`): the card, the Log sheet, the ongoing notification and the timeline.
        if op.hasPrefix("fasting.") { return await CoreFasting.run(op, args, store: store, reader: reader) }
        // The owner's hidden pattern list (memory coach package 5), read from what the weekly pass stored.
        if op.hasPrefix("coach.suggestions"),
           let handled = await CoreHiddenPatterns.suggestions(op, args: args, store: store, reader: reader) {
            return handled
        }
        if op.hasPrefix("coach.patterns"),
           let handled = await CoreHiddenPatterns.run(op, args: args, store: store, reader: reader) {
            return handled
        }
        // Today's one state line under the rings (`TodayStateLine`, plan "lebendig").
        if op == "today.stateLine" { return await CoreTodayState.run(args, reader: reader) }
        // Today's illness hint as an observation, with the signals that moved and "Doesn't fit" (Forge round 2026-12-17).
        if op == "today.illnessHint" { return await CoreIllness.hint(args: args, reader: reader) }
        if op == "today.illnessDoesntFit" {
            let day = args["day"] as? String ?? LogicalDay.key(Date())
            await TodayIllnessHint.recordDoesntFit(book: ConversationLedger.Book(store: store), day: day)
            return #"{"ok":true}"#
        }
        // The jet-lag plan (Forge wave 2): the zone's look, Today's card, the page and the trip entered ahead.
        if op.hasPrefix("jetlag."), let handled = await CoreJetLag.run(op, args: args, store: store, reader: reader) {
            return handled
        }
        // The conversation ledger (plan "lebendig"): every voice on Android asks the same book as the iPhone.
        if op.hasPrefix("conversation."), let handled = await CoreConversation.run(op, args: args, store: store) {
            return handled
        }
        // What the app learned from the wearer's answers, with "Not true" and "Forget" (plan "lebendig").
        if op.hasPrefix("learned."), let handled = await CoreLearned.run(op, args: args, reader: reader) { return handled }
        // The coach and the goal screens built on its stores run over the persisted goals (`CoreGoalHost`).
        if op.hasPrefix("coach.") || op.hasPrefix("goals.onboarding") || op.hasPrefix("goals.editor") {
            return await CoreGoalHost.with(store) {
                if op.hasPrefix("coach.drafts.goal") {
                    let weighIns = await WeightTrackerPreparation.entries(store: reader.store, reader: reader,
                                                                          days: GoalMeasure.weightWindowDays)
                    return CoreRead.json(await CoreGoalReview.run(op, args, currentWeightKg: WeightGoalStart.currentKg(history: weighIns)))
                }
                if op.hasPrefix("coach.drafts") { return CoreRead.json(await CoreCoachDrafts.run(op, args, store: reader.store)) }
                if op.hasPrefix("goals.onboarding") {
                    return CoreRead.json(await CoreGoalOnboarding.run(op, args, weightKg: (args["weightKg"] as? NSNumber)?.doubleValue ?? 0))
                }
                if op.hasPrefix("goals.editor") {
                    return CoreRead.json(await CoreGoalEditor.run(op, args, weightKg: (args["weightKg"] as? NSNumber)?.doubleValue ?? 0, reader: reader))
                }
                return await CoreCoach.run(op, args: args, reader: reader)
            }
        }
        if op == "workout.removeImported" {
            return ok((try? await store.removeImportedWorkout(deviceId: string("deviceId"), startTs: int("startTs", 0))) ?? false)
        }
        if op.hasPrefix("ecg.") { return await CoreEcg.run(op, args: args, store: store) }
        // The year letter and heart-rate recovery over time (wave 2, the long view).
        if op.hasPrefix("longview."), let handled = await CoreLongView.run(op, args: args, store: store, reader: reader) {
            return handled
        }
        if op == "sleep.window" || op.hasPrefix("notify.") || op == "food.reminderTimes" || op == "messages.nightCheck" || op == "messages.sleepDebtCheck" || op == "messages.streakCheck" || op == "messages.weekRecap",
           let handled = await CoreRhythm.run(op, args: args, reader: reader) { return handled }
        if op == "sleep.debtHistory" || op == "sleep.bedtimeRegularity" {
            return await CoreSleepReadouts.run(op, args: args, reader: reader) ?? "null"
        }
        if op.hasPrefix("activity."), let handled = await CoreActivityCost.run(op, args: args, reader: reader) { return handled }
        if op == "scoreDay.read" { return await CoreScoreDay.run(args: args, reader: reader) }
        if op == "sleep.freeDays" { return await CoreFreeDaySleep.run(args: args, reader: reader) }
        if op == "sleep.similarNights" { return await CoreSimilarDays.run(op, args: args, store: store, reader: reader) ?? "null" }
        if op.hasPrefix("food.plan") { return await CoreDietPlan.run(op, args: args, store: store, reader: reader) }
        if op.hasPrefix("food.") { return await CoreFood.run(op, args: args, store: store) }
        // The store-backed operations, one group per file (`CoreCall+<Group>.swift`); each answers nil for an
        // operation that is not its own.
        if let answer = await performHevy(op, args, store: store, reader: reader) { return answer }
        if let answer = await CoreTrainerExport.run(op, args, store: store) { return answer }
        if let answer = await performIntervalsICU(op, args, store: store, reader: reader) { return answer }
        // Coaching in the gym (W2-1): the next weight, the lighter day and the ready cue.
        if op.hasPrefix("training.coach.") { return await CoreGymCoach.perform(op, args, store: store, reader: reader) ?? "null" }
        // What sensors measured, learned thresholds and the race radar (training overhaul, stage 3).
        if ["measures.", "thresholds.", "radar."].contains(where: op.hasPrefix),
           let answer = await CoreMeasures.run(op, args, reader: reader) { return answer }
        if op.hasPrefix("training.round.") {
            return await CoreStrengthRound.perform(op, args, store: store, reader: reader) ?? "null"
        }
        if let answer = await performTraining(op, args, store: store, reader: reader) { return answer }
        if let answer = await performMisc(op, args, store: store, reader: reader) { return answer }
        if let answer = await performGoals(op, args, store: store, reader: reader) { return answer }
        if let answer = await performHealth(op, args, store: store, reader: reader) { return answer }
        if let answer = await performRead(op, args, store: store, reader: reader) { return answer }
        return #"{"error":"unknownOp"}"#
    }

    /// The VO₂max the wearer entered (`manualVO2max`, `manualVO2maxDay`), the first source of `MeasuredVO2`.
    static func manualVO2(_ args: [String: Any]) -> (day: String, value: Double)? {
        guard let value = (args["manualVO2max"] as? NSNumber)?.doubleValue, value > 0, value.isFinite,
              let day = args["manualVO2maxDay"] as? String, day.count == 10 else { return nil }
        return (day, value)
    }

    /// A stored read for the host: the value as JSON, or `null` when the store throws, so the caller can tell a
    /// failed read from an empty one.
    static func stored<T: Encodable>(_ read: () async throws -> T) async -> String {
        guard let value = try? await read() else { return "null" }
        return CoreRead.json(value)
    }
}
