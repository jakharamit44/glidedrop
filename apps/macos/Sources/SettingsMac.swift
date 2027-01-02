import AppKit
import SwiftUI

struct MacSettingsTabItem: Identifiable {
    let idx: Int
    let id: String
    let title: String
    let icon: String
}

struct MacSettingsView: View {
    @ObservedObject var vm: MacGlideDropViewModel
    let isWide: Bool

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.colorSchemeContrast) private var contrast
    @State private var isDraggingGlassSlider = false
    @FocusState private var glassSliderFocused: Bool
    @FocusState private var deviceNameFocused: Bool
    @FocusState private var relayUrlFocused: Bool
    @FocusState private var localSendPinFocused: Bool

    private var p: MacThemePalette { vm.palette }

    private let tabs: [MacSettingsTabItem] = [
        MacSettingsTabItem(idx: 0, id: "general", title: "General", icon: "slider.horizontal.3"),
        MacSettingsTabItem(idx: 1, id: "sharing", title: "Sharing", icon: "dot.radiowaves.left.and.right"),
        MacSettingsTabItem(idx: 2, id: "security", title: "Security", icon: "lock.shield.fill"),
        MacSettingsTabItem(idx: 3, id: "storage", title: "Storage", icon: "internaldrive.fill"),
        MacSettingsTabItem(idx: 4, id: "about", title: "About", icon: "info.circle.fill")
    ]

    var body: some View {
        let safeIdx = max(0, min(tabs.count - 1, vm.selectedSettingsTab))
        VStack(alignment: .leading, spacing: 10) {
            if isWide {
                segmentedCapsuleSelector(
                    options: tabs.map { (id: $0.id, title: $0.title, icon: $0.icon) },
                    activeIndex: safeIdx,
                    height: 38
                ) { item in
                    let tabIdx = tabs.first(where: { $0.id == item.id })?.idx ?? 0
                    segmentedOptionButton(
                        title: item.title,
                        icon: item.icon,
                        active: safeIdx == tabIdx
                    ) {
                        vm.selectedSettingsTab = tabIdx
                    }
                }
            } else {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 6) {
                        ForEach(tabs) { tab in
                            let active = (safeIdx == tab.idx)
                            Button(action: { vm.selectedSettingsTab = tab.idx }) {
                                HStack(spacing: 5) {
                                    Image(systemName: tab.icon)
                                        .font(.system(size: 12, weight: .semibold))
                                        .accessibilityHidden(true)
                                    Text(tab.title)
                                        .font(.system(size: 12, weight: active ? .bold : .semibold))
                                }
                                .foregroundColor(active ? .white : p.textSecondary)
                                .padding(.horizontal, 13)
                                .padding(.vertical, 8)
                                .background(
                                    Capsule()
                                        .fill(active ? p.indigo : p.bgSubtle)
                                        .overlay(
                                            Capsule().stroke(
                                                active ? Color.clear : p.borderControl,
                                                lineWidth: 0.75
                                            )
                                        )
                                )
                            }
                            .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                            .accessibilityAddTraits(active ? .isSelected : [])
                        }
                    }
                    .padding(.leading, 2)
                    .padding(.trailing, 18)
                }
                .mask(
                    LinearGradient(
                        stops: [
                            .init(color: .black, location: 0.0),
                            .init(color: .black, location: 0.90),
                            .init(color: .clear, location: 1.0)
                        ],
                        startPoint: .leading,
                        endPoint: .trailing
                    )
                )
            }

            Group {
                switch safeIdx {
                case 0:
                    generalTab
                case 1:
                    sharingTab
                case 2:
                    securityTab
                case 3:
                    storageTab
                default:
                    aboutTab
                }
            }
            .animation(reduceMotion ? nil : .easeOut(duration: 0.16), value: safeIdx)
        }
    }

    // MARK: - Tab 0: General (Appearance + Device Name + AI)

    @ViewBuilder
    private var generalTab: some View {
        if isWide {
            HStack(alignment: .top, spacing: 16) {
                appearanceCard
                    .frame(maxWidth: .infinity)
                VStack(alignment: .leading, spacing: 14) {
                    deviceIdentityCard
                    aiSubsystemCard
                }
                .frame(maxWidth: .infinity)
            }
        } else {
            VStack(alignment: .leading, spacing: 14) {
                appearanceCard
                deviceIdentityCard
                aiSubsystemCard
            }
        }
    }

    private var appearanceCard: some View {
        let modes: [(id: String, title: String, icon: String)] = [
            ("light", "Light", "sun.max.fill"),
            ("dark", "Dark", "moon.stars.fill"),
            ("system", "System", "circle.lefthalf.filled")
        ]
        let activeIdx = modes.firstIndex(where: { $0.id == vm.themeMode }) ?? 2

        let bgOptions: [(id: String, title: String, icon: String)] = [
            ("minimal", "Clean", "rectangle.portrait"),
            ("ribbons", "Waves", "water.waves"),
            ("aurora", "Classic", "sparkles")
        ]
        let activeBgIdx = bgOptions.firstIndex(where: { $0.id == normalizeBackgroundStyle(vm.backgroundStyle) }) ?? 0

        let pct = Int((vm.glassIntensity * 100.0).rounded())
        let glassBadgeText: String = {
            if pct <= 2 { return "Off" }
            if pct < 45 { return "Subtle \(pct)%" }
            if pct < 85 { return "Balanced \(pct)%" }
            return "Vivid \(pct)%"
        }()

        return VStack(alignment: .leading, spacing: 10) {
            VStack(alignment: .leading, spacing: 7) {
                Text("Appearance")
                    .font(.system(size: 14.5, weight: .bold))
                    .foregroundColor(p.textPrimary)
                Text("Choose Light, Dark, or follow macOS appearance automatically.")
                    .font(.system(size: 12))
                    .foregroundColor(p.textSecondary)

                segmentedCapsuleSelector(options: modes, activeIndex: activeIdx, height: 36) { item in
                    segmentedOptionButton(
                        title: item.title,
                        icon: item.icon,
                        active: vm.themeMode == item.id
                    ) {
                        vm.setThemeMode(item.id)
                    }
                }
            }

            Rectangle().fill(p.border.opacity(0.55)).frame(height: 0.75)

            VStack(alignment: .leading, spacing: 7) {
                Text("Background")
                    .font(.system(size: 13.5, weight: .bold))
                    .foregroundColor(p.textPrimary)
                Text("Choose Clean studio, Waves, or Classic backdrop.")
                    .font(.system(size: 12))
                    .foregroundColor(p.textSecondary)

                segmentedCapsuleSelector(options: bgOptions, activeIndex: activeBgIdx, height: 36) { item in
                    segmentedOptionButton(
                        title: item.title,
                        icon: item.icon,
                        active: normalizeBackgroundStyle(vm.backgroundStyle) == item.id
                    ) {
                        vm.setBackgroundStyle(item.id)
                    }
                }
            }

            Rectangle().fill(p.border.opacity(0.55)).frame(height: 0.75)

            VStack(alignment: .leading, spacing: 7) {
                HStack(alignment: .center, spacing: 6) {
                    Text("Liquid Glass")
                        .font(.system(size: 13.5, weight: .bold))
                        .foregroundColor(p.textPrimary)
                    Spacer(minLength: 4)
                    glassPresetChip(title: "Off", value: 0.0)
                    glassPresetChip(title: "Balanced", value: 0.75)
                    glassPresetChip(title: "Max", value: 1.0)
                    Text(glassBadgeText)
                        .font(.system(size: 11.5, weight: .bold))
                        .foregroundColor(pct <= 2 ? p.textSecondary : p.indigoText)
                        .padding(.horizontal, 9)
                        .padding(.vertical, 3)
                        .background(Capsule().fill(pct <= 2 ? p.bgSubtle : p.indigoSubtle))
                }

                if normalizeGlassStyle(vm.glassStyle) == "crystal" && vm.glassIntensity > 0.02 && !reduceTransparency && contrast != .increased {
                    crystalGlassSlider(pct: pct)
                } else {
                    Slider(
                        value: Binding(
                            get: { vm.glassIntensity },
                            set: { vm.setGlassIntensity($0) }
                        ),
                        in: 0.0...1.0
                    )
                    .tint(p.indigo)
                    .accessibilityLabel("Liquid Glass Intensity")
                }

                let glassStyleOptions: [(id: String, title: String, icon: String)] = [
                    ("frosted", "Frosted", "aqi.medium"),
                    ("crystal", "Crystal", "drop.fill")
                ]
                let activeGlassStyleIdx = glassStyleOptions.firstIndex(where: { $0.id == normalizeGlassStyle(vm.glassStyle) }) ?? 0

                VStack(alignment: .leading, spacing: 5) {
                    Text("Glass Style")
                        .font(.system(size: 12.5, weight: .semibold))
                        .foregroundColor(p.textPrimary)

                    segmentedCapsuleSelector(options: glassStyleOptions, activeIndex: activeGlassStyleIdx, height: 36) { item in
                        segmentedOptionButton(
                            title: item.title,
                            icon: item.icon,
                            active: normalizeGlassStyle(vm.glassStyle) == item.id
                        ) {
                            if reduceMotion {
                                vm.setGlassStyle(item.id)
                            } else {
                                withAnimation(.easeOut(duration: 0.18)) {
                                    vm.setGlassStyle(item.id)
                                }
                            }
                        }
                    }
                }

                Text("Frosted balances readability; Crystal uses clear droplet refraction with prismatic edges.")
                    .font(.system(size: 11.5))
                    .foregroundColor(p.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .padding(12)
        .macContentCard(cornerRadius: 22, palette: p)
    }

    private var deviceIdentityCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Device Identity")
                .font(.system(size: 14.5, weight: .bold))
                .foregroundColor(p.textPrimary)
            Text("Shown to nearby GlideDrop, LocalSend, and Quick Share devices.")
                .font(.system(size: 12))
                .foregroundColor(p.textSecondary)
            HStack(spacing: 8) {
                TextField("Device Name", text: $vm.editingDeviceName)
                    .textFieldStyle(.plain)
                    .font(.system(size: 12.5))
                    .foregroundColor(p.textPrimary)
                    .focused($deviceNameFocused)
                    .onSubmit { vm.saveDeviceName() }
                    .padding(.horizontal, 10)
                    .padding(.vertical, 6.5)
                    .background(
                        RoundedRectangle(cornerRadius: 8, style: .continuous)
                            .fill(p.bgSubtle)
                            .overlay(
                                RoundedRectangle(cornerRadius: 8, style: .continuous)
                                    .stroke(deviceNameFocused ? p.indigo : p.borderControl, lineWidth: deviceNameFocused ? 1.5 : 0.85)
                            )
                    )
                    .accessibilityLabel("Device Name")
                Button(action: { vm.saveDeviceName() }) {
                    Text("Save Name")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundColor(.white)
                        .padding(.horizontal, 14)
                        .padding(.vertical, 6.5)
                        .background(Capsule().fill(p.indigo))
                }
                .buttonStyle(MacScaleButtonStyle(isCapsule: true))
            }
        }
        .padding(12)
        .macContentCard(cornerRadius: 22, palette: p)
    }

    private var aiSubsystemCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                ZStack {
                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                        .fill(p.indigoSubtle)
                        .frame(width: 34, height: 34)
                        .overlay(
                            RoundedRectangle(cornerRadius: 10, style: .continuous)
                                .stroke(p.indigo.opacity(p.isDark ? 0.35 : 0.25), lineWidth: 0.85)
                        )
                    Image(systemName: "sparkles")
                        .font(.system(size: 14, weight: .bold))
                        .foregroundColor(p.indigoText)
                        .accessibilityHidden(true)
                }
                VStack(alignment: .leading, spacing: 1) {
                    Text("AI Ingestion & Analysis")
                        .font(.system(size: 14.5, weight: .bold))
                        .foregroundColor(p.textPrimary)
                    Text("Multimodal summaries, Vision OCR, and code analysis for received files.")
                        .font(.system(size: 12))
                        .foregroundColor(p.textSecondary)
                }
                Spacer()
                Toggle("", isOn: Binding(
                    get: { vm.aiSubsystemEnabled },
                    set: { vm.toggleAiSubsystem($0) }
                ))
                .toggleStyle(.switch)
                .tint(p.emerald)
                .labelsHidden()
                .accessibilityLabel("AI Ingestion & Analysis")
            }

            let aiPills = resolveAiPillStates(
                enabled: vm.aiSubsystemEnabled,
                processorAvailable: vm.aiProcessorAvailable,
                swiftAvailable: vm.localVisionReady
            )
            HStack(spacing: 8) {
                aiStatusPill(aiPills.privacy)
                aiStatusPill(aiPills.vision)
            }
        }
        .padding(12)
        .macContentCard(cornerRadius: 22, palette: p)
    }

    // MARK: - Tab 1: Sharing (Radio + LocalSend + Quick Share + Auto-Relay + WAN Relay)

    private var sharingTab: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Discovery & Interop")
                .font(.system(size: 14.5, weight: .bold))
                .foregroundColor(p.textPrimary)

            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text(vm.receiverRunning ? "Discoverable Nearby" : "Radio Paused")
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundColor(p.textPrimary)
                    Text("BLE L2CAP + 5 GHz Wi-Fi Direct")
                        .font(.system(size: 12))
                        .foregroundColor(p.textSecondary)
                }
                Spacer()
                Toggle("", isOn: Binding(
                    get: { vm.receiverRunning },
                    set: { vm.toggleDaemons($0) }
                ))
                .toggleStyle(.switch)
                .tint(p.emerald)
                .labelsHidden()
                .accessibilityLabel("Discoverable Nearby")
            }

            Rectangle().fill(p.border.opacity(0.55)).frame(height: 0.75)

            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("LocalSend v2")
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundColor(p.textPrimary)
                    Text("Discover and exchange files with LocalSend apps on LAN")
                        .font(.system(size: 11.5))
                        .foregroundColor(p.textSecondary)
                }
                Spacer()
                Toggle("", isOn: Binding(
                    get: { vm.localSendEnabled },
                    set: { vm.setLocalSendEnabled($0) }
                ))
                .toggleStyle(.switch)
                .tint(p.emerald)
                .labelsHidden()
                .accessibilityLabel("LocalSend v2")
            }

            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Quick Share (LAN)")
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundColor(p.textPrimary)
                    Text("Discover and exchange files with Android & Windows Quick Share")
                        .font(.system(size: 11.5))
                        .foregroundColor(p.textSecondary)
                }
                Spacer()
                Toggle("", isOn: Binding(
                    get: { vm.quickShareEnabled },
                    set: { vm.setQuickShareEnabled($0) }
                ))
                .toggleStyle(.switch)
                .tint(p.emerald)
                .labelsHidden()
                .accessibilityLabel("Quick Share (LAN)")
            }

            if vm.quickShareEnabled {
                Text("Tip: On Android or Windows Quick Share, set visibility to \"Everyone for 10 min\" on the same Wi-Fi.")
                    .font(.system(size: 11))
                    .foregroundColor(p.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
            }

            Rectangle().fill(p.border.opacity(0.55)).frame(height: 0.75)

            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Auto-Relay to Pinned Device")
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundColor(p.textPrimary)
                    Text(vm.pinnedPeerId != nil
                         ? "Forward incoming LocalSend, Quick Share & AirDrop items to your pinned GlideDrop device"
                         : "Pin a GlideDrop device in Send or Receive to enable cross-ecosystem auto-relay")
                        .font(.system(size: 11.5))
                        .foregroundColor(p.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                Spacer()
                Toggle("", isOn: Binding(
                    get: { vm.autoRelayToPinned },
                    set: { vm.setAutoRelayToPinned($0) }
                ))
                .toggleStyle(.switch)
                .tint(p.emerald)
                .labelsHidden()
                .accessibilityLabel("Auto-Relay to Pinned Device")
            }

            Rectangle().fill(p.border.opacity(0.55)).frame(height: 0.75)

            VStack(alignment: .leading, spacing: 6) {
                Text("Cloudflare Relay (WAN Browser Share)")
                    .font(.system(size: 12.5, weight: .semibold))
                    .foregroundColor(p.textPrimary)
                HStack(spacing: 8) {
                    TextField("https://glidedrop-relay.yourname.workers.dev", text: $vm.editingRelayUrl)
                        .textFieldStyle(.plain)
                        .font(.system(size: 12.5))
                        .foregroundColor(p.textPrimary)
                        .focused($relayUrlFocused)
                        .onSubmit { vm.saveRelayWorkerUrl(vm.editingRelayUrl) }
                        .padding(.horizontal, 10)
                        .padding(.vertical, 6.5)
                        .background(
                            RoundedRectangle(cornerRadius: 8, style: .continuous)
                                .fill(p.bgSubtle)
                                .overlay(
                                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                                        .stroke(relayUrlFocused ? p.indigo : p.borderControl, lineWidth: relayUrlFocused ? 1.5 : 0.85)
                                )
                        )
                        .accessibilityLabel("Cloudflare Relay URL")
                    Button(action: { vm.saveRelayWorkerUrl(vm.editingRelayUrl) }) {
                        Text("Save Relay")
                            .font(.system(size: 12, weight: .semibold))
                            .foregroundColor(p.indigoText)
                            .padding(.horizontal, 14)
                            .padding(.vertical, 6.5)
                            .background(
                                Capsule()
                                    .fill(p.indigoSubtle)
                                    .overlay(Capsule().stroke(p.indigo.opacity(0.32), lineWidth: 0.75))
                            )
                    }
                    .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                }
            }
        }
        .padding(12)
        .macContentCard(cornerRadius: 22, palette: p)
    }

    // MARK: - Tab 2: Security (Incoming Approval + LocalSend PIN)

    @ViewBuilder
    private var securityTab: some View {
        let approvalCard = VStack(alignment: .leading, spacing: 10) {
            Text("Incoming File Approval")
                .font(.system(size: 14.5, weight: .bold))
                .foregroundColor(p.textPrimary)

            macSettingRadioCard(
                title: "Ask First",
                subtitle: "Confirm sender name, file list, and size before saving to ~/Downloads.",
                selected: !vm.autoAccept,
                accent: p.indigo
            ) {
                vm.setReceiveMode(directGet: false)
            }

            macSettingRadioCard(
                title: "Auto-Accept",
                subtitle: "Save incoming files directly to ~/Downloads without a confirmation prompt.",
                selected: vm.autoAccept,
                accent: p.emerald
            ) {
                vm.setReceiveMode(directGet: true)
            }
        }
        .padding(12)
        .macContentCard(cornerRadius: 22, palette: p)

        let pinCard = VStack(alignment: .leading, spacing: 10) {
            Text("LocalSend PIN Protection")
                .font(.system(size: 14.5, weight: .bold))
                .foregroundColor(p.textPrimary)
            Text("Require senders on LocalSend v2 to enter this PIN before uploading files to this Mac.")
                .font(.system(size: 12))
                .foregroundColor(p.textSecondary)

            HStack(spacing: 8) {
                SecureField("Incoming LocalSend PIN (optional)", text: $vm.editingLocalSendPin)
                    .textFieldStyle(.plain)
                    .font(.system(size: 12.5))
                    .foregroundColor(p.textPrimary)
                    .focused($localSendPinFocused)
                    .onSubmit { vm.saveLocalSendPin() }
                    .padding(.horizontal, 10)
                    .padding(.vertical, 6.5)
                    .background(
                        RoundedRectangle(cornerRadius: 8, style: .continuous)
                            .fill(p.bgSubtle)
                            .overlay(
                                RoundedRectangle(cornerRadius: 8, style: .continuous)
                                    .stroke(localSendPinFocused ? p.indigo : p.borderControl, lineWidth: localSendPinFocused ? 1.5 : 0.85)
                            )
                    )
                    .accessibilityLabel("Incoming LocalSend PIN")
                Button(action: { vm.saveLocalSendPin() }) {
                    Text("Save PIN")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundColor(.white)
                        .padding(.horizontal, 14)
                        .padding(.vertical, 6.5)
                        .background(Capsule().fill(p.indigo))
                }
                .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                if !vm.localSendPin.isEmpty {
                    Button(action: {
                        vm.editingLocalSendPin = ""
                        vm.saveLocalSendPin()
                    }) {
                        Text("Clear")
                            .font(.system(size: 12, weight: .semibold))
                            .foregroundColor(p.textPrimary)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 6.5)
                            .background(
                                Capsule()
                                    .fill(p.bgSubtle)
                                    .overlay(Capsule().stroke(p.borderControl, lineWidth: 0.75))
                            )
                    }
                    .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                }
            }

            if !vm.localSendEnabled {
                Text("Enable LocalSend v2 in the Sharing tab to activate PIN verification for incoming LAN transfers.")
                    .font(.system(size: 11.5))
                    .foregroundColor(p.textSecondary)
            }
        }
        .padding(12)
        .macContentCard(cornerRadius: 22, palette: p)

        if isWide {
            HStack(alignment: .top, spacing: 16) {
                approvalCard.frame(maxWidth: .infinity)
                pinCard.frame(maxWidth: .infinity)
            }
        } else {
            VStack(alignment: .leading, spacing: 14) {
                approvalCard
                pinCard
            }
        }
    }

    // MARK: - Tab 3: Storage (Downloads Folder + Temporary Cache + Diagnostics)

    private var storageTab: some View {
        let storageCard = VStack(alignment: .leading, spacing: 12) {
            Text("Files & Cache")
                .font(.system(size: 14.5, weight: .bold))
                .foregroundColor(p.textPrimary)

            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Received Files Folder")
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundColor(p.textPrimary)
                    Text("~/Downloads")
                        .font(.system(size: 12))
                        .foregroundColor(p.textSecondary)
                }
                Spacer()
                Button(action: {
                    let dl = FileManager.default.homeDirectoryForCurrentUser.appendingPathComponent("Downloads")
                    NSWorkspace.shared.open(dl)
                }) {
                    Text("Open ~/Downloads")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundColor(p.textPrimary)
                        .padding(.horizontal, 12)
                        .padding(.vertical, 6)
                        .background(
                            Capsule()
                                .fill(p.bgSubtle.opacity(p.isDark ? 0.72 : 0.85))
                                .overlay(Capsule().stroke(p.border.opacity(0.65), lineWidth: 0.75))
                        )
                }
                .buttonStyle(MacScaleButtonStyle(isCapsule: true))
            }

            Rectangle().fill(p.border.opacity(0.55)).frame(height: 0.75)

            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Temporary Cache")
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundColor(p.textPrimary)
                    let cacheSummary = vm.cacheStatusText.map { "\(formatByteSize(vm.cacheSizeBytes)) · \($0)" } ?? formatByteSize(vm.cacheSizeBytes)
                    Text(cacheSummary)
                        .font(.system(size: 12).monospacedDigit())
                        .foregroundColor(p.textSecondary)
                }
                Spacer()
                Button(action: { vm.clearCache() }) {
                    Text("Clear Cache")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundColor(p.textPrimary)
                        .padding(.horizontal, 12)
                        .padding(.vertical, 6)
                        .background(
                            Capsule()
                                .fill(p.bgSubtle.opacity(p.isDark ? 0.72 : 0.85))
                                .overlay(Capsule().stroke(p.border.opacity(0.65), lineWidth: 0.75))
                        )
                }
                .buttonStyle(MacScaleButtonStyle(isCapsule: true))
            }
        }
        .padding(12)
        .macContentCard(cornerRadius: 22, palette: p)

        let diagnosticsCard = VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text("Diagnostics")
                    .font(.system(size: 14.5, weight: .bold))
                    .foregroundColor(p.textPrimary)
                Spacer()
                Button(action: { vm.rescanNow() }) {
                    Text("Restart Radio")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundColor(p.textPrimary)
                        .padding(.horizontal, 12)
                        .padding(.vertical, 6)
                        .background(
                            Capsule()
                                .fill(p.bgSubtle)
                                .overlay(Capsule().stroke(p.borderControl, lineWidth: 0.75))
                        )
                }
                .buttonStyle(MacScaleButtonStyle(isCapsule: true))
            }

            Text(vm.peerStatusSummary)
                .font(.system(size: 12, weight: .semibold).monospacedDigit())
                .foregroundColor(vm.receiverRunning ? p.emeraldText : p.amberText)

            DisclosureGroup("Protocol Logs (\(vm.logs.count))", isExpanded: $vm.showLogs) {
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 3) {
                        ForEach(vm.logs) { line in
                            Text(line.text)
                                .font(.system(size: 11, design: .monospaced))
                                .foregroundColor(p.textSecondary)
                                .frame(maxWidth: .infinity, alignment: .leading)
                        }
                    }
                    .padding(8)
                }
                .frame(height: 150)
                .background(RoundedRectangle(cornerRadius: 10, style: .continuous).fill(p.bgSubtle))
            }
            .font(.system(size: 12.5, weight: .semibold).monospacedDigit())
            .foregroundColor(p.textSecondary)
        }
        .padding(12)
        .macContentCard(cornerRadius: 22, palette: p)

        return Group {
            if isWide {
                HStack(alignment: .top, spacing: 16) {
                    storageCard.frame(maxWidth: .infinity)
                    diagnosticsCard.frame(maxWidth: .infinity)
                }
            } else {
                VStack(alignment: .leading, spacing: 14) {
                    storageCard
                    diagnosticsCard
                }
            }
        }
        .onAppear { vm.refreshCacheSize() }
    }

    // MARK: - Tab 4: About (Version + Auto-check + Check for Updates)

    private var aboutTab: some View {
        let appVersion = vm.currentAppVersion
        let updateStatusLabel: String = {
            switch vm.updateState {
            case .idle:
                return "Checks GitHub Releases (SHA-256 verified)"
            case .checking:
                return "Checking for updates…"
            case .upToDate(let ver):
                return "Up to date (v\(ver))"
            case .available(let info):
                return "Update available: v\(info.latestVersion)"
            case .downloading(let progress, _, _):
                return "Downloading update (\(Int(progress * 100))%)…"
            case .verifying:
                return "Verifying SHA-256 checksum…"
            case .readyToInstall(let url, _):
                return "Ready to install: \(url.lastPathComponent)"
            case .failed(let msg):
                return msg
            }
        }()

        return VStack(alignment: .leading, spacing: 12) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("App Version")
                        .font(.system(size: 14.5, weight: .bold))
                        .foregroundColor(p.textPrimary)
                    Text("GlideDrop for macOS")
                        .font(.system(size: 12))
                        .foregroundColor(p.textSecondary)
                }
                Spacer()
                Text("v\(appVersion)")
                    .font(.system(size: 12, weight: .semibold, design: .monospaced))
                    .foregroundColor(p.textSecondary)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 5)
                    .background(
                        Capsule()
                            .fill(p.bgSubtle.opacity(p.isDark ? 0.72 : 0.85))
                            .overlay(Capsule().stroke(p.border.opacity(0.65), lineWidth: 0.75))
                    )
            }

            Rectangle().fill(p.border.opacity(0.55)).frame(height: 0.75)

            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Auto-check for updates")
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundColor(p.textPrimary)
                    Text("Check GitHub Releases on launch")
                        .font(.system(size: 12))
                        .foregroundColor(p.textSecondary)
                }
                Spacer()
                Toggle("", isOn: Binding(
                    get: { vm.autoCheckUpdates },
                    set: { vm.setAutoCheckUpdates($0) }
                ))
                .toggleStyle(.switch)
                .tint(p.emerald)
                .labelsHidden()
                .accessibilityLabel("Auto-check for updates")
            }

            HStack(spacing: 10) {
                Text(updateStatusLabel)
                    .font(.system(size: 12))
                    .foregroundColor({
                        if case .failed = vm.updateState { return p.dangerText }
                        if case .available = vm.updateState { return p.indigoText }
                        if case .readyToInstall = vm.updateState { return p.emeraldText }
                        return p.textSecondary
                    }())
                    .lineLimit(2)
                Spacer()
                if vm.activeModalUpdateInfo != nil {
                    Button(action: { vm.updateModalVisible = true }) {
                        Text("View Update")
                            .font(.system(size: 12, weight: .semibold))
                            .foregroundColor(.white)
                            .padding(.horizontal, 14)
                            .padding(.vertical, 6)
                            .background(Capsule().fill(p.indigo))
                    }
                    .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                } else {
                    Button(action: { vm.checkForUpdates(manual: true) }) {
                        Text(vm.updateState == .checking ? "Checking…" : "Check for Updates")
                            .font(.system(size: 12, weight: .semibold))
                            .foregroundColor(p.textPrimary)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 6)
                            .background(
                                Capsule()
                                    .fill(p.bgSubtle.opacity(p.isDark ? 0.72 : 0.85))
                                    .overlay(Capsule().stroke(p.border.opacity(0.65), lineWidth: 0.75))
                            )
                    }
                    .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                    .disabled(vm.updateState == .checking)
                }
            }
        }
        .padding(12)
        .macContentCard(cornerRadius: 22, palette: p)
    }

    // MARK: - Shared Controls

    private func segmentedCapsuleSelector<Content: View>(
        options: [(id: String, title: String, icon: String)],
        activeIndex: Int,
        height: CGFloat = 38,
        @ViewBuilder button: @escaping ((id: String, title: String, icon: String)) -> Content
    ) -> some View {
        ZStack {
            GeometryReader { geo in
                let slotWidth = max(0, geo.size.width / CGFloat(max(1, options.count)))
                Capsule()
                    .fill(p.indigo)
                    .frame(width: slotWidth, height: geo.size.height)
                    .offset(x: slotWidth * CGFloat(activeIndex))
                    .animation(reduceMotion ? nil : .spring(response: 0.24, dampingFraction: 0.90), value: activeIndex)
            }

            HStack(spacing: 0) {
                ForEach(options, id: \.id) { item in
                    button(item)
                }
            }
        }
        .padding(4)
        .frame(height: height)
        .background(
            Capsule()
                .fill(p.bgSubtle)
                .overlay(Capsule().stroke(p.borderControl, lineWidth: 0.75))
        )
    }

    private func segmentedOptionButton(
        title: String,
        icon: String,
        active: Bool,
        action: @escaping () -> Void
    ) -> some View {
        Button(action: action) {
            HStack(spacing: 6) {
                Image(systemName: icon)
                    .font(.system(size: 13, weight: .semibold))
                    .accessibilityHidden(true)
                Text(title)
                    .font(.system(size: 12.5, weight: active ? .bold : .semibold))
                    .lineLimit(1)
            }
            .foregroundColor(active ? .white : p.textSecondary)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .contentShape(Capsule())
        }
        .buttonStyle(MacScaleButtonStyle(isCapsule: true))
        .accessibilityAddTraits(active ? .isSelected : [])
    }

    @ViewBuilder
    private func crystalGlassSlider(pct: Int) -> some View {
        let thumbW: CGFloat = 38
        let thumbH: CGFloat = 24
        let trackH: CGFloat = 6
        let clamped = min(max(vm.glassIntensity, 0.0), 1.0)

        let sliderBody = GeometryReader { geo in
            let usableW = max(1, geo.size.width - thumbW)
            let thumbCenterX = thumbW * 0.5 + usableW * CGFloat(clamped)
            let trackY = geo.size.height * 0.5

            ZStack(alignment: .leading) {
                // Base unfilled track (>= 3:1 non-text contrast in Light & Dark)
                Capsule()
                    .fill(p.borderControl)
                    .frame(height: trackH)
                    .position(x: geo.size.width * 0.5, y: trackY)

                // Active filled track
                Capsule()
                    .fill(p.indigo)
                    .frame(width: max(trackH, thumbCenterX), height: trackH)
                    .position(x: max(trackH, thumbCenterX) * 0.5, y: trackY)

                // Crystal refractive water-droplet capsule thumb
                ZStack {
                    // Optical magnified track passing directly beneath the clear droplet
                    GeometryReader { _ in
                        ZStack(alignment: .leading) {
                            Capsule()
                                .fill(p.borderControl.opacity(p.isDark ? 0.92 : 0.96))
                                .frame(width: geo.size.width, height: trackH * 1.55)
                            Capsule()
                                .fill(p.indigo.opacity(0.95))
                                .frame(width: max(trackH, thumbCenterX), height: trackH * 1.55)
                        }
                        .frame(width: geo.size.width, height: thumbH, alignment: .leading)
                        .offset(x: -(thumbCenterX - thumbW * 0.5))
                    }
                    .clipShape(Capsule())
                    .opacity(0.86)

                    // Clear droplet body tint + top caustic sheen + lower meniscus depth
                    Capsule()
                        .fill(
                            LinearGradient(
                                colors: [
                                    Color.white.opacity(p.isDark ? 0.24 : 0.44),
                                    Color.white.opacity(p.isDark ? 0.04 : 0.08),
                                    Color(red: 0.45, green: 0.80, blue: 1.00).opacity(p.isDark ? 0.16 : 0.20)
                                ],
                                startPoint: .top,
                                endPoint: .bottom
                            )
                        )

                    // Inner depth shadow for convex droplet lens thickness (cool slate in Day mode)
                    Capsule()
                        .stroke(
                            p.isDark
                                ? Color(red: 0.01, green: 0.03, blue: 0.07).opacity(0.28)
                                : Color(red: 0.361, green: 0.494, blue: 0.659).opacity(0.08),
                            lineWidth: p.isDark ? 2.2 : 1.6
                        )
                        .blur(radius: p.isDark ? 1.8 : 1.2)
                        .offset(y: p.isDark ? 1.2 : 0.8)
                        .mask(Capsule())

                    // Top-left angled caustic gleam highlight
                    Capsule()
                        .fill(
                            LinearGradient(
                                colors: [Color.white.opacity(p.isDark ? 0.58 : 0.88), Color.clear],
                                startPoint: .topLeading,
                                endPoint: .bottomTrailing
                            )
                        )
                        .frame(width: thumbW - 8, height: 7)
                        .offset(x: -1.5, y: -5.5)

                    // Inner specular bevel stroke
                    Capsule()
                        .inset(by: 1.0)
                        .stroke(macSpecularBevelGradient(isDark: p.isDark), lineWidth: 0.95)

                    // Prismatic spectral chromatic dispersion rim
                    Capsule()
                        .stroke(macPrismaticRimGradient(opacity: p.isDark ? 0.54 : 0.50), lineWidth: 1.35)
                }
                .frame(width: thumbW, height: thumbH)
                .shadow(
                    color: Color.black.opacity(p.isDark ? 0.42 : 0.18),
                    radius: isDraggingGlassSlider ? 9 : 6,
                    y: isDraggingGlassSlider ? 4 : 2.5
                )
                .scaleEffect(isDraggingGlassSlider && !reduceMotion ? 1.07 : 1.0)
                .animation(reduceMotion ? nil : .spring(response: 0.20, dampingFraction: 0.80), value: isDraggingGlassSlider)
                .position(x: thumbCenterX, y: trackY)
            }
            .contentShape(Rectangle())
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { value in
                        glassSliderFocused = true
                        if !isDraggingGlassSlider { isDraggingGlassSlider = true }
                        let fraction = (value.location.x - thumbW * 0.5) / usableW
                        let clampedValue = min(max(Double(fraction), 0.0), 1.0)
                        vm.setGlassIntensity(clampedValue)
                    }
                    .onEnded { _ in
                        isDraggingGlassSlider = false
                    }
            )
        }
        .frame(height: 28)
        .padding(.horizontal, 2)
        .overlay(
            Capsule()
                .stroke(glassSliderFocused ? p.indigo : Color.clear, lineWidth: 2)
        )
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Liquid Glass Intensity")
        .accessibilityValue("\(pct)%")
        .accessibilityAdjustableAction { direction in
            switch direction {
            case .increment:
                vm.setGlassIntensity(min(1.0, vm.glassIntensity + 0.05))
            case .decrement:
                vm.setGlassIntensity(max(0.0, vm.glassIntensity - 0.05))
            @unknown default:
                break
            }
        }

        if #available(macOS 14.0, *) {
            sliderBody
                .focusable()
                .focused($glassSliderFocused)
                .focusEffectDisabled(true)
                .onKeyPress(.leftArrow) {
                    vm.setGlassIntensity(max(0.0, vm.glassIntensity - 0.05))
                    return .handled
                }
                .onKeyPress(.rightArrow) {
                    vm.setGlassIntensity(min(1.0, vm.glassIntensity + 0.05))
                    return .handled
                }
        } else {
            sliderBody
                .focusable()
                .focused($glassSliderFocused)
        }
    }

    private func glassPresetChip(title: String, value: Double) -> some View {
        let clamped = min(max(vm.glassIntensity, 0.0), 1.0)
        let active: Bool = {
            if value <= 0.02 { return clamped <= 0.02 }
            if value >= 0.95 { return clamped >= 0.95 }
            return (0.65...0.84).contains(clamped)
        }()
        return Button(action: {
            if reduceMotion {
                vm.setGlassIntensity(value)
            } else {
                withAnimation(.easeOut(duration: 0.18)) {
                    vm.setGlassIntensity(value)
                }
            }
        }) {
            Text(title)
                .font(.system(size: 11.5, weight: active ? .bold : .semibold))
                .foregroundColor(active ? .white : p.textSecondary)
                .padding(.horizontal, 12)
                .padding(.vertical, 6)
                .background(
                    Capsule()
                        .fill(active ? p.indigo : p.bgSubtle)
                        .overlay(
                            Capsule().stroke(
                                active ? Color.clear : p.borderControl,
                                lineWidth: 0.75
                            )
                        )
                )
        }
        .buttonStyle(MacScaleButtonStyle(isCapsule: true))
        .accessibilityAddTraits(active ? .isSelected : [])
    }

    private func macSettingRadioCard(
        title: String,
        subtitle: String,
        selected: Bool,
        accent: Color,
        action: @escaping () -> Void
    ) -> some View {
        Button(action: action) {
            HStack(spacing: 12) {
                ZStack {
                    Circle()
                        .stroke(selected ? accent : p.textMuted, lineWidth: 1.8)
                        .frame(width: 18, height: 18)
                    if selected {
                        Circle()
                            .fill(accent)
                            .frame(width: 10, height: 10)
                    }
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                        .font(.system(size: 13.5, weight: .semibold))
                        .foregroundColor(p.textPrimary)
                    Text(subtitle)
                        .font(.system(size: 12))
                        .foregroundColor(p.textSecondary)
                }
                Spacer()
            }
            .padding(12)
            .background(
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .fill(selected ? accent.opacity(p.isDark ? 0.16 : 0.10) : p.bgSubtle)
                    .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).stroke(selected ? accent : p.borderControl, lineWidth: selected ? 1.1 : 0.75))
            )
        }
        .buttonStyle(MacScaleButtonStyle(cornerRadius: 10))
        .accessibilityAddTraits(selected ? .isSelected : [])
    }

    private func aiStatusPill(_ pill: MacAiPillState) -> some View {
        let fgColor: Color
        let bgColor: Color
        let borderColor: Color
        switch pill.tone {
        case .standby:
            fgColor = p.textSecondary
            bgColor = p.bgSubtle
            borderColor = p.border
        case .activeEmerald:
            fgColor = p.emeraldText
            bgColor = p.emeraldSubtle
            borderColor = p.emerald.opacity(0.25)
        case .readyIndigo:
            fgColor = p.indigoText
            bgColor = p.indigoSubtle
            borderColor = p.indigo.opacity(0.25)
        case .warningAmber:
            fgColor = p.amberText
            bgColor = p.amberSubtle
            borderColor = p.amber.opacity(0.25)
        }
        return HStack(spacing: 4) {
            Image(systemName: pill.iconName)
                .font(.system(size: 11, weight: .semibold))
                .foregroundColor(fgColor)
            Text(pill.title)
                .font(.system(size: 11, weight: .semibold))
                .foregroundColor(fgColor)
        }
        .padding(.horizontal, 9)
        .padding(.vertical, 4)
        .background(
            Capsule()
                .fill(bgColor)
                .overlay(Capsule().stroke(borderColor, lineWidth: 0.75))
        )
    }
}
