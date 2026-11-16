import CryptoKit
import Foundation
import Network
import Security

struct RemoteTV: Identifiable, Equatable {
    let id: String
    let name: String
    let host: String
}

/// Small, focused client for the Android TV Remote v2 pairing and key protocol.
/// The service is LAN-only and uses the certificate that the user approves by
/// entering the six-character code displayed by the TV.
final class TVRemoteClient: NSObject, NetServiceBrowserDelegate, NetServiceDelegate {
    var onDevicesChanged: (([RemoteTV]) -> Void)?
    var onStatusChanged: ((String) -> Void)?
    var onPairingCodeRequested: ((String?) -> Void)?
    var onConnectionChanged: ((Bool, String?) -> Void)?
    var onVolumeChanged: ((Int, Int, Bool) -> Void)?
    var onCurrentAppChanged: ((String) -> Void)?

    private let queue = DispatchQueue(label: "io.tvlink.remote", qos: .userInitiated)
    private let browser = NetServiceBrowser()
    private var services: [String: NetService] = [:]
    private var devices: [String: RemoteTV] = [:]
    private var identity: SecIdentity?
    private var clientPublicKey: (modulus: Data, exponent: Data)?
    private var currentTV: RemoteTV?
    private var pairingConnection: NWConnection?
    private var remoteConnection: NWConnection?
    private var incomingData = Data()
    private var pairingStage: PairingStage = .idle
    private var serverCertificate: Data?
    private var activeFeatures: UInt64 = 0
    private var imeCounter: UInt64 = 0
    private var imeFieldCounter: UInt64 = 0
    private var shouldReconnectRemote = false
    private var remoteReconnectAttempt = 0
    private var remoteReconnectWorkItem: DispatchWorkItem?
    private let pairedCertificatePrefix = "io.tvlink.remote.certificate."
    private let identityPassphrase = "TVLinkLocalPersonal"

    private enum PairingStage: Equatable {
        case idle
        case requestAck
        case options
        case configuration
        case waitingForCode
        case secretAck
    }

    override init() {
        super.init()
        browser.delegate = self
        loadIdentity()
    }

    deinit {
        browser.stop()
        pairingConnection?.cancel()
        remoteConnection?.cancel()
        remoteReconnectWorkItem?.cancel()
    }

    func startDiscovery() {
        browser.searchForServices(ofType: "_androidtvremote2._tcp.", inDomain: "local.")
    }

    func refreshDiscovery() {
        browser.stop()
        services.removeAll()
        devices.removeAll()
        publishDevices()
        startDiscovery()
    }

    func isPaired(to tv: RemoteTV) -> Bool {
        UserDefaults.standard.data(forKey: certificateKey(for: tv)) != nil
    }

    func connect(to tv: RemoteTV) {
        queue.async { [weak self] in
            guard let self else { return }
            guard self.identity != nil, self.clientPublicKey != nil else {
                self.reportStatus("TV remote identity is missing. Regenerate it with ios/create-remote-identity.sh, then rebuild.")
                return
            }
            self.closeConnections()
            self.currentTV = tv
            self.shouldReconnectRemote = true
            self.remoteReconnectAttempt = 0
            self.remoteReconnectWorkItem?.cancel()
            DispatchQueue.main.async { self.onPairingCodeRequested?(nil) }
            self.incomingData.removeAll(keepingCapacity: true)
            self.serverCertificate = nil
            if let certificate = UserDefaults.standard.data(forKey: self.certificateKey(for: tv)) {
                self.connectRemote(to: tv, expectedCertificate: certificate)
            } else {
                self.connectPairing(to: tv)
            }
        }
    }

