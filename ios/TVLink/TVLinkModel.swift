import AVFoundation
import Combine
import Foundation
import Network

struct DiscoveredTV: Identifiable, Equatable {
    let id: String
    let name: String
    let endpoint: NWEndpoint

    static func == (lhs: DiscoveredTV, rhs: DiscoveredTV) -> Bool {
        lhs.id == rhs.id
    }
}

final class TVLinkModel: ObservableObject {
    @Published private(set) var discoveredTVs: [DiscoveredTV] = []
    @Published private(set) var connectionStatus = "Looking for TVs on this Wi-Fi network…"
    @Published private(set) var connectedTVName: String?
    @Published private(set) var isConnected = false
    @Published private(set) var isPlaying = false
    @Published private(set) var bufferMilliseconds = 0.0
    @Published private(set) var outputRoute = "No output"
    @Published private(set) var actualSampleRate = 0.0
    @Published private(set) var estimatedReceiverDelayMilliseconds = 0.0
    @Published private(set) var sequenceGaps: UInt64 = 0
    @Published private(set) var receivedPackets: UInt64 = 0
    @Published private(set) var droppedFrames: UInt64 = 0
    @Published private(set) var insertedFrames: UInt64 = 0
    @Published private(set) var underrunSamples: UInt64 = 0
    @Published private(set) var remoteTVs: [RemoteTV] = []
    @Published private(set) var remoteStatus = "Looking for the TV remote service…"
    @Published private(set) var isRemoteConnected = false
    @Published private(set) var remoteTVName: String?
    @Published private(set) var remotePairingTVName: String?
    @Published private(set) var remoteVolumeLevel = 0
    @Published private(set) var remoteVolumeMaximum = 0
    @Published private(set) var remoteIsMuted = false
    @Published private(set) var remoteCurrentApp = ""
    @Published var targetBufferMilliseconds = 150 {
        didSet { audioPlayer?.updateTargetBuffer(milliseconds: targetBufferMilliseconds) }
    }
    @Published var muteTVWhileListening = true {
        didSet { synchronizeTVMute() }
    }

    private let networkQueue = DispatchQueue(label: "io.tvlink.network", qos: .userInitiated)
    private let audioPlayer = AudioPlayer()
    private let remoteClient = TVRemoteClient()
    private var browser: NWBrowser?
    private var connection: NWConnection?
    private var incomingData = Data()
    private var handshakeReceived = false
    private var expectedSequence: UInt32?
    private var totalSequenceGaps: UInt64 = 0
    private var totalReceivedPackets: UInt64 = 0
    private var statisticsTimer: Timer?
    private var reconnectWorkItem: DispatchWorkItem?
    private var desiredService: DiscoveredTV?
    private var shouldReconnect = false
    private var reconnectAttempt = 0
    private var autoConnectServiceID: String?
    private var autoConnectRemoteID: String?
    private var mutedTVForListening = false

    init() {
        audioPlayer?.onRouteChange = { [weak self] route in
            DispatchQueue.main.async { self?.outputRoute = route }
        }
        audioPlayer?.onPlayCommand = { [weak self] in self?.resumePlayback() }
        audioPlayer?.onPauseCommand = { [weak self] in self?.pausePlayback() }
        remoteClient.onDevicesChanged = { [weak self] devices in
            guard let self else { return }
            self.remoteTVs = devices
            if devices.count == 1,
               !self.isRemoteConnected,
               self.remotePairingTVName == nil,
               self.autoConnectRemoteID != devices[0].id,
               self.remoteClient.isPaired(to: devices[0]) {
                self.autoConnectRemoteID = devices[0].id
                self.connectRemote(to: devices[0])
            }
        }
        remoteClient.onStatusChanged = { [weak self] status in self?.remoteStatus = status }
        remoteClient.onPairingCodeRequested = { [weak self] name in
            self?.remotePairingTVName = name
            if let name { self?.remoteStatus = "Enter the code shown on \(name)." }
        }
        remoteClient.onConnectionChanged = { [weak self] connected, name in
            self?.isRemoteConnected = connected
            self?.remoteTVName = name
            if !connected { self?.remotePairingTVName = nil }
            self?.synchronizeTVMute()
        }
        remoteClient.onVolumeChanged = { [weak self] level, maximum, muted in
            self?.remoteVolumeLevel = level
            self?.remoteVolumeMaximum = maximum
            self?.remoteIsMuted = muted
            self?.synchronizeTVMute()
        }
        remoteClient.onCurrentAppChanged = { [weak self] app in self?.remoteCurrentApp = app }
        startDiscovery()
        remoteClient.startDiscovery()
    }

