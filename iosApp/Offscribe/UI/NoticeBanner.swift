import SwiftUI
import UIKit

/// A note that stays until it is dismissed or its cause is gone: errors in red, other notes in the accent color.
/// VoiceOver announces it when it appears.
struct NoticeBanner: View {
    let text: String
    var isError = true
    var onDismiss: (() -> Void)?

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 10) {
            Image(systemName: isError ? "exclamationmark.triangle.fill" : "info.circle.fill")
                .foregroundStyle(isError ? Color.errorText : Color.accentColor)
                .accessibilityHidden(true)
            Text(text).font(.callout).frame(maxWidth: .infinity, alignment: .leading)
            if let onDismiss {
                Button("OK", action: onDismiss).font(.callout.bold())
            }
        }
        .padding(12)
        .background((isError ? Color.errorText : Color.accentColor).opacity(0.12), in: RoundedRectangle(cornerRadius: 12))
        .accessibilityElement(children: .combine)
        .accessibilityLabel(isError ? "Fehler: \(text)" : text)
        .onAppear { UIAccessibility.post(notification: .announcement, argument: text) }
    }
}
