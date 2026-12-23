import WidgetKit
import SwiftUI
import ActivityKit
import AppIntents
import StrandDesign

/// Live Activity for a running fast: the Lock Screen banner and the Dynamic Island. The time fasted counts up from
/// the start and, when the wearer chose a length, the time left counts down to it. A plain clock: no phases, no
/// rewards, nothing said about what the fast does.
struct FastingLiveActivity: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: FastingActivityAttributes.self) { context in
            HStack(spacing: 14) {
                Image(systemName: "timer")
                    .font(.title2)
                    .foregroundStyle(StrandPalette.metricAmber)
                VStack(alignment: .leading, spacing: 2) {
                    Text(context.state.reachedLabel ?? context.attributes.title)
                        .font(.caption).foregroundStyle(StrandPalette.textSecondary)
                    fastingElapsed(context.state.startedAt)
                        .font(.system(size: 22, weight: .bold, design: .rounded).monospacedDigit())
                        .foregroundStyle(StrandPalette.textPrimary)
                }
                Spacer()
                VStack(alignment: .trailing) {
                    fastingLeft(context.state)
                        .font(.system(.subheadline, design: .rounded).monospacedDigit())
                        .foregroundStyle(StrandPalette.textSecondary)
                    if let fastID = context.state.fastID {
                        Button(intent: EndFastIntent(fastID: fastID)) {
                            Text(String(localized: "End now"))
                        }
                        .buttonStyle(.bordered)
                        .tint(StrandPalette.metricAmber)
                    }
                }
            }
            .padding()
            .activityBackgroundTint(StrandPalette.surfaceBase)
            .activitySystemActionForegroundColor(StrandPalette.textPrimary)
        } dynamicIsland: { context in
            // One line, as the sync activity's: no bottom region, so the expanded flash at the start stays short.
            DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    Label { Text(context.state.reachedLabel ?? context.attributes.title) } icon: {
                        Image(systemName: "timer").foregroundStyle(StrandPalette.metricAmber)
                    }
                    .font(.subheadline)
                    .lineLimit(1)
                }
                DynamicIslandExpandedRegion(.trailing) {
                    fastingElapsed(context.state.startedAt)
                        .font(.system(.subheadline, design: .rounded).monospacedDigit())
                }
            } compactLeading: {
                Image(systemName: "timer").foregroundStyle(StrandPalette.metricAmber)
            } compactTrailing: {
                fastingElapsed(context.state.startedAt)
                    .monospacedDigit()
                    .frame(maxWidth: 64)
            } minimal: {
                Image(systemName: "timer").foregroundStyle(StrandPalette.metricAmber)
            }
        }
    }
}

/// Counts up from the start on its own; no pushes needed to keep it moving.
private func fastingElapsed(_ start: Date) -> some View {
    Text(timerInterval: start...Date.distantFuture, countsDown: false)
        .multilineTextAlignment(.leading)
}

/// The countdown before the target and the time reached after the app updates the activity.
@ViewBuilder
private func fastingLeft(_ state: FastingActivityAttributes.ContentState) -> some View {
    if let end = state.targetEnd {
        if let reached = state.reachedAtLabel {
            Text(reached)
        } else if end > Date() {
            VStack(alignment: .trailing, spacing: 2) {
                Text(state.leftLabel).font(.caption)
                Text(timerInterval: Date()...end, countsDown: true)
                    .multilineTextAlignment(.trailing)
            }
        }
    }
}