    func submitPairingCode(_ code: String) {
        queue.async { [weak self] in
            guard let self, self.pairingStage == .waitingForCode,
                  let connection = self.pairingConnection else { return }
            let normalized = code.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
            guard normalized.count == 6, let pinBytes = Self.decodeHex(normalized),
                  pinBytes.count == 3 else {
                self.reportStatus("Enter the six-character code shown on the TV.")
                return
            }
            guard let serverCertificate = self.serverCertificate,
                  let localKey = self.clientPublicKey,
                  let serverKey = Self.rsaPublicKey(from: serverCertificate) else {
                self.reportStatus("Could not read the TV's pairing certificate. Try pairing again.")
                return
            }

            var message = Data()
            message.append(localKey.modulus)
            message.append(localKey.exponent)
            message.append(serverKey.modulus)
            message.append(serverKey.exponent)
            message.append(pinBytes.suffix(2))
            let digest = Data(SHA256.hash(data: message))
            guard digest.first == pinBytes.first else {
                self.reportStatus("That code does not match. Check the TV screen and try again.")
                return
            }
            let secret = Self.bytesField(1, digest)
            self.pairingStage = .secretAck
            self.sendPairing(payloadField: 40, payload: secret, over: connection)
            self.reportStatus("Checking the pairing code…")
        }
    }

    func disconnect() {
        queue.async { [weak self] in
            guard let self else { return }
            self.closeConnections()
            self.shouldReconnectRemote = false
            self.remoteReconnectWorkItem?.cancel()
            self.remoteReconnectWorkItem = nil
            self.currentTV = nil
            DispatchQueue.main.async { self.onPairingCodeRequested?(nil) }
            self.onConnectionChanged?(false, nil)
            self.reportStatus("Remote disconnected.")
        }
    }

    func sendKey(_ keyCode: Int, direction: Int = 3) {
        queue.async { [weak self] in
            guard let self, let connection = self.remoteConnection else { return }
            var key = Data()
            key.append(Self.varintField(1, UInt64(keyCode)))
            key.append(Self.varintField(2, UInt64(direction)))
            self.sendRemote(payloadField: 10, payload: key, over: connection)
        }
    }

    func launchApp(link: String) {
        queue.async { [weak self] in
            guard let self, let connection = self.remoteConnection else { return }
            self.sendRemote(payloadField: 90, payload: Self.bytesField(1, Data(link.utf8)), over: connection)
        }
    }

    func sendText(_ text: String) {
        queue.async { [weak self] in
            guard let self, let connection = self.remoteConnection, !text.isEmpty else { return }
            let end = UInt64(max(0, text.unicodeScalars.count - 1))
            var imeObject = Data()
            imeObject.append(Self.varintField(1, end))
            imeObject.append(Self.varintField(2, end))
            imeObject.append(Self.bytesField(3, Data(text.utf8)))
            var editInfo = Data()
            editInfo.append(Self.varintField(1, 1))
            editInfo.append(Self.bytesField(2, imeObject))
            var batch = Data()
            batch.append(Self.varintField(1, self.imeCounter))
            batch.append(Self.varintField(2, self.imeFieldCounter))
            batch.append(Self.bytesField(3, editInfo))
            self.sendRemote(payloadField: 21, payload: batch, over: connection)
        }
    }

    // MARK: Bonjour

    func netServiceBrowser(_ browser: NetServiceBrowser, didFind service: NetService, moreComing: Bool) {
        let key = "\(service.name)|\(service.domain)"
        services[key] = service
        service.delegate = self
        service.resolve(withTimeout: 8)
    }

    func netServiceBrowser(_ browser: NetServiceBrowser, didRemove service: NetService, moreComing: Bool) {
        let key = "\(service.name)|\(service.domain)"
        services.removeValue(forKey: key)
        devices.removeValue(forKey: key)
        publishDevices()
    }

    func netServiceDidResolveAddress(_ sender: NetService) {
        guard let host = sender.hostName else { return }
        let key = "\(sender.name)|\(sender.domain)"
        devices[key] = RemoteTV(id: key, name: sender.name, host: host.trimmingCharacters(in: CharacterSet(charactersIn: ".")))
        publishDevices()
    }

    func netService(_ sender: NetService, didNotResolve errorDict: [String: NSNumber]) {
        reportStatus("Could not resolve the TV remote address.")
    }

