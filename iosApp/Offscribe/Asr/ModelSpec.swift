import Foundation
import Shared

/// Swift copy of a speech model's description, so it can cross threads (Kotlin objects are not `Sendable`).
/// The values always come from the shared Kotlin code (`AsrModelSpec`): its hashes are the app's trust anchor.
struct ModelSpec: Sendable {
    struct File: Sendable, Equatable {
        let name: String
        let size: Int64
        let sha256: String
    }

    let id: String
    let displayName: String
    let encoder: String
    let decoder: String
    let joiner: String
    let tokens: String
    let modelType: String
    let files: [File]
    let attribution: String

    var totalSize: Int64 { files.reduce(0) { $0 + $1.size } }

    func file(named name: String) -> File? { files.first { $0.name == name } }
}

extension ModelSpec {
    init(_ spec: AsrModelSpec) {
        self.init(
            id: spec.id,
            displayName: spec.displayName,
            encoder: spec.encoder,
            decoder: spec.decoder,
            joiner: spec.joiner,
            tokens: spec.tokens,
            modelType: spec.modelType,
            files: spec.files.map { File(name: $0.name, size: $0.size, sha256: $0.sha256) },
            attribution: spec.attribution
        )
    }

    /// NVIDIA FastConformer DE (int8), see `AsrModelSpec.FASTCONFORMER_DE` and docs/benchmark.md.
    static let fastConformerDe = ModelSpec(AsrModelSpec.Companion.shared.FASTCONFORMER_DE)

    /// Download page with the model ZIP and the link back into the app (repository maxx1337/offscribe-models).
    static let downloadPage = URL(string: AsrModelSpec.Companion.shared.DOWNLOAD_PAGE)!
}
