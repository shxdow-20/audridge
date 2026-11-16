import AVFoundation
import MediaPlayer

final class AudioPlayer {
    private let ring: OpaquePointer
    private let engine = AVAudioEngine()
    private var sourceNode: AVAudioSourceNode?
    private let session = AVAudioSession.sharedInstance()
    private var routeObserver: NSObjectProtocol?
    private var remoteCommandsInstalled = false

    var onRouteChange: ((String) -> Void)?
    var onPlayCommand: (() -> Void)?
    var onPauseCommand: (() -> Void)?

    private let sampleRate = 48_000.0
    private let channels: AVAudioChannelCount = 2

    init?() {
        guard let ring = TVLinkRingBufferCreate(192_000) else { return nil }
        self.ring = ring
        routeObserver = NotificationCenter.default.addObserver(
            forName: AVAudioSession.routeChangeNotification,
            object: session,
            queue: .main
        ) { [weak self] _ in
            guard let self else { return }
            self.onRouteChange?(self.currentOutputRoute)
        }
        installRemoteCommands()
    }

    deinit {
        stop()
        if let routeObserver {
            NotificationCenter.default.removeObserver(routeObserver)
        }
        if remoteCommandsInstalled {
            let commands = MPRemoteCommandCenter.shared()
            commands.playCommand.removeTarget(self)
            commands.pauseCommand.removeTarget(self)
            commands.stopCommand.removeTarget(self)
        }
        TVLinkRingBufferDestroy(ring)
    }

    var bufferedMilliseconds: Double {
        Double(TVLinkRingBufferCount(ring)) / 96.0
    }

    var droppedFrames: UInt64 {
        TVLinkRingBufferDroppedFrames(ring)
    }

    var insertedFrames: UInt64 {
        TVLinkRingBufferInsertedFrames(ring)
    }

    var underrunSamples: UInt64 {
        TVLinkRingBufferUnderflowSamples(ring)
    }

    var actualSampleRate: Double {
        session.sampleRate
    }

    var outputLatencyMilliseconds: Double {
        (session.outputLatency + session.ioBufferDuration) * 1_000
    }

    var currentOutputRoute: String {
        let names = session.currentRoute.outputs.map(\.portName)
        return names.isEmpty ? "No output" : names.joined(separator: ", ")
    }

    @discardableResult
    func enqueue(_ samples: [Float]) -> Int {
        samples.withUnsafeBufferPointer { buffer in
            guard let baseAddress = buffer.baseAddress else { return 0 }
            return Int(TVLinkRingBufferWrite(ring, baseAddress, UInt64(buffer.count)))
        }
    }

    func start(targetBufferMilliseconds: Int) throws {
        let targetSamples = UInt64(max(50, min(500, targetBufferMilliseconds)) * 48 * Int(channels))
        TVLinkRingBufferSetTargetSamples(ring, targetSamples)

        if engine.isRunning {
            return
        }

        try session.setCategory(.playback, mode: .default, options: [])
        try session.setPreferredSampleRate(sampleRate)
        try session.setActive(true)

        guard let format = AVAudioFormat(
            commonFormat: .pcmFormatFloat32,
            sampleRate: sampleRate,
            channels: channels,
            interleaved: true
        ) else {
            throw AudioPlayerError.unsupportedFormat
        }

        let ring = self.ring
        var hasStarted = false
        var callbackCount: UInt64 = 0
        var lastLeft: Float = 0
        var lastRight: Float = 0

        let source = AVAudioSourceNode(format: format) { isSilence, _, frameCount, audioBufferList in
            let sampleCount = Int(frameCount) * 2
            let buffers = UnsafeMutableAudioBufferListPointer(audioBufferList)
            guard buffers.count == 1,
                  let rawData = buffers[0].mData,
                  sampleCount > 0 else {
                isSilence.pointee = ObjCBool(true)
                return noErr
            }

            let output = rawData.assumingMemoryBound(to: Float.self)
            let available = TVLinkRingBufferCount(ring)
            let target = TVLinkRingBufferTargetSamples(ring)

            if !hasStarted && available < target {
                output.update(repeating: 0, count: sampleCount)
                isSilence.pointee = ObjCBool(true)
                return noErr
            }

            hasStarted = true
            callbackCount &+= 1

            if available > target + 9_600 && callbackCount % 50 == 0 {
                _ = TVLinkRingBufferDiscard(ring, 2)
            }

            var requestedSamples = sampleCount
            let insertFrame = available < target && available >= UInt64(sampleCount) && callbackCount % 50 == 0
            if insertFrame {
                requestedSamples = max(0, sampleCount - 2)
            }

            let readCount = Int(TVLinkRingBufferRead(ring, output, UInt64(requestedSamples)))
            if readCount < requestedSamples {
                output.advanced(by: readCount).update(repeating: 0, count: requestedSamples - readCount)
            }

            if insertFrame && readCount == requestedSamples && sampleCount >= 2 {
                output[sampleCount - 2] = lastLeft
                output[sampleCount - 1] = lastRight
                TVLinkRingBufferRecordInsertedFrame(ring)
            } else if sampleCount > requestedSamples {
                output.advanced(by: requestedSamples).update(repeating: 0, count: sampleCount - requestedSamples)
            }

            if readCount >= 2 {
                lastLeft = output[readCount - 2]
                lastRight = output[readCount - 1]
            }
            isSilence.pointee = ObjCBool(readCount == 0)
            return noErr
        }

        engine.attach(source)
        engine.connect(source, to: engine.mainMixerNode, format: format)
        engine.prepare()
        do {
            try engine.start()
            sourceNode = source
            updateNowPlayingInfo()
            onRouteChange?(currentOutputRoute)
        } catch {
            engine.detach(source)
            throw error
        }
    }

    func updateTargetBuffer(milliseconds: Int) {
        let bounded = max(50, min(500, milliseconds))
        TVLinkRingBufferSetTargetSamples(ring, UInt64(bounded * 48 * Int(channels)))
    }

    func pause() {
        engine.pause()
    }

    func resume() throws {
        guard sourceNode != nil else {
            try start(targetBufferMilliseconds: Int(TVLinkRingBufferTargetSamples(ring) / 96))
            return
        }
        if !engine.isRunning {
            try engine.start()
        }
    }

    func stop() {
        engine.stop()
        if let sourceNode {
            engine.detach(sourceNode)
            self.sourceNode = nil
        }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
        try? session.setActive(false, options: .notifyOthersOnDeactivation)
    }

    private func updateNowPlayingInfo() {
        MPNowPlayingInfoCenter.default().nowPlayingInfo = [
            MPMediaItemPropertyTitle: "Audridge",
            MPMediaItemPropertyArtist: "TV audio",
            MPNowPlayingInfoPropertyIsLiveStream: true,
            MPNowPlayingInfoPropertyPlaybackRate: 1.0
        ]
    }

    private func installRemoteCommands() {
        guard !remoteCommandsInstalled else { return }
        let commands = MPRemoteCommandCenter.shared()
        commands.playCommand.addTarget { [weak self] _ in
            self?.onPlayCommand?()
            return .success
        }
        commands.pauseCommand.addTarget { [weak self] _ in
            self?.onPauseCommand?()
            return .success
        }
        commands.stopCommand.addTarget { [weak self] _ in
            self?.onPauseCommand?()
            return .success
        }
        commands.playCommand.isEnabled = true
        commands.pauseCommand.isEnabled = true
        commands.stopCommand.isEnabled = true
        remoteCommandsInstalled = true
    }
}

enum AudioPlayerError: Error {
    case unsupportedFormat
}