    private func publishDevices() {
        let snapshot = devices.values.sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending }
        DispatchQueue.main.async { self.onDevicesChanged?(snapshot) }
    }

    // MARK: Pairing and remote connections

    private func connectPairing(to tv: RemoteTV) {
        reportStatus("Starting secure pairing with \(tv.name)…")
        do {
            let parameters = try makeTLSParameters(expectedCertificate: nil)
            let endpoint = NWEndpoint.hostPort(host: NWEndpoint.Host(tv.host), port: NWEndpoint.Port(rawValue: 6467)!)
            let candidate = NWConnection(to: endpoint, using: parameters)
            pairingConnection = candidate
            pairingStage = .requestAck
            configure(candidate, pairing: true)
        } catch {
            reportStatus("Could not start pairing: \(error.localizedDescription)")
        }
    }

    private func connectRemote(to tv: RemoteTV, expectedCertificate: Data) {
        reportStatus("Connecting remote to \(tv.name)…")
        do {
            let parameters = try makeTLSParameters(expectedCertificate: expectedCertificate)
            let endpoint = NWEndpoint.hostPort(host: NWEndpoint.Host(tv.host), port: NWEndpoint.Port(rawValue: 6466)!)
            let candidate = NWConnection(to: endpoint, using: parameters)
            remoteConnection = candidate
            configure(candidate, pairing: false)
        } catch {
            reportStatus("Could not connect the TV remote: \(error.localizedDescription)")
        }
    }

    private func configure(_ candidate: NWConnection, pairing: Bool) {
        candidate.stateUpdateHandler = { [weak self, weak candidate] state in
            guard let self, let candidate else { return }
            let current = pairing ? self.pairingConnection : self.remoteConnection
            guard current === candidate else { return }
            switch state {
            case .ready:
                if !pairing { self.remoteReconnectAttempt = 0 }
                if pairing {
                    self.sendPairingRequest(over: candidate)
                } else {
                    self.incomingData.removeAll(keepingCapacity: true)
                    self.receiveNext(on: candidate, pairing: false)
                }
            case .waiting:
                self.reportStatus("Waiting for the TV remote service…")
            case let .failed(error):
                self.fail(error.localizedDescription, pairing: pairing, candidate: candidate)
            case .cancelled:
                break
            default:
                break
            }
        }
        candidate.start(queue: queue)
    }

    private func sendPairingRequest(over connection: NWConnection) {
        var request = Data()
        request.append(Self.bytesField(1, Data("atvremote".utf8)))
        request.append(Self.bytesField(2, Data("Audridge on iPhone".utf8)))
        pairingStage = .requestAck
        sendPairing(payloadField: 10, payload: request, over: connection)
        receiveNext(on: connection, pairing: true)
    }

    private func receiveNext(on candidate: NWConnection, pairing: Bool) {
        candidate.receive(minimumIncompleteLength: 1, maximumLength: 65_540) { [weak self, weak candidate] data, _, isComplete, error in
            guard let self, let candidate else { return }
            let current = pairing ? self.pairingConnection : self.remoteConnection
            guard current === candidate else { return }
            if let data, !data.isEmpty {
                self.incomingData.append(data)
                self.processFrames(pairing: pairing, connection: candidate)
            }
            if let error {
                self.fail(error.localizedDescription, pairing: pairing, candidate: candidate)
            } else if isComplete {
                self.fail("The TV closed the remote connection.", pairing: pairing, candidate: candidate)
            } else {
                self.receiveNext(on: candidate, pairing: pairing)
            }
        }
    }

    private func processFrames(pairing: Bool, connection: NWConnection) {
        while let frame = Self.takeDelimitedMessage(from: &incomingData) {
            if pairing { processPairing(frame, connection: connection) }
            else { processRemote(frame, connection: connection) }
        }
        if incomingData.count > 1_048_576 {
            fail("The TV sent an oversized remote message.", pairing: pairing, candidate: connection)
        }
    }

    private func processPairing(_ bytes: Data, connection: NWConnection) {
        guard let fields = Self.parseFields(bytes) else {
            fail("The TV sent an invalid pairing response.", pairing: true, candidate: connection)
            return
        }
        if let status = fields.first(where: { $0.number == 2 })?.integer, status != 200 {
            fail(status == 402 ? "The TV rejected that code. Pair again and enter its current code." : "The TV rejected the pairing request (\(status)).", pairing: true, candidate: connection)
            return
        }
        let payloadFields = fields.filter { [11, 20, 31, 41].contains($0.number) }
        guard let response = payloadFields.first else { return }
        switch response.number {
        case 11:
            var encoding = Data()
            encoding.append(Self.varintField(1, 3))
            encoding.append(Self.varintField(2, 6))
            var options = Data()
            options.append(Self.bytesField(1, encoding))
            options.append(Self.varintField(3, 1))
            pairingStage = .options
            sendPairing(payloadField: 20, payload: options, over: connection)
        case 20:
            var encoding = Data()
            encoding.append(Self.varintField(1, 3))
            encoding.append(Self.varintField(2, 6))
            var configuration = Data()
            configuration.append(Self.bytesField(1, encoding))
            configuration.append(Self.varintField(2, 1))
            pairingStage = .configuration
            sendPairing(payloadField: 30, payload: configuration, over: connection)
        case 31:
            pairingStage = .waitingForCode
            let name = currentTV?.name ?? "your TV"
            DispatchQueue.main.async { self.onPairingCodeRequested?(name) }
            reportStatus("Enter the six-character code shown on \(name).")
        case 41:
            guard let tv = currentTV, let certificate = serverCertificate else {
                fail("Pairing completed without a TV certificate.", pairing: true, candidate: connection)
                return
            }
            UserDefaults.standard.set(certificate, forKey: certificateKey(for: tv))
            pairingConnection = nil
            connection.cancel()
            pairingStage = .idle
            DispatchQueue.main.async { self.onPairingCodeRequested?(nil) }
            reportStatus("Paired with \(tv.name). Connecting remote…")
            connectRemote(to: tv, expectedCertificate: certificate)
        default:
            break
        }
    }

    private func processRemote(_ bytes: Data, connection: NWConnection) {
        guard let fields = Self.parseFields(bytes) else {
            fail("The TV sent an invalid remote message.", pairing: false, candidate: connection)
            return
        }
        if let imeStatus = fields.first(where: { $0.number == 21 })?.bytes,
           let counters = Self.parseFields(imeStatus) {
            imeCounter = counters.first(where: { $0.number == 1 })?.integer ?? imeCounter
            imeFieldCounter = counters.first(where: { $0.number == 2 })?.integer ?? imeFieldCounter
        }
        if let imeRequest = fields.first(where: { $0.number == 20 })?.bytes,
           let parts = Self.parseFields(imeRequest),
           let appInfo = parts.first(where: { $0.number == 1 })?.bytes,
           let appFields = Self.parseFields(appInfo),
           let package = appFields.first(where: { $0.number == 12 })?.bytes,
           let packageName = String(data: package, encoding: .utf8) {
            DispatchQueue.main.async { self.onCurrentAppChanged?(packageName) }
        }
        guard let message = fields.first(where: { [1, 2, 8, 40, 50].contains($0.number) && $0.bytes != nil }) else { return }
        switch message.number {
        case 1:
            guard let config = Self.parseFields(message.bytes ?? Data()),
                  let supported = config.first(where: { $0.number == 1 })?.integer else { return }
            let requested: UInt64 = (1 << 0) | (1 << 1) | (1 << 2) | (1 << 5) | (1 << 6) | (1 << 9)
            activeFeatures = supported & requested
            var deviceInfo = Data()
            deviceInfo.append(Self.varintField(1, 1))
            deviceInfo.append(Self.bytesField(4, Data("1".utf8)))
            deviceInfo.append(Self.bytesField(5, Data("io.tvlink.app".utf8)))
            deviceInfo.append(Self.bytesField(6, Data("0.1.0".utf8)))
            var response = Data()
            response.append(Self.varintField(1, activeFeatures))
            response.append(Self.bytesField(2, deviceInfo))
            sendRemote(payloadField: 1, payload: response, over: connection)
        case 2:
            var response = Data()
            response.append(Self.varintField(1, activeFeatures))
            sendRemote(payloadField: 2, payload: response, over: connection)
        case 8:
            guard let ping = Self.parseFields(message.bytes ?? Data()),
                  let value = ping.first(where: { $0.number == 1 })?.integer else { return }
            sendRemote(payloadField: 9, payload: Self.varintField(1, value), over: connection)
        case 40:
            let name = currentTV?.name
            DispatchQueue.main.async { self.onConnectionChanged?(true, name) }
            reportStatus("Remote connected to \(name ?? "TV").")
        case 50:
            guard let volume = Self.parseFields(message.bytes ?? Data()) else { return }
            let maximum = Int(volume.first(where: { $0.number == 6 })?.integer ?? 0)
            let level = Int(volume.first(where: { $0.number == 7 })?.integer ?? 0)
            let muted = (volume.first(where: { $0.number == 8 })?.integer ?? 0) != 0
            DispatchQueue.main.async { self.onVolumeChanged?(level, maximum, muted) }
        default:
            break
        }
    }

    private func sendPairing(payloadField: UInt64, payload: Data, over connection: NWConnection) {
        var outer = Data()
        outer.append(Self.varintField(1, 2))
        outer.append(Self.varintField(2, 200))
        outer.append(Self.bytesField(payloadField, payload))
        connection.send(content: Self.delimit(outer), completion: .contentProcessed { [weak self, weak connection] error in
            guard let self, let connection, let error else { return }
            self.fail(error.localizedDescription, pairing: true, candidate: connection)
        })
    }

    private func sendRemote(payloadField: UInt64, payload: Data, over connection: NWConnection) {
        connection.send(content: Self.delimit(Self.bytesField(payloadField, payload)), completion: .contentProcessed { [weak self, weak connection] error in
            guard let self, let connection, let error else { return }
            self.fail(error.localizedDescription, pairing: false, candidate: connection)
        })
    }

    private func makeTLSParameters(expectedCertificate: Data?) throws -> NWParameters {
        guard let identity else { throw RemoteClientError.identityMissing }
        let tls = NWProtocolTLS.Options()
        if let localIdentity = sec_identity_create(identity) {
            sec_protocol_options_set_local_identity(tls.securityProtocolOptions, localIdentity)
        } else {
            throw RemoteClientError.identityMissing
        }
        sec_protocol_options_set_min_tls_protocol_version(tls.securityProtocolOptions, .TLSv12)
        sec_protocol_options_set_verify_block(tls.securityProtocolOptions, { [weak self] _, trust, complete in
            let secTrust = sec_trust_copy_ref(trust).takeRetainedValue()
            guard let certificate = (SecTrustCopyCertificateChain(secTrust) as? [SecCertificate])?.first else {
                complete(false)
                return
            }
            let data = SecCertificateCopyData(certificate) as Data
            if let expectedCertificate, expectedCertificate != data {
                complete(false)
                return
            }
            self?.serverCertificate = data
            complete(true)
        }, queue)
        let tcp = NWProtocolTCP.Options()
        tcp.noDelay = true
        return NWParameters(tls: tls, tcp: tcp)
    }

    private func loadIdentity() {
        guard let url = Bundle.main.url(forResource: "RemoteIdentity", withExtension: "p12"),
              let data = try? Data(contentsOf: url) else { return }
        var imported: CFArray?
        let status = SecPKCS12Import(data as CFData, [kSecImportExportPassphrase as String: identityPassphrase] as CFDictionary, &imported)
        guard status == errSecSuccess,
              let item = (imported as? [[String: Any]])?.first,
              let identityValue = item[kSecImportItemIdentity as String] else { return }
        let identity = identityValue as! SecIdentity
        self.identity = identity
        var certificate: SecCertificate?
        guard SecIdentityCopyCertificate(identity, &certificate) == errSecSuccess,
              let certificate,
              let publicKey = SecCertificateCopyKey(certificate),
              let external = SecKeyCopyExternalRepresentation(publicKey, nil) as Data?,
              let key = Self.parseRSAPublicKeyDER(external) else { return }
        self.clientPublicKey = (key.modulus, key.exponent)
    }

    private func fail(_ message: String, pairing: Bool, candidate: NWConnection) {
        let current = pairing ? pairingConnection : remoteConnection
        guard current === candidate else { return }
        if pairing { pairingConnection = nil } else { remoteConnection = nil }
        candidate.cancel()
        pairingStage = .idle
        if pairing {
            DispatchQueue.main.async { self.onPairingCodeRequested?(nil) }
        } else {
            DispatchQueue.main.async { self.onConnectionChanged?(false, nil) }
            scheduleRemoteReconnect()
        }
        reportStatus(message)
    }

    private func closeConnections() {
        pairingConnection?.cancel()
        remoteConnection?.cancel()
        pairingConnection = nil
        remoteConnection = nil
        pairingStage = .idle
        incomingData.removeAll(keepingCapacity: true)
    }

    private func scheduleRemoteReconnect() {
        guard shouldReconnectRemote, let tv = currentTV,
              let certificate = UserDefaults.standard.data(forKey: certificateKey(for: tv)) else { return }
        remoteReconnectAttempt += 1
        let delay = min(pow(2.0, Double(min(remoteReconnectAttempt, 4))), 15.0)
        let work = DispatchWorkItem { [weak self] in
            guard let self, self.shouldReconnectRemote else { return }
            self.connectRemote(to: tv, expectedCertificate: certificate)
        }
        remoteReconnectWorkItem?.cancel()
        remoteReconnectWorkItem = work
        queue.asyncAfter(deadline: .now() + delay, execute: work)
    }

    private func reportStatus(_ value: String) {
        DispatchQueue.main.async { self.onStatusChanged?(value) }
    }

    private func certificateKey(for tv: RemoteTV) -> String {
        pairedCertificatePrefix + tv.id
    }

    // MARK: Protobuf wire helpers

    private static func varintField(_ number: UInt64, _ value: UInt64) -> Data {
        var data = Data()
        appendVarint((number << 3) | 0, to: &data)
        appendVarint(value, to: &data)
        return data
    }

    private static func bytesField(_ number: UInt64, _ value: Data) -> Data {
        var data = Data()
        appendVarint((number << 3) | 2, to: &data)
        appendVarint(UInt64(value.count), to: &data)
        data.append(value)
        return data
    }

    private static func appendVarint(_ value: UInt64, to data: inout Data) {
        var value = value
        while value >= 0x80 {
            data.append(UInt8(value & 0x7F) | 0x80)
            value >>= 7
        }
        data.append(UInt8(value))
    }

    private static func delimit(_ message: Data) -> Data {
        var framed = Data()
        appendVarint(UInt64(message.count), to: &framed)
        framed.append(message)
        return framed
    }

    private static func takeDelimitedMessage(from data: inout Data) -> Data? {
        var value: UInt64 = 0
        var shift: UInt64 = 0
        var lengthBytes = 0
        for byte in data.prefix(5) {
            value |= UInt64(byte & 0x7F) << shift
            lengthBytes += 1
            if byte & 0x80 == 0 { break }
            shift += 7
        }
        guard lengthBytes > 0, lengthBytes <= 5,
              data.count >= lengthBytes,
              data[lengthBytes - 1] & 0x80 == 0,
              value <= 65_536 else { return nil }
        let end = lengthBytes + Int(value)
        guard data.count >= end else { return nil }
        let message = data.subdata(in: lengthBytes..<end)
        data.removeSubrange(0..<end)
        return message
    }

    private struct ProtoField {
        let number: UInt64
        let integer: UInt64?
        let bytes: Data?
    }

    private static func parseFields(_ data: Data) -> [ProtoField]? {
        var index = 0
        var fields: [ProtoField] = []
        while index < data.count {
            guard let (tag, next) = readVarint(data, from: index) else { return nil }
            index = next
            let number = tag >> 3
            guard number != 0 else { return nil }
            switch tag & 7 {
            case 0:
                guard let (value, end) = readVarint(data, from: index) else { return nil }
                fields.append(ProtoField(number: number, integer: value, bytes: nil))
                index = end
            case 1:
                guard index + 8 <= data.count else { return nil }
                index += 8
            case 2:
                guard let (length, end) = readVarint(data, from: index),
                      length <= UInt64(data.count), end + Int(length) <= data.count else { return nil }
                fields.append(ProtoField(number: number, integer: nil, bytes: data.subdata(in: end..<(end + Int(length)))))
                index = end + Int(length)
            case 5:
                guard index + 4 <= data.count else { return nil }
                index += 4
            default:
                return nil
            }
        }
        return fields
    }

    private static func readVarint(_ data: Data, from start: Int) -> (UInt64, Int)? {
        var value: UInt64 = 0
        var shift: UInt64 = 0
        var index = start
        while index < data.count && index - start < 10 {
            let byte = data[index]
            value |= UInt64(byte & 0x7F) << shift
            index += 1
            if byte & 0x80 == 0 { return (value, index) }
            shift += 7
        }
        return nil
    }

    private static func decodeHex(_ string: String) -> Data? {
        guard string.count.isMultiple(of: 2) else { return nil }
        var result = Data()
        var index = string.startIndex
        while index < string.endIndex {
            let end = string.index(index, offsetBy: 2)
            guard let byte = UInt8(string[index..<end], radix: 16) else { return nil }
            result.append(byte)
            index = end
        }
        return result
    }

    private static func rsaPublicKey(from certificateDER: Data) -> (modulus: Data, exponent: Data)? {
        guard let certificate = SecCertificateCreateWithData(nil, certificateDER as CFData),
              let key = SecCertificateCopyKey(certificate),
              let raw = SecKeyCopyExternalRepresentation(key, nil) as Data? else { return nil }
        return parseRSAPublicKeyDER(raw)
    }

    private static func parseRSAPublicKeyDER(_ rawDER: Data) -> (modulus: Data, exponent: Data)? {
        guard let sequence = readDERElement(rawDER, at: 0), sequence.tag == 0x30, sequence.end == rawDER.count,
              let modulus = readDERElement(rawDER, at: sequence.contentStart), modulus.tag == 0x02,
              let exponent = readDERElement(rawDER, at: modulus.end), exponent.tag == 0x02,
              exponent.end == sequence.end else { return nil }
        return (stripLeadingZeros(rawDER.subdata(in: modulus.contentStart..<modulus.end)),
                stripLeadingZeros(rawDER.subdata(in: exponent.contentStart..<exponent.end)))
    }

    private static func readDERElement(_ data: Data, at offset: Int) -> (tag: UInt8, contentStart: Int, end: Int)? {
        guard offset + 2 <= data.count else { return nil }
        let tag = data[offset]
        var cursor = offset + 1
        let firstLength = data[cursor]
        cursor += 1
        var length = 0
        if firstLength & 0x80 == 0 {
            length = Int(firstLength)
        } else {
            let count = Int(firstLength & 0x7F)
            guard count > 0, count <= 4, cursor + count <= data.count else { return nil }
            for _ in 0..<count {
                length = (length << 8) | Int(data[cursor])
                cursor += 1
            }
        }
        guard length >= 0, cursor + length <= data.count else { return nil }
        return (tag, cursor, cursor + length)
    }

    private static func stripLeadingZeros(_ data: Data) -> Data {
        var data = data
        while data.count > 1 && data.first == 0 { data.removeFirst() }
        return data
    }
}

private enum RemoteClientError: LocalizedError {
    case identityMissing

    var errorDescription: String? {
        switch self {
        case .identityMissing: return "The remote certificate identity is unavailable."
        }
    }
}
