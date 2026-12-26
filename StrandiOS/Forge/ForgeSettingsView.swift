#if os(iOS)
import SwiftUI
import StrandCore
import StrandDesign
import StrandAnalytics

/// Pushes inside the redesign's Settings sheet that are not a `MoreDestination`.
enum ForgeSettingsRoute: Hashable {
    /// How Charge, Effort and Rest are scored: the guide and the model, as one page.
    case scoringGuide
    /// The grouped Strap page and the Devices and data sources page.
    case strap
    case devicesSources
    /// How the watch app opens and how workouts run on it; listed only with a paired watch.
    case appleWatch
}

/// The redesign's Settings (opened from the profile photo): profile and strap first, then the existing
/// Settings pages grouped as in the prototype. Every row opens a page that already exists
/// (`MoreDestination.settingsPage`), so this is a new index, not new settings.
struct ForgeSettingsView<DeviceRow: View>: View {
    /// False when pushed from the "You" page: the back button leads there, so no close button beside it.
    var closes = true
    @ViewBuilder var deviceRow: () -> DeviceRow

    @EnvironmentObject private var profile: ProfileStore
    @EnvironmentObject private var watch: WatchSessionBridge
    @EnvironmentObject private var repo: Repository
    @Environment(\.dismiss) private var dismiss
    @AppStorage(CoachFeaturePrefs.enabledKey) private var coachEnabled = false
    @AppStorage(AppLanguage.storageKey) private var languageRaw = AppLanguage.system.rawValue

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: NoopMetrics.space5) {
                searchBar
                SettingsList {
                    NavigationLink(value: MoreDestination.settingsPage(.profile)) {
                        HStack(spacing: SettingsListMetrics.gap) {
                            ProfileAvatarView(imageData: profile.avatarImageData, size: SettingsListMetrics.tile,
                                              fallbackTint: ForgeColor.accent)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(profile.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                                     ? String(localized: "Your profile") : profile.name)
                                    .font(.system(.body, weight: .medium)).foregroundStyle(ForgeColor.text)
                                Text(SettingsPage.profile.subtitle)
                                    .font(.system(.subheadline)).foregroundStyle(ForgeColor.secondary)
                                    .lineLimit(2)
                            }
                            Spacer(minLength: 8)
                            Image(systemName: "chevron.right")
                                .font(.system(.footnote, weight: .semibold))
                                .foregroundStyle(ForgeColor.tertiary)
                        }
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    StrapOnly {
                        NavigationLink(value: ForgeSettingsRoute.strap) {
                            ForgeStrapRow()
                        }
                        .buttonStyle(.plain)
                    }
                }
                // Goals live on the "You" page since 2026-12-05; one home, not two.
                group("Plan and coach") {
                    pageRow(.training)
                    NavigationLink {
                        ForgeSleepSettingsView()
                    } label: {
                        SettingsLinkLabel(icon: SettingsIcon("bed.double", topic: .sleep), title: Text("Sleep"))
                    }
                    .buttonStyle(.plain)
                    NavigationLink {
                        ForgeNutritionSettingsView()
                    } label: {
                        SettingsLinkLabel(icon: SettingsIcon("fork.knife", topic: .food), title: Text("Nutrition"))
                    }
                    .buttonStyle(.plain)
                    pageRow(.coach, value: coachEnabled ? String(localized: "On") : String(localized: "Off"))
                }
                // One "Strap" entry above holds the strap, its actions, battery and recording and the devices
                // (navigation round 2026-12-17); the watch keeps its own row while one is paired or is the wearer's
                // device. The row is the NOOP app on the watch, named so, because the watch can be the data source
                // (through Apple Health) while that app is not installed: when this installation cannot use it, the
                // row is greyed out with the one reason `AppleWatchAvailability` gives (signature, bundle, pairing).
                if watch.hasPairedWatch || repo.activeDeviceIsAppleWatch {
                    SettingsList {
                    if case .unusable(let reason) = AppleWatchAvailability.watchApp(
                        AppleWatchAvailabilityReader.facts(watch: watch)) {
                        // Grey says the watch app cannot be used here: a status, not a topic.
                        ForgeHubRowLabel(icon: SettingsIcon("applewatch", tint: .gray),
                                         title: Text("NOOP on Apple Watch"),
                                         subtitle: Text(verbatim: AppleWatchAvailabilityReader.text(reason)))
                            .opacity(0.5)
                            .accessibilityElement(children: .combine)
                    } else {
                        NavigationLink(value: ForgeSettingsRoute.appleWatch) {
                            ForgeHubRowLabel(icon: SettingsIcon("applewatch", topic: .device),
                                             title: Text("NOOP on Apple Watch"),
                                             subtitle: Text("Start page, zones, splits, animations"))
                        }
                        .buttonStyle(.plain)
                    }
                    }
                }
                group("Look and language") {
                    pageRow(.appearance, value: profileValue)
                    pageRow(.todayTrends)
                    pageRow(.languageUnits, value: languageValue)
                }
                group("Reminders and shortcuts") {
                    pageRow(.notifications, title: "Alerts and reminders")
                    pageRow(.siri)
                }
                group("Data and calculation") {
                    pageRow(.dataBackup)
                    NavigationLink(value: ForgeSettingsRoute.devicesSources) {
                        // Data sources are the water topic, which Data & Backup holds here; mint is free.
                        ForgeHubRowLabel(icon: SettingsIcon("square.and.arrow.down", hue: .mint),
                                         title: Text("Data sources"),
                                         subtitle: Text("Imports, Apple Health and where steps come from"))
                    }
                    .buttonStyle(.plain)
                    pageRow(.calculations)
                }
                group("Help and more") {
                    pageRow(.help)
                    pageRow(.roadmap)
                    pageRow(.lab)
                    pageRow(.about)
                }
            }
            .padding(.horizontal, NoopMetrics.screenPadding)
            .padding(.top, NoopMetrics.space2)
            .padding(.bottom, NoopMetrics.space6)
        }
        .background(ForgeColor.canvas.ignoresSafeArea())
        .settingsHeader("Settings", close: closes ? { dismiss() } : nil)
    }

    /// Settings search, in the reading order before the categories.
    private var searchBar: some View {
        NavigationLink(value: ForgeRoute.search) {
            HStack(spacing: NoopMetrics.space2) {
                Image(systemName: "magnifyingglass").accessibilityHidden(true)
                Text("Search").lineLimit(1)
                Spacer(minLength: 0)
            }
            .font(.system(.body))
            .foregroundStyle(ForgeColor.secondary)
            .padding(.horizontal, NoopMetrics.space4)
            .frame(minHeight: NoopMetrics.controlHeight)
            .background(ForgeColor.card, in: RoundedRectangle(cornerRadius: ForgeRadius.inner))
            .overlay {
                RoundedRectangle(cornerRadius: ForgeRadius.inner)
                    .strokeBorder(ForgeColor.separator)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }

    @AppStorage(NoopVisualStyle.ForgeColorProfile.storageKey) private var profileRaw = NoopVisualStyle.ForgeColorProfile.colorful.rawValue

    private var profileValue: String {
        switch NoopVisualStyle.ForgeColorProfile.resolve(profileRaw) {
        case .colorful: return String(localized: "Colorful")
        case .stone: return String(localized: "Stone")
        case .slate: return String(localized: "Slate")
        case .sage: return String(localized: "Sage")
        case .ember: return String(localized: "Ember")
        }
    }

    /// The language the wearer picked, in its own name; nothing while the app follows the system.
    private var languageValue: String? {
        let language = AppLanguage.resolve(languageRaw)
        return language == .system ? nil : language.autonym
    }

    /// A page's row: its name and, in grey under it, what the page holds (`SettingsPage.subtitle`, the same
    /// line the Settings search shows, so the two never describe a page differently).
    private func pageRow(_ page: SettingsPage, title: LocalizedStringKey? = nil, value: String? = nil) -> some View {
        NavigationLink(value: MoreDestination.settingsPage(page)) {
            ForgeHubRowLabel(icon: page.menuIcon,
                             title: title.map { Text($0) } ?? Text(page.title),
                             subtitle: Text(page.subtitle), value: value)
        }
        .buttonStyle(.plain)
    }

    private func group<Content: View>(_ title: LocalizedStringKey, @ViewBuilder content: () -> Content) -> some View {
        SettingsListGroup(title: title) { content() }
    }
}

/// A row of the index: the page's icon and name, and in grey under the name what the page holds. Also used
/// by the grouped pages (`ForgeSettingsHubs`), so a link row reads the same wherever it sits.
struct ForgeHubRowLabel: View {
    let icon: SettingsIcon
    let title: Text
    let subtitle: Text
    var value: String? = nil

    var body: some View {
        HStack(spacing: 8) {
            HStack(spacing: SettingsListMetrics.gap) {
                SettingsTile(icon: icon)
                VStack(alignment: .leading, spacing: 2) {
                    title
                        .font(.system(.body))
                        .foregroundStyle(ForgeColor.text)
                        .multilineTextAlignment(.leading)
                    subtitle
                        .font(.system(.subheadline))
                        .foregroundStyle(ForgeColor.secondary)
                        .multilineTextAlignment(.leading)
                        .lineLimit(2)
                }
                .fixedSize(horizontal: false, vertical: true)
            }
            Spacer(minLength: 8)
            if let value {
                Text(value).font(ForgeFont.caption).foregroundStyle(ForgeColor.secondary).lineLimit(1)
            }
            Image(systemName: "chevron.right")
                .font(.system(.footnote, weight: .semibold))
                .foregroundStyle(ForgeColor.tertiary)
                .accessibilityHidden(true)
        }
        .frame(maxWidth: .infinity, minHeight: SettingsListMetrics.rowHeight - 16)
        .contentShape(Rectangle())
    }
}

/// The strap's row at the head of the index with its state under the name. Its own view, so the strap's
/// ticks redraw only this row. The state is the one strap battery status (`StrapBatteryStatusReader`)
/// the battery page and the strap settings show, so this row cannot claim a level they do not. The row carries
/// the strap page's device tile like every other row (owner, 2026-12-18); the level and how fresh it is are in
/// the line under the name, which is where the ring beside it used to repeat them.
private struct ForgeStrapRow: View {
    var body: some View {
        StrapBatteryStatusReader { status, _ in
            row(status)
        }
    }

    private func row(_ status: StrapBatteryStatus) -> some View {
        HStack(spacing: SettingsListMetrics.gap) {
            SettingsTile(icon: SettingsPage.strap.menuIcon)
            VStack(alignment: .leading, spacing: 2) {
                Text("Strap").font(.system(.body, weight: .medium)).foregroundStyle(ForgeColor.text)
                Text(StrapBatteryCopy.summary(status)).font(.system(.subheadline)).foregroundStyle(ForgeColor.secondary)
            }
            Spacer(minLength: 8)
            Image(systemName: "chevron.right")
                .font(.system(.footnote, weight: .semibold))
                .foregroundStyle(ForgeColor.tertiary)
                .accessibilityHidden(true)
        }
        .contentShape(Rectangle())
    }
}
#endif
