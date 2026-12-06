import Shared
import SwiftUI

struct ContentView: View {
    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(Offscribe.shared.NAME)
                .font(.largeTitle.bold())
            Text("Lokale Transkription. Keine Cloud.")
                .font(.body)
            Spacer()
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(24)
    }
}

#Preview {
    ContentView()
}
