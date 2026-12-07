import AVFoundation

/// Mono float samples at the file's own sample rate (sherpa-onnx resamples itself).
struct MonoAudio: Sendable {
    let samples: [Float]
    let sampleRate: Int32

    var seconds: Double { Double(samples.count) / Double(sampleRate) }

    /// Reads any format AVFoundation understands (WAV, M4A, MP3, …) and mixes the channels down.
    static func read(_ url: URL, maxSeconds: Double) throws -> MonoAudio {
        let file = try AVAudioFile(forReading: url)
        let format = file.processingFormat // always Float32, one buffer per channel
        let seconds = Double(file.length) / format.sampleRate
        guard seconds <= maxSeconds else {
            throw SpeechToTextError(
                message: "Audio ist \(Int(seconds)) s lang, der Test verarbeitet höchstens \(Int(maxSeconds)) s am Stück"
            )
        }
        guard file.length > 0,
              let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: AVAudioFrameCount(file.length))
        else { throw SpeechToTextError(message: "Die Audiodatei ist leer") }
        try file.read(into: buffer)
        guard let channels = buffer.floatChannelData else {
            throw SpeechToTextError(message: "Audioformat wird nicht unterstützt")
        }
        let frames = Int(buffer.frameLength)
        let channelCount = Int(format.channelCount)
        var mono = [Float](repeating: 0, count: frames)
        for channel in 0..<channelCount {
            let source = channels[channel]
            for i in 0..<frames { mono[i] += source[i] }
        }
        if channelCount > 1 {
            let scale = 1 / Float(channelCount)
            for i in 0..<frames { mono[i] *= scale }
        }
        return MonoAudio(samples: mono, sampleRate: Int32(format.sampleRate))
    }
}