    deinit {
        statisticsTimer?.invalidate()
        reconnectWorkItem?.cancel()
        browser?.cancel()
        connection?.cancel()
        audioPlayer?.stop()
    }

    func startDiscovery() {
        browser?.cancel()
        browser = nil
        discoveredTVs = []
        connectionStatus = "Looking for TVs on this Wi-Fi network…"
        let browser = NWBrowser(
            for: .bonjour(type: "_tvaudio._tcp", domain: nil),
            using: tcpParameters()
        )
        browser.browseResultsChangedHandler = { [weak self] results, _ in
            let services = results.compactMap { result -> DiscoveredTV? in
                guard case let .service(name, _, domain, interface) = result.endpoint else { return nil }
                let interfaceName = interface?.name ?? ""
                let id = "\(name)|\(domain)|\(interfaceName)"
                return DiscoveredTV(id: id, name: name, endpoint: result.endpoint)
            }
            DispatchQueue.main.async {
                self?.discoveredTVs = services.sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending }
                guard let self else { return }
                if self.connection == nil {
                    self.connectionStatus = services.isEmpty
                        ? "No Audridge bridge found yet."
                        : "Found \(services.count) Audridge bridge\(services.count == 1 ? "" : "s")."
                }
                if services.count == 1,
                   self.connection == nil,
                   self.desiredService == nil,
                   self.autoConnectServiceID != services[0].id {
                    self.autoConnectServiceID = services[0].id
                    self.connect(to: services[0])
                }
            }
        }
        browser.stateUpdateHandler = { [weak self] state in
            guard case let .failed(error) = state else { return }
            DispatchQueue.main.async {
                self?.connectionStatus = "Local network discovery failed: \(error.localizedDescription)"
            }
        }
        self.browser = browser
        browser.start(queue: networkQueue)
    }

    func connect(to service: DiscoveredTV) {
        autoConnectServiceID = service.id
        desiredService = service
        shouldReconnect = true
        reconnectAttempt = 0
        reconnectWorkItem?.cancel()
        makeConnection(to: service)
    }

    func disconnect() {
        restoreTVAudioIfNeeded()
        shouldReconnect = false
        desiredService = nil
        reconnectWorkItem?.cancel()
        reconnectWorkItem = nil
        if let connection {
            if handshakeReceived {
                sendControl(["type": "stop"], over: connection)
            }
            self.connection = nil
            connection.cancel()
        }
        resetStreamState()
        audioPlayer?.stop()
        connectionStatus = "Disconnected."
    }

    func togglePlayback() {
        isPlaying ? pausePlayback() : resumePlayback()
    }

    func connectRemote(to tv: RemoteTV) {
        autoConnectRemoteID = tv.id
        remotePairingTVName = nil
        remoteStatus = "Connecting to \(tv.name)…"
        remoteClient.connect(to: tv)
    }

    func refreshRemoteDiscovery() {
        remoteClient.refreshDiscovery()
    }

    func submitRemotePairingCode(_ code: String) {
        remoteClient.submitPairingCode(code)
    }

    func disconnectRemote() {
        restoreTVAudioIfNeeded()
        remoteClient.disconnect()
    }

    func sendRemoteKey(_ keyCode: Int, direction: Int = 3) {
        remoteClient.sendKey(keyCode, direction: direction)
    }

    func launchRemoteApp(link: String) {
        remoteClient.launchApp(link: link)
    }

    func sendRemoteText(_ text: String) {
        remoteClient.sendText(text)
    }

    func pausePlayback() {
        guard isConnected, isPlaying else { return }
        restoreTVAudioIfNeeded()
        if let connection { sendControl(["type": "stop"], over: connection) }
        audioPlayer?.pause()
        isPlaying = false
        connectionStatus = "Paused."
    }

    func resumePlayback() {
        guard isConnected, !isPlaying else { return }
        do {
            try audioPlayer?.resume()
            if let connection { sendControl(["type": "start"], over: connection) }
            isPlaying = true
            connectionStatus = "Streaming audio."
            synchronizeTVMute()
        } catch {
            connectionStatus = "Could not resume audio: \(error.localizedDescription)"
        }
    }

    private func makeConnection(to service: DiscoveredTV) {
        guard shouldReconnect else { return }
        connection?.cancel()
        resetStreamState()
        connectionStatus = "Connecting to \(service.name)…"
        let candidate = NWConnection(to: service.endpoint, using: tcpParameters())
        connection = candidate
        candidate.stateUpdateHandler = { [weak self, weak candidate] state in
            guard let self, let candidate else { return }
            guard self.connection === candidate else { return }
            switch state {
            case .ready:
                self.reconnectAttempt = 0
                DispatchQueue.main.async { self.connectionStatus = "Connected. Checking audio format…" }
                self.receiveNext(on: candidate)
            case .waiting:
                DispatchQueue.main.async { self.connectionStatus = "Waiting for the TV network…" }
            case let .failed(error):
                self.handleConnectionFailure(error, candidate: candidate)
            case .cancelled:
                break
            default:
                break
            }
        }
        candidate.start(queue: networkQueue)
    }

    private func receiveNext(on candidate: NWConnection) {
        candidate.receive(minimumIncompleteLength: 1, maximumLength: 65_540) { [weak self, weak candidate] data, _, isComplete, error in
            guard let self, let candidate, self.connection === candidate else { return }
            if let data, !data.isEmpty {
                self.incomingData.append(data)
                self.processIncomingData(on: candidate)
            }
            if let error {
                self.handleConnectionFailure(error, candidate: candidate)
            } else if isComplete {
                self.handleConnectionFailure(nil, candidate: candidate)
            } else {
                self.receiveNext(on: candidate)
            }
        }
    }

    private func processIncomingData(on candidate: NWConnection) {
        while true {
            let bytes = [UInt8](incomingData)
            if !handshakeReceived {
                guard bytes.count >= 16 else { return }
                let protocolVersion = readUInt16BE(bytes, 4)
                let supportedChannelHeader = (protocolVersion == 1 && bytes[7] == 2)
                    || (protocolVersion == 2 && bytes[7] == 0)
                guard Array(bytes[0..<4]) == Array("TVAU".utf8),
                      supportedChannelHeader,
                      bytes[6] == 1,
                      readUInt32BE(bytes, 8) == 48_000,
                      bytes[12] == 16 else {
                    handleConnectionFailure(nil, candidate: candidate, message: "The TV sent an unsupported audio format.")
                    return
                }
                incomingData.removeFirst(16)
                handshakeReceived = true
                beginAudio(on: candidate)
                continue
            }

            guard bytes.count >= 4 else { return }
            let length = Int(readUInt32BE(bytes, 0))
            guard length >= 1, length <= 65_536 else {
                handleConnectionFailure(nil, candidate: candidate, message: "The TV sent an invalid message.")
                return
            }
            guard bytes.count >= 4 + length else { return }
            let kind = bytes[4]
            let body = Array(bytes[5..<(4 + length)])
            incomingData.removeFirst(4 + length)

            switch kind {
            case 0x01:
                handleControl(body)
            case 0x02:
                handleAudio(body)
            default:
                handleConnectionFailure(nil, candidate: candidate, message: "The TV sent an unknown message type.")
                return
            }
        }
    }

    private func beginAudio(on candidate: NWConnection) {
        do {
            try audioPlayer?.start(targetBufferMilliseconds: targetBufferMilliseconds)
            DispatchQueue.main.async {
                self.isConnected = true
                self.connectedTVName = self.desiredService?.name
                self.actualSampleRate = self.audioPlayer?.actualSampleRate ?? 0
                self.outputRoute = self.audioPlayer?.currentOutputRoute ?? "No output"
                self.connectionStatus = "Streaming audio."
                self.isPlaying = true
                self.synchronizeTVMute()
                self.startStatisticsTimer()
            }
            sendControl(
                ["type": "hello", "client": "Audridge iOS", "protocolVersion": 1],
                over: candidate
            )
            sendControl(["type": "start"], over: candidate)
        } catch {
            handleConnectionFailure(error, candidate: candidate, message: "Could not start iPhone audio playback.")
        }
    }

    private func handleControl(_ body: [UInt8]) {
        guard let object = try? JSONSerialization.jsonObject(with: Data(body)) as? [String: Any] else { return }
        if object["type"] as? String == "error" {
            let message = object["message"] as? String ?? object["code"] as? String ?? "TV audio error"
            DispatchQueue.main.async { self.connectionStatus = message }
        } else if object["type"] as? String == "status",
                  let state = object["state"] as? String,
                  state == "streaming" {
            DispatchQueue.main.async { self.connectionStatus = "Streaming audio." }
        }
    }

    private func handleAudio(_ body: [UInt8]) {
        guard body.count >= 16 else { return }
        let sequence = readUInt32BE(body, 0)
        let payloadLength = Int(readUInt32BE(body, 12))
        guard payloadLength == 1_920, body.count == 16 + payloadLength else { return }

        if let expectedSequence, sequence != expectedSequence {
            let gaps = sequence &- expectedSequence
            totalSequenceGaps &+= UInt64(gaps)
        }
        expectedSequence = sequence &+ 1

        let payload = Array(body[16...])
        var samples = [Float](repeating: 0, count: payloadLength / 2)
        for index in samples.indices {
            let low = UInt16(payload[index * 2])
            let high = UInt16(payload[index * 2 + 1]) << 8
            let signed = Int16(bitPattern: low | high)
            samples[index] = Float(signed) / 32_768.0
        }
        _ = audioPlayer?.enqueue(samples)
        totalReceivedPackets &+= 1
    }

    private func sendControl(_ value: [String: Any], over candidate: NWConnection) {
        guard let body = try? JSONSerialization.data(withJSONObject: value, options: [.fragmentsAllowed]) else { return }
        let length = UInt32(body.count + 1)
        var frame = Data()
        frame.append(contentsOf: bigEndianBytes(length))
        frame.append(0x01)
        frame.append(body)
        candidate.send(content: frame, completion: .contentProcessed { [weak self, weak candidate] error in
            guard let self, let candidate, let error else { return }
            self.handleConnectionFailure(error, candidate: candidate)
        })
    }

    private func handleConnectionFailure(_ error: Error?, candidate: NWConnection, message: String? = nil) {
        guard connection === candidate else { return }
        DispatchQueue.main.async { self.restoreTVAudioIfNeeded() }
        connection = nil
        candidate.cancel()
        audioPlayer?.stop()
        resetStreamState()
        let status = message ?? (error.map { "Connection lost: \($0.localizedDescription)" } ?? "The TV closed the connection.")
        DispatchQueue.main.async {
            self.connectionStatus = self.shouldReconnect ? "\(status) Reconnecting…" : status
        }
        if shouldReconnect { scheduleReconnect() }
    }

    private func scheduleReconnect() {
        guard shouldReconnect, let service = desiredService else { return }
        reconnectAttempt += 1
        let delay = min(pow(2.0, Double(min(reconnectAttempt, 4))), 15.0)
        let work = DispatchWorkItem { [weak self] in
            guard let self, self.shouldReconnect else { return }
            self.makeConnection(to: service)
        }
        reconnectWorkItem?.cancel()
        reconnectWorkItem = work
        DispatchQueue.main.asyncAfter(deadline: .now() + delay, execute: work)
    }

    private func resetStreamState() {
        incomingData.removeAll(keepingCapacity: true)
        handshakeReceived = false
        expectedSequence = nil
        totalSequenceGaps = 0
        totalReceivedPackets = 0
        DispatchQueue.main.async {
            self.isConnected = false
            self.isPlaying = false
            self.connectedTVName = nil
            self.statisticsTimer?.invalidate()
            self.statisticsTimer = nil
            self.bufferMilliseconds = 0
            self.actualSampleRate = 0
            self.estimatedReceiverDelayMilliseconds = 0
        }
    }

    private func startStatisticsTimer() {
        guard statisticsTimer == nil else { return }
        statisticsTimer = Timer.scheduledTimer(withTimeInterval: 0.25, repeats: true) { [weak self] _ in
            guard let self else { return }
            self.bufferMilliseconds = self.audioPlayer?.bufferedMilliseconds ?? 0
            self.droppedFrames = self.audioPlayer?.droppedFrames ?? 0
            self.insertedFrames = self.audioPlayer?.insertedFrames ?? 0
            self.underrunSamples = self.audioPlayer?.underrunSamples ?? 0
            self.sequenceGaps = self.totalSequenceGaps
            self.receivedPackets = self.totalReceivedPackets
            self.outputRoute = self.audioPlayer?.currentOutputRoute ?? "No output"
            self.actualSampleRate = self.audioPlayer?.actualSampleRate ?? 0
            self.estimatedReceiverDelayMilliseconds = self.bufferMilliseconds + (self.audioPlayer?.outputLatencyMilliseconds ?? 0)
        }
    }

    private func synchronizeTVMute() {
        guard isConnected, isPlaying, isRemoteConnected, muteTVWhileListening else {
            restoreTVAudioIfNeeded()
            return
        }
        // Wait until the TV reports its volume state so a muted TV is never
        // accidentally unmuted by sending a toggle key.
        guard remoteVolumeMaximum > 0 else { return }
        if !remoteIsMuted && !mutedTVForListening {
            sendRemoteKey(164)
            mutedTVForListening = true
        }
    }

    private func restoreTVAudioIfNeeded() {
        guard mutedTVForListening else { return }
        guard isRemoteConnected, remoteVolumeMaximum > 0 else { return }
        if remoteIsMuted {
            sendRemoteKey(164)
        }
        mutedTVForListening = false
    }

    private func tcpParameters() -> NWParameters {
        let tcp = NWProtocolTCP.Options()
        tcp.noDelay = true
        return NWParameters(tls: nil, tcp: tcp)
    }

    private func readUInt16BE(_ bytes: [UInt8], _ offset: Int) -> UInt16 {
        (UInt16(bytes[offset]) << 8) | UInt16(bytes[offset + 1])
    }

    private func readUInt32BE(_ bytes: [UInt8], _ offset: Int) -> UInt32 {
        (UInt32(bytes[offset]) << 24) |
        (UInt32(bytes[offset + 1]) << 16) |
        (UInt32(bytes[offset + 2]) << 8) |
        UInt32(bytes[offset + 3])
    }

    private func bigEndianBytes(_ value: UInt32) -> [UInt8] {
        [
            UInt8((value >> 24) & 0xFF),
            UInt8((value >> 16) & 0xFF),
            UInt8((value >> 8) & 0xFF),
            UInt8(value & 0xFF)
        ]
    }
}
