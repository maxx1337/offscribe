import SwiftUI

// Colors that keep WCAG AA contrast (text 4.5:1, symbols and shapes 3:1) in light and dark mode.
//
// The accent is a dark teal in light mode and a light teal in dark mode (`AccentColor`). White text only works on
// the dark one, so text on an accent fill uses `labelOnAccent` (Material 3 "onPrimary"). The system's red, orange and
// green are too light for text on white (2.2–3.6:1), so status texts use the darker variants below.
// Asset names differ from the Swift names on purpose, so Xcode's generated asset symbols can't collide with them.
// Declared once, on `ShapeStyle where Self == Color`: that makes both `Color.errorText` and `.foregroundStyle(.errorText)`
// work (a second copy on `Color` would be ambiguous).
extension ShapeStyle where Self == Color {
    /// Text and symbols on an accent fill: white on #006A6A (6.4:1), #003737 on #80D5D4 (7.7:1).
    static var labelOnAccent: Color { Color("OnAccent") }
    /// Error and "recording" text: #B3261E on white (6.5:1), #FF8A80 on dark rows (> 6:1).
    static var errorText: Color { Color("StatusRed") }
    /// Warnings and marks: #8B5000 on white (6.5:1), #FFB95C on dark rows (> 6:1).
    static var warningText: Color { Color("StatusOrange") }
    /// "Works": #17702F on white (6.2:1), #6DD58C on dark rows (> 6:1).
    static var successText: Color { Color("StatusGreen") }
    /// Fill of record and stop buttons in both modes: white on it 6.5:1 (system red: 3.4:1).
    static var recordFill: Color { Color(red: 0xB3 / 255, green: 0x26 / 255, blue: 0x1E / 255) }
}

/// Filled capsule button for the main action of a screen, instead of `.borderedProminent`: that one draws white text
/// on the tint, which is unreadable on the light dark-mode accent (1.7:1). Follows `controlSize` and `isEnabled`.
struct FilledButtonStyle: ButtonStyle {
    enum Kind { case accent, tonal, destructive }
    var kind: Kind = .accent

    @Environment(\.isEnabled) private var isEnabled
    @Environment(\.controlSize) private var controlSize

    func makeBody(configuration: Configuration) -> some View {
        let (fill, label): (Color, Color) = switch kind {
        case .accent: (.accentColor, .labelOnAccent)
        // Accent text on a light wash of the accent: 5:1 in light mode, > 7:1 in dark mode.
        case .tonal: (Color.accentColor.opacity(0.16), .accentColor)
        case .destructive: (.recordFill, .white)
        }
        let (vertical, horizontal): (CGFloat, CGFloat) = switch controlSize {
        case .mini, .small: (6, 12)
        case .large, .extraLarge: (14, 22)
        default: (10, 18)
        }
        configuration.label
            .font(.body.weight(.semibold))
            .foregroundStyle(label)
            .padding(.vertical, vertical)
            .padding(.horizontal, horizontal)
            .frame(minHeight: controlSize == .mini || controlSize == .small ? 32 : 44)
            .background(fill, in: Capsule())
            .contentShape(Capsule())
            .opacity(isEnabled ? (configuration.isPressed ? 0.75 : 1) : 0.4)
            .animation(.easeOut(duration: 0.12), value: configuration.isPressed)
    }
}

extension ButtonStyle where Self == FilledButtonStyle {
    /// Main action in the accent color, readable in light and dark mode.
    static var filled: FilledButtonStyle { FilledButtonStyle() }
    /// Second action next to a `.filled` one, same size: accent text on a light wash of the accent.
    static var tonal: FilledButtonStyle { FilledButtonStyle(kind: .tonal) }
    /// Stop or delete: white on a dark red in both modes.
    static var filledDestructive: FilledButtonStyle { FilledButtonStyle(kind: .destructive) }
}
