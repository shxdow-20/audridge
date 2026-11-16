import SwiftUI

struct ContentView: View {
    @EnvironmentObject private var model: TVLinkModel
    @State private var remoteCode = ""
    @State private var appLink = ""
    @State private var remoteText = ""

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 24) {
                    header
                    connectionCard
                    discoverySection
                    remoteSection
                    if model.isConnected {
                        playbackSection
                        outputSection
                    }
                }
                .padding(.horizontal, 24)
                .padding(.vertical, 20)
                .frame(maxWidth: 760, alignment: .leading)
                .frame(maxWidth: .infinity)
            }
            .background(Color(red: 0.055, green: 0.085, blue: 0.125).ignoresSafeArea())
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    NavigationLink {
                        StatsView()
                    } label: {
                        Label("Stats", systemImage: "waveform.path.ecg")
                    }
                }
            }
        }
        .tint(Color(red: 0.30, green: 0.55, blue: 0.96))
    }

    private var header: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Audridge")
                .font(.system(size: 34, weight: .bold, design: .rounded))
                .foregroundStyle(.white)
            Text("Listen to your TV through wired earphones connected to this iPhone.")
                .font(.body)
                .foregroundStyle(.white.opacity(0.72))
        }
    }

    private var connectionCard: some View {
        HStack(spacing: 14) {
            Image(systemName: model.isConnected ? "dot.radiowaves.left.and.right" : "wifi")
                .font(.system(size: 22, weight: .semibold))
                .foregroundStyle(Color(red: 0.30, green: 0.55, blue: 0.96))
                .frame(width: 44, height: 44)
                .background(.white.opacity(0.08), in: RoundedRectangle(cornerRadius: 14))
            VStack(alignment: .leading, spacing: 4) {
                Text(model.connectedTVName ?? "TV connection")
                    .font(.headline)
                    .foregroundStyle(.white)
                Text(model.connectionStatus)
                    .font(.subheadline)
                    .foregroundStyle(.white.opacity(0.65))
            }
            Spacer(minLength: 8)
            if model.isConnected {
                Button("Disconnect", role: .destructive) {
                    model.disconnect()
                }
                .buttonStyle(.bordered)
            }
        }
        .padding(16)
        .background(.white.opacity(0.06), in: RoundedRectangle(cornerRadius: 20))
    }

    private var discoverySection: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text("TVs on your network")
                    .font(.title3.weight(.semibold))
                    .foregroundStyle(.white)
                Spacer()
                Button {
                    model.startDiscovery()
                } label: {
                    Label("Scan", systemImage: "arrow.clockwise")
                }
                .buttonStyle(.bordered)
            }

            if model.discoveredTVs.isEmpty {
                Text("Open Audridge Audio Bridge on the TV and connect both devices to the same Wi-Fi.")
                    .font(.subheadline)
                    .foregroundStyle(.white.opacity(0.62))
                    .padding(16)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(.white.opacity(0.04), in: RoundedRectangle(cornerRadius: 16))
            } else {
                ForEach(model.discoveredTVs) { tv in
                    Button {
                        model.connect(to: tv)
                    } label: {
                        HStack {
                            Image(systemName: "tv")
                                .foregroundStyle(Color(red: 0.45, green: 0.85, blue: 0.78))
                            Text(tv.name)
                                .foregroundStyle(.white)
                            Spacer()
                            Image(systemName: "chevron.right")
                                .font(.caption.weight(.bold))
                                .foregroundStyle(.white.opacity(0.45))
                        }
                        .padding(16)
                        .background(.white.opacity(0.06), in: RoundedRectangle(cornerRadius: 16))
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }

    private var playbackSection: some View {
        VStack(alignment: .leading, spacing: 16) {
            HStack {
                VStack(alignment: .leading, spacing: 5) {
                    Text(model.isPlaying ? "Listening" : "Paused")
                        .font(.title3.weight(.semibold))
                        .foregroundStyle(.white)
                    Text("\(Int(model.bufferMilliseconds.rounded())) ms buffered")
                        .font(.subheadline.monospacedDigit())
                        .foregroundStyle(.white.opacity(0.65))
                }
                Spacer()
                Button {
                    model.togglePlayback()
                } label: {
                    Label(model.isPlaying ? "Pause" : "Listen", systemImage: model.isPlaying ? "pause.fill" : "play.fill")
                        .font(.headline)
                        .frame(minWidth: 126)
                }
                .buttonStyle(.borderedProminent)
                .disabled(!model.isConnected)
            }

            ProgressView(value: min(model.bufferMilliseconds, Double(model.targetBufferMilliseconds)), total: Double(model.targetBufferMilliseconds))
                .tint(Color(red: 0.30, green: 0.55, blue: 0.96))

            VStack(alignment: .leading, spacing: 10) {
                HStack {
                    Text("Buffer target")
                    Spacer()
                    Text("\(model.targetBufferMilliseconds) ms")
                        .monospacedDigit()
                        .foregroundStyle(.white.opacity(0.7))
                }
                .font(.subheadline)
                .foregroundStyle(.white)
                Slider(
                    value: Binding(
                        get: { Double(model.targetBufferMilliseconds) },
                        set: { model.targetBufferMilliseconds = Int($0.rounded()) }
                    ),
                    in: 50...500,
                    step: 25
                )
            }

            Toggle("Mute TV while listening", isOn: $model.muteTVWhileListening)
                .toggleStyle(SwitchToggleStyle(tint: Color(red: 0.45, green: 0.85, blue: 0.78)))
                .foregroundStyle(.white)
                .disabled(!model.isRemoteConnected)
            if !model.isRemoteConnected {
                Text("Pair the TV remote below to mute and restore TV sound automatically.")
                    .font(.caption)
                    .foregroundStyle(.white.opacity(0.55))
            }
        }
        .padding(18)
        .background(.white.opacity(0.06), in: RoundedRectangle(cornerRadius: 20))
    }

    private var remoteSection: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                Text("TV remote")
                    .font(.title3.weight(.semibold))
                    .foregroundStyle(.white)
                Spacer()
                if model.isRemoteConnected {
                    Button("Disconnect") { model.disconnectRemote() }
                        .buttonStyle(.bordered)
                } else {
                    Button {
                        model.refreshRemoteDiscovery()
                    } label: {
                        Label("Scan", systemImage: "arrow.clockwise")
                    }
                    .buttonStyle(.bordered)
                }
            }

            Text(model.remoteStatus)
                .font(.subheadline)
                .foregroundStyle(.white.opacity(0.65))

            if let pairingName = model.remotePairingTVName {
                HStack(spacing: 10) {
                    TextField("6-character code", text: $remoteCode)
                        .textInputAutocapitalization(.characters)
                        .autocorrectionDisabled()
                        .keyboardType(.asciiCapable)
                        .textFieldStyle(.roundedBorder)
                    Button("Pair") {
                        model.submitRemotePairingCode(remoteCode)
                        remoteCode = ""
                    }
                    .buttonStyle(.borderedProminent)
                    .disabled(remoteCode.count != 6)
                }
                Text("The code is shown on \(pairingName). It pairs this iPhone for future remote use.")
                    .font(.caption)
                    .foregroundStyle(.white.opacity(0.55))
            }

            if model.isRemoteConnected {
                Button {
                    model.launchRemoteApp(link: "tvlink://bridge/start")
                } label: {
                    Label("Start TV audio bridge", systemImage: "waveform")
                        .frame(maxWidth: .infinity, minHeight: 44)
                }
                .buttonStyle(.borderedProminent)
                Text("Approve Android’s capture prompt on the TV. Then connect to its audio bridge above.")
                    .font(.caption)
                    .foregroundStyle(.white.opacity(0.55))

                remoteKeypad
                if !model.remoteCurrentApp.isEmpty {
                    Text("Text field: \(model.remoteCurrentApp)")
                        .font(.caption)
                        .foregroundStyle(.white.opacity(0.55))
                }
                HStack(spacing: 10) {
                    TextField("Type on TV", text: $remoteText)
                        .textFieldStyle(.roundedBorder)
                    Button("Send") {
                        model.sendRemoteText(remoteText)
                        remoteText = ""
                    }
                    .buttonStyle(.borderedProminent)
                    .disabled(remoteText.isEmpty)
                }
                HStack(spacing: 10) {
                    TextField("App link", text: $appLink)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .keyboardType(.URL)
                        .textFieldStyle(.roundedBorder)
                    Button("Open") {
                        model.launchRemoteApp(link: appLink)
                    }
                    .buttonStyle(.borderedProminent)
                    .disabled(appLink.isEmpty)
                }
            } else if !model.remoteTVs.isEmpty {
                ForEach(model.remoteTVs) { tv in
                    Button {
                        model.connectRemote(to: tv)
                    } label: {
                        HStack {
                            Image(systemName: "tv")
                                .foregroundStyle(Color(red: 0.30, green: 0.55, blue: 0.96))
                            Text(tv.name).foregroundStyle(.white)
                            Spacer()
                            Image(systemName: "chevron.right")
                                .font(.caption.weight(.bold))
                                .foregroundStyle(.white.opacity(0.45))
                        }
                        .padding(12)
                        .background(.white.opacity(0.05), in: RoundedRectangle(cornerRadius: 14))
                    }
                    .buttonStyle(.plain)
                }
            } else {
                Text("The remote is found separately from audio. Make sure the iPhone and TV share Wi-Fi.")
                    .font(.caption)
                    .foregroundStyle(.white.opacity(0.55))
            }
        }
        .padding(18)
        .background(.white.opacity(0.06), in: RoundedRectangle(cornerRadius: 20))
    }

    private var remoteKeypad: some View {
        VStack(spacing: 14) {
            HStack(spacing: 12) {
                Spacer()
                remoteKey("Up", icon: "chevron.up", key: 19)
                Spacer()
            }
            HStack(spacing: 12) {
                remoteKey("Left", icon: "chevron.left", key: 21)
                remoteKey("Select", icon: "circle.fill", key: 23)
                remoteKey("Right", icon: "chevron.right", key: 22)
            }
            HStack(spacing: 12) {
                remoteKey("Back", icon: "arrow.uturn.backward", key: 4)
                remoteKey("Down", icon: "chevron.down", key: 20)
                remoteKey("Home", icon: "house", key: 3)
            }
            HStack(spacing: 12) {
                remoteKey("Vol −", icon: "speaker.minus", key: 25)
                remoteKey("Mute", icon: model.remoteIsMuted ? "speaker.slash.fill" : "speaker.slash", key: 164)
                remoteKey("Vol +", icon: "speaker.plus", key: 24)
            }
            HStack(spacing: 12) {
                remoteKey("Play / Pause", icon: "playpause", key: 85)
                remoteKey("Power", icon: "power", key: 26)
            }
            Text("Swipe to move one step in a direction")
                .font(.caption)
                .foregroundStyle(.white.opacity(0.55))
            RoundedRectangle(cornerRadius: 14)
                .fill(.white.opacity(0.05))
                .frame(height: 92)
                .overlay(Text("Touchpad").font(.caption).foregroundStyle(.white.opacity(0.4)))
                .gesture(
                    DragGesture(minimumDistance: 18)
                        .onEnded { value in
                            let dx = value.translation.width
                            let dy = value.translation.height
                            if abs(dx) > abs(dy) {
                                model.sendRemoteKey(dx < 0 ? 21 : 22)
                            } else {
                                model.sendRemoteKey(dy < 0 ? 19 : 20)
                            }
                        }
                )
            if model.remoteVolumeMaximum > 0 {
                Text("TV volume: \(model.remoteVolumeLevel) / \(model.remoteVolumeMaximum)")
                    .font(.caption.monospacedDigit())
                    .foregroundStyle(.white.opacity(0.55))
            }
        }
        .padding(.top, 4)
    }

    private func remoteKey(_ title: String, icon: String, key: Int) -> some View {
        RemoteKeyButton(title: title, icon: icon, keyCode: key) { code, direction in
            model.sendRemoteKey(code, direction: direction)
        }
    }

    private var outputSection: some View {
        HStack(spacing: 14) {
            Image(systemName: "headphones")
                .font(.system(size: 20, weight: .semibold))
                .foregroundStyle(Color(red: 0.30, green: 0.55, blue: 0.96))
                .frame(width: 42, height: 42)
                .background(.white.opacity(0.08), in: RoundedRectangle(cornerRadius: 14))
            VStack(alignment: .leading, spacing: 4) {
                Text("Audio output")
                    .font(.headline)
                    .foregroundStyle(.white)
                Text(model.outputRoute)
                    .font(.subheadline)
                    .foregroundStyle(.white.opacity(0.65))
            }
            Spacer()
            Text("\(Int(model.actualSampleRate.rounded())) Hz")
                .font(.caption.monospacedDigit())
                .foregroundStyle(.white.opacity(0.55))
        }
        .padding(16)
        .background(.white.opacity(0.06), in: RoundedRectangle(cornerRadius: 20))
    }
}

