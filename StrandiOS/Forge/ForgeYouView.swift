#if os(iOS)
import SwiftUI
import UIKit
import StrandDesign

/// Pushes inside the "You" sheet that are neither a `MoreDestination` nor a Settings route.
enum ForgeYouRoute: Hashable {
    case settings
    case badges
    /// "What Forge learned": what the answers taught the app, and how to correct it.
    case learned
    /// "Your data": export, backup and delete in one place.
    case yourData
}

/// The page behind the profile photo: only "me" (decision 10, 2026-12-17). The profile, journal and goals as the
/// head, then what the app learned, the wearer's data, achievements, Settings and help as quiet rows. The tools that
/// stood here as eight coloured tiles (breathing, compare, body, what works, momentum, explore, records) moved to the
/// "All in" list of their tab, so no screen has two homes. Every row opens a page that already exists.
struct ForgeYouView: View {
    var activeTab: ForgeTab? = nil
    @EnvironmentObject private var profile: ProfileStore
    @Environment(\.dismiss) private var dismiss
    @Environment(\.forgeTab) private var tab

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: NoopMetrics.space6) {
                VStack(alignment: .leading, spacing: NoopMetrics.space4) {
                    head
                    ForgeYouGroundFacts()
                }
                HStack(spacing: NoopMetrics.space3) {
                    ForgeYouFeatureTile(item: .journal, tall: true)
                    ForgeYouFeatureTile(item: .goals, tall: true)
                }
                ForgeGroup {
                    row(ForgeYouRoute.learned, symbol: "lightbulb", hue: MenuTopic.coach.role,
                        title: String(localized: "What Forge learned"),
                        subtitle: String(localized: "What your answers taught the app"))
                    ForgeRowDivider(inset: ForgeRowDivider.menuInset)
                    row(ForgeYouRoute.yourData, symbol: "externaldrive", hue: MenuTopic.water.role,
                        title: String(localized: "Your data"),
                        subtitle: String(localized: "Export, backup and delete"))
                    ForgeRowDivider(inset: ForgeRowDivider.menuInset)
                    // Goals by topic, but the My goals tile holds yellow on this page; pink is free.
                    row(ForgeYouRoute.badges, symbol: "medal", hue: .pink, title: String(localized: "Achievements"),
                        subtitle: String(localized: "Badges and records"))
                }
                ForgeGroup {
                    row(ForgeYouRoute.settings, symbol: "gearshape", hue: MenuTopic.device.role,
                        title: String(localized: "Settings"), subtitle: nil)
                    tabSettingsShortcut
                    ForgeRowDivider(inset: ForgeRowDivider.menuInset)
                    // The journal topic, but the Journal tile holds brown on this page; green is free.
                    row(MoreDestination.settingsPage(.help), symbol: "questionmark.circle", hue: .green,
                        title: String(localized: "Help"),
                        subtitle: String(localized: "Guides, tips and reporting a problem"))
                }
            }
            .padding(.horizontal, 20)
            .padding(.top, NoopMetrics.space2)
            .padding(.bottom, NoopMetrics.space6)
        }
        .background(alignment: .top) {
            ZStack(alignment: .top) {
                ForgeColor.canvas
                LinearGradient(colors: [ForgeColor.wash(tab), ForgeColor.wash(tab).opacity(0)],
                               startPoint: .top, endPoint: .bottom)
                    .frame(height: 320)
            }
            .ignoresSafeArea()
        }
        .settingsHeader("You") { dismiss() }
    }

    @ViewBuilder
    private var tabSettingsShortcut: some View {
        switch activeTab {
        case .training:
            tabSettingsRow(MoreDestination.settingsPage(.training), symbol: "dumbbell",
                           topic: .training, title: String(localized: "Training"))
        case .sleep:
            tabSettingsRow(ForgeSettingsRoute.sleep, symbol: "bed.double",
                           topic: .sleep, title: String(localized: "Sleep"))
        case .nutrition:
            tabSettingsRow(ForgeSettingsRoute.nutrition, symbol: "fork.knife",
                           topic: .food, title: String(localized: "Nutrition"))
        case .today, .health, nil:
            EmptyView()
        }
    }

    private func tabSettingsRow<Route: Hashable>(_ route: Route, symbol: String, topic: MenuTopic,
                                                 title: String) -> some View {
        let tint = topic.role.color
        let shape = RoundedRectangle(cornerRadius: ForgeRadius.inner)
        return row(route, symbol: symbol, hue: topic.role, title: title, subtitle: nil)
            .background(tint.opacity(ForgeOpacity.wash), in: shape)
            .overlay(shape.strokeBorder(tint).allowsHitTesting(false))
            .padding(.horizontal, NoopMetrics.space2)
    }

    /// One row: the symbol on the menu tile in its topic's colour, no colour twice on the page (menu colours,
    /// 2026-12-18).
    private func row<Route: Hashable>(_ route: Route, symbol: String, hue: AppleInspiredColorRole, title: String,
                                      subtitle: String?) -> some View {
        NavigationLink(value: route) {
            ForgeRow(systemImage: symbol, tint: hue.color, title: title, subtitle: subtitle,
                     compact: true, menuRole: hue)
        }
        .buttonStyle(.plain)
    }

    /// The photo large, so the page reads as the person's own; a tap opens the profile. Beside it the strap's
    /// ring, always here (unlike the tab headers, which show it only when it needs attention), the same ring
    /// with the same charging pulse as on Today, and a tap opens the battery page.
    private var head: some View {
        HStack(spacing: NoopMetrics.space4) {
            NavigationLink(value: MoreDestination.settingsPage(.profile)) {
                HStack(spacing: NoopMetrics.space4) {
                    ProfileAvatarView(imageData: profile.avatarImageData, size: 64, fallbackTint: ForgeColor.accent)
                    Text(profile.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                         ? String(localized: "Your profile") : profile.name)
                        .font(.system(.title3, weight: .semibold)).foregroundStyle(ForgeColor.text)
                    Spacer(minLength: NoopMetrics.space2)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            ForgeYouStrapRuntime()
            DashboardBatteryButton(size: 52, plainGround: true, showsPercent: false, percentInside: true)
                .forgeGlassCapsule()
        }
    }
}

/// The strap's runtime left beside its ring ("~9 days left"), from the same estimate Today's battery row uses
/// (`StrapBatteryCopy.runtimeBadge`). Its own view, so the live state's once-a-second updates redraw this line and
/// not the whole page; empty while charging or before an estimate can be trusted (#713).
private struct ForgeYouStrapRuntime: View {
    @EnvironmentObject private var live: LiveState

    var body: some View {
        if let text = StrapBatteryCopy.runtimeBadge(hoursRemaining: live.batteryEstimate?.hoursRemaining,
                                                    charging: live.charging == true) {
            Text(text)
                .font(.system(.footnote, weight: .medium)).monospacedDigit()
                .foregroundStyle(ForgeColor.secondary)
                .lineLimit(1)
                .fixedSize()
        }
    }
}

/// Two quiet facts the app's sleep advice rests on, under the head: the sleep need and tonight's bedtime,
/// each with where it comes from. Both read the existing sources and compute nothing: the need is the one
/// the Sleep tab states (`WindDownNudge.sleepNeedMinutes`, kept in step with `SleepModel.currentNeedMin`),
/// and the bedtime is `ForgeToday.plannedBedtime`, the one function every screen that names a bedtime reads.
private struct ForgeYouGroundFacts: View {
    var body: some View {
        let now = Date()
        let needLearned = WindDownNudge.hasLearnedSleepNeed
        let wakeSet = WindDownNudge.hasSetWakeTime
        let bed = ForgeToday.plannedBedtime(now: now)
        HStack(spacing: NoopMetrics.space3) {
            fact(symbol: "moon.zzz.fill", tint: ForgeColor.rest,
                 label: Text("Sleep need"),
                 value: Text(verbatim: ForgeSleepView.durationText(Double(WindDownNudge.sleepNeedMinutes))),
                 source: needLearned ? Text("learned") : Text("starting value"))
            NavigationLink(value: MoreDestination.alarms) {
                // The sleep need keeps Rest's colour; the bedtime takes the evening's orange, so the two differ.
                fact(symbol: "bed.double.fill", tint: AppleInspiredColorRole.orange.color,
                     label: Text("Bedtime"),
                     value: bed.map { Text($0, format: .dateTime.hour().minute().locale(AppLanguage.activeLocale)) }
                        ?? Text("Not set yet"),
                     source: wakeSet ? Text("from your wake time") : Text("starting value"))
            }
            .buttonStyle(.plain)
            .accessibilityHint(Text("Opens alarms, where the wake time is set."))
        }
    }

    private func fact(symbol: String, tint: Color, label: Text, value: Text, source: Text) -> some View {
        HStack(alignment: .center, spacing: NoopMetrics.space2) {
            Image(systemName: symbol)
                .font(.system(.subheadline, weight: .semibold))
                .foregroundStyle(tint)
                .frame(width: 30, height: 30)
                .background(Circle().fill(tint.opacity(ForgeOpacity.wash)))
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 1) {
                label
                    .font(.system(.caption))
                    .foregroundStyle(ForgeColor.secondary)
                    .lineLimit(2)
                value
                    .font(ForgeFont.rounded(17))
                    .monospacedDigit()
                    .foregroundStyle(ForgeColor.text)
                    .lineLimit(1)
                source
                    .font(.system(.caption2))
                    .foregroundStyle(ForgeColor.tertiary)
                    .lineLimit(2)
                    .minimumScaleFactor(0.8)
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, NoopMetrics.space3)
        .padding(.vertical, NoopMetrics.space2)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(ForgeCardSurface(radius: 16, tone: StrandPalette.surfaceRaised))
        .contentShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
        .accessibilityElement(children: .combine)
    }
}

/// One of the two large tiles on the "You" page: its words, its picture and where it leads.
enum ForgeYouItem: String, Identifiable, CaseIterable {
    case journal, goals

    var id: String { rawValue }

    var title: String {
        switch self {
        case .journal: String(localized: "Journal")
        case .goals: String(localized: "My goals")
        }
    }

    var subtitle: String {
        switch self {
        case .journal: String(localized: "Habits and experiments")
        case .goals: String(localized: "Week, month and long term")
        }
    }

    /// Each its topic's hue (menu colours, 2026-12-18): the journal brown, the goals yellow.
    var role: AppleInspiredColorRole {
        switch self {
        case .journal: MenuTopic.journal.role
        case .goals: MenuTopic.goals.role
        }
    }

    /// The illustration in the asset catalogue. Until it is there the tile shows `symbol` instead.
    var artName: String { "youArt_\(rawValue)" }

    var symbol: String {
        switch self {
        case .journal: "book.closed.fill"
        case .goals: "flag.fill"
        }
    }
}

/// A tile: the item's picture, its name and, on the two large tiles, one line of what it holds. A soft wash
/// of the item's colour from the top gives each tile its own light without a coloured block.
struct ForgeYouFeatureTile: View {
    let item: ForgeYouItem
    var tall = false

    private var shape: RoundedRectangle { RoundedRectangle(cornerRadius: tall ? 24 : 20, style: .continuous) }

    var body: some View {
        // Each tile links with its route's own type: a value wrapped in `AnyHashable` reaches the path as
        // `AnyHashable`, which no `navigationDestination(for:)` matches, so the tap would open nothing.
        Group {
            switch item {
            case .journal: link(MoreDestination.insights)
            case .goals: link(TabRoute.goals)
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(item.title))
        .accessibilityHint(Text(item.subtitle))
        .accessibilityAddTraits(.isButton)
    }

    private func link<Route: Hashable>(_ route: Route) -> some View {
        NavigationLink(value: route) {
            Group { if tall { large } else { small } }
                .background {
                    // Neutral, the colour on the symbol only (calm-chrome round, 2026-12-14).
                    ForgeCardSurface(radius: tall ? 24 : 20, tone: StrandPalette.surfaceRaised)
                }
                .contentShape(shape)
        }
        .buttonStyle(.plain)
    }

    private var large: some View {
        VStack(alignment: .leading, spacing: NoopMetrics.space2) {
            art(size: 76)
            Spacer(minLength: 0)
            Text(item.title)
                .font(.system(.headline, weight: .semibold))
                .foregroundStyle(ForgeColor.text)
                .lineLimit(1).minimumScaleFactor(0.8)
            Text(item.subtitle)
                .font(StrandFont.caption)
                .foregroundStyle(ForgeColor.secondary)
                .lineLimit(2, reservesSpace: true)
        }
        .padding(NoopMetrics.space4)
        .frame(maxWidth: .infinity, minHeight: 190, alignment: .leading)
    }

    private var small: some View {
        VStack(spacing: 4) {
            art(size: 48)
            Text(item.title)
                .font(.system(.caption, weight: .semibold))
                .foregroundStyle(ForgeColor.text)
                .multilineTextAlignment(.center)
                // A one-word title shrinks rather than breaking mid-word ("Achieve-ments").
                .lineLimit(item.title.contains(" ") ? 2 : 1)
                .minimumScaleFactor(0.7)
            // What is behind the tile, in a few grey words.
            Text(item.subtitle)
                .font(.system(.caption2))
                .foregroundStyle(ForgeColor.secondary)
                .multilineTextAlignment(.center)
                .lineLimit(2, reservesSpace: true)
                .minimumScaleFactor(0.85)
        }
        .padding(.horizontal, 4)
        .padding(.vertical, NoopMetrics.space4)
        .frame(maxWidth: .infinity)
    }

    @ViewBuilder
    private func art(size: CGFloat) -> some View {
        if UIImage(named: item.artName) != nil {
            Image(item.artName)
                .resizable()
                .scaledToFit()
                .frame(width: size, height: size)
                .accessibilityHidden(true)
        } else {
            // Stand-in until the illustration exists: the symbol on a larger menu tile in the item's colour.
            MenuSymbolTile(symbol: item.symbol, role: item.role, size: (size * 0.7).rounded())
        }
    }
}
#endif
