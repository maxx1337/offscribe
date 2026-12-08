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

    enum Kind: Sendable { case transducer, cohere }

    let id: String
    let displayName: String
    let summary: String
    let kind: Kind
    let encoder: String
    let decoder: String
    /// Only for transducers.
    let joiner: String?
    let tokens: String
    let modelType: String
    let files: [File]
    let attribution: String
    let featureDim: Int32
    /// Context around each VAD piece, per model (`AsrModelSpec.paddingSeconds`).
    let paddingSamples: Int64

    var totalSize: Int64 { files.reduce(0) { $0 + $1.size } }

    func file(named name: String) -> File? { files.first { $0.name == name } }
}

extension ModelSpec {
    init(_ spec: AsrModelSpec) {
        self.init(
            id: spec.id,
            displayName: spec.displayName,
            summary: spec.summary,
            kind: spec.kind == AsrModelKind.cohere ? .cohere : .transducer,
            encoder: spec.encoder,
            decoder: spec.decoder,
            joiner: spec.joiner,
            tokens: spec.tokens,
            modelType: spec.modelType,
            files: spec.files.map { File(name: $0.name, size: $0.size, sha256: $0.sha256) },
            attribution: spec.attribution,
            featureDim: spec.featureDim,
            paddingSamples: spec.paddingSamples
        )
    }

    /// Every model the app offers (E-022), in list order; the first is the default.
    static let all: [ModelSpec] = AsrModelSpec.Companion.shared.ALL.map { ModelSpec($0) }

    static let `default` = all[0]

    /// NVIDIA FastConformer DE (int8), see `AsrModelSpec.FASTCONFORMER_DE` and docs/benchmark.md.
    static let fastConformerDe = ModelSpec(AsrModelSpec.Companion.shared.FASTCONFORMER_DE)

    static func byId(_ id: String?) -> ModelSpec? { all.first { $0.id == id } }

    /// The model a picked file belongs to (release ZIP `<id>-v<n>.zip` or a model file), see `AsrModelSpec.forImportName`.
    static func forImportName(_ name: String) -> ModelSpec? {
        AsrModelSpec.Companion.shared.forImportName(name: name).flatMap { byId($0.id) }
    }

    private static let selectedKey = "asr.modell"

    /// The model the app transcribes with; stored in `UserDefaults`.
    static var selected: ModelSpec {
        get { byId(UserDefaults.standard.string(forKey: selectedKey)) ?? .default }
        set { UserDefaults.standard.set(newValue.id, forKey: selectedKey) }
    }

    /// Download page with the model ZIP and the link back into the app (repository maxx1337/offscribe-models).
    static let downloadPage = URL(string: AsrModelSpec.Companion.shared.DOWNLOAD_PAGE)!

    /// The download page, scrolled to this model.
    var downloadURL: URL { URL(string: AsrModelSpec.Companion.shared.DOWNLOAD_PAGE + "#" + id)! }
}

extension ModelSpec: Equatable, Identifiable {
    static func == (lhs: ModelSpec, rhs: ModelSpec) -> Bool { lhs.id == rhs.id }
}