private struct RemoteKeyButton: View {
    let title: String
    let icon: String
    let keyCode: Int
    let send: (Int, Int) -> Void
    @State private var longPressWorkItem: DispatchWorkItem? = nil
    @State private var longPressStarted = false

    var body: some View {
        VStack(spacing: 5) {
            Image(systemName: icon).font(.system(size: 18, weight: .semibold))
            Text(title).font(.caption2)
        }
        .foregroundStyle(.white)
        .frame(maxWidth: .infinity, minHeight: 54)
        .background(.white.opacity(0.08), in: RoundedRectangle(cornerRadius: 14))
        .contentShape(RoundedRectangle(cornerRadius: 14))
        .onTapGesture {
            if !longPressStarted { send(keyCode, 3) }
        }
        .onLongPressGesture(minimumDuration: 0.45, pressing: handlePressing, perform: {})
        .accessibilityElement()
        .accessibilityLabel(title)
        .accessibilityAddTraits(.isButton)
    }

    private func handlePressing(_ pressing: Bool) {
        if pressing {
            longPressStarted = false
            let work = DispatchWorkItem {
                send(keyCode, 1)
                longPressStarted = true
            }
            longPressWorkItem = work
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.45, execute: work)
        } else {
            longPressWorkItem?.cancel()
            longPressWorkItem = nil
            if longPressStarted {
                send(keyCode, 2)
                longPressStarted = false
            }
        }
    }
}

private struct StatsView: View {
    @EnvironmentObject private var model: TVLinkModel

    var body: some View {
        List {
            LabeledContent("Bitrate", value: "\(Int((model.actualSampleRate * 2 * 16 / 1000).rounded())) kbps")
            LabeledContent("Sample rate", value: "\(Int(model.actualSampleRate.rounded())) Hz")
            LabeledContent("Channels", value: "2")
            LabeledContent("Buffer", value: "\(Int(model.bufferMilliseconds.rounded())) ms")
            LabeledContent("Receiver delay estimate", value: "\(Int(model.estimatedReceiverDelayMilliseconds.rounded())) ms")
            LabeledContent("Dropped frames", value: "\(model.droppedFrames)")
            LabeledContent("Inserted frames", value: "\(model.insertedFrames)")
            LabeledContent("Sequence gaps", value: "\(model.sequenceGaps)")
            LabeledContent("Underrun samples", value: "\(model.underrunSamples)")
            LabeledContent("Received packets", value: "\(model.receivedPackets)")
        }
        .navigationTitle("Stream stats")
        .navigationBarTitleDisplayMode(.inline)
    }
}
