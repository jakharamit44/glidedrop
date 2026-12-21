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
        VStack(alignment: .leading, spacing: 14) {
            if isWide {
                segmentedCapsuleSelector(
                    options: tabs.map { (id: $0.id, title: $0.title, icon: $0.icon) },
                    activeIndex: safeIdx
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
                                    Text(tab.title)
                                        .font(.system(size: 12, weight: active ? .bold : .semibold))
                                }
                                .foregroundColor(active ? .white : p.textSecondary)
                                .padding(.horizontal, 13)
                                .padding(.vertical, 8)
                                .background(
                                    Capsule()
                                        .fill(active ? p.indigo : p.bgSubtle.opacity(p.isDark ? 0.68 : 0.80))
                                        .overlay(
                                            Capsule().stroke(
                                                active ? Color.clear : Color.white.opacity(p.isDark ? 0.14 : 0.78),
                                                lineWidth: 0.75
                                            )
                                        )
                                )
                            }
                            .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                            .accessibilityAddTraits(active ? .isSelected : [])
                        }
                    }
                    .padding(.horizontal, 2)
                }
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
            ("light", "Day", "sun.max.fill"),
            ("dark", "Dark", "moon.stars.fill"),
            ("system", "System", "circle.lefthalf.filled")
        ]
        let activeIdx = modes.firstIndex(where: { $0.id == vm.themeMode }) ?? 2

        let bgOptions: [(id: String, title: String, icon: String)] = [
            ("ribbons", "Waves", "water.waves"),
            ("aurora", "Classic", "sparkles"),
            ("minimal", "Clean", "rectangle.portrait")
        ]
        let activeBgIdx = bgOptions.firstIndex(where: { $0.id == normalizeBackgroundStyle(vm.backgroundStyle) }) ?? 0

        let pct = Int((vm.glassIntensity * 100.0).rounded())
        let glassBadgeText: String = {
            if pct <= 5 { return "Off" }
            if pct < 45 { return "Subtle \(pct)%" }
            if pct < 85 { return "Balanced \(pct)%" }
            return "Vivid \(pct)%"
        }()

        return VStack(alignment: .leading, spacing: 14) {
            VStack(alignment: .leading, spacing: 10) {
                Text("Appearance")
                    .font(.system(size: 14.5, weight: .bold))
                    .foregroundColor(p.textPrimary)
                Text("Choose Day, Dark, or follow macOS appearance automatically.")
                    .font(.system(size: 12))
                    .foregroundColor(p.textSecondary)

                segmentedCapsuleSelector(options: modes, activeIndex: activeIdx) { item in
                    segmentedOptionButton(
                        title: item.title,
                        icon: item.icon,
                        active: vm.themeMode == item.id
                    ) {
                        vm.setThemeMode(item.id)
                    }
                }
            }

            Divider().background(p.border.opacity(0.6))

            VStack(alignment: .leading, spacing: 10) {
                Text("Background")
                    .font(.system(size: 13.5, weight: .bold))
                    .foregroundColor(p.textPrimary)
                Text("Switch between Liquid Glass Waves, Classic aurora orbs, or Clean studio.")
                    .font(.system(size: 12))
                    .foregroundColor(p.textSecondary)

                segmentedCapsuleSelector(options: bgOptions, activeIndex: activeBgIdx) { item in
                    segmentedOptionButton(
                        title: item.title,
                        icon: item.icon,
                        active: normalizeBackgroundStyle(vm.backgroundStyle) == item.id
                    ) {
                        vm.setBackgroundStyle(item.id)
                    }
                }
            }

            Divider().background(p.border.opacity(0.6))

            VStack(alignment: .leading, spacing: 10) {
                HStack(alignment: .center) {
                    Text("Liquid Glass")
                        .font(.system(size: 13.5, weight: .bold))
                        .foregroundColor(p.textPrimary)
                    Spacer()
                    Text(glassBadgeText)
                        .font(.system(size: 11.5, weight: .bold))
                        .foregroundColor(pct <= 5 ? p.textSecondary : p.indigoText)
                        .padding(.horizontal, 9)
                        .padding(.vertical, 3)
                        .background(Capsule().fill(pct <= 5 ? p.bgSubtle : p.indigoSubtle))
                }

                Slider(
                    value: Binding(
                        get: { vm.glassIntensity },
                        set: { vm.setGlassIntensity($0) }
                    ),
                    in: 0.0...1.0
                )
                .tint(p.indigo)
                .accessibilityLabel("Liquid Glass Intensity")

                HStack(spacing: 8) {
                    glassPresetChip(title: "Off", value: 0.0)
                    glassPresetChip(title: "Balanced", value: 0.75)
                    glassPresetChip(title: "Max", value: 1.0)
                    Spacer()
                }

                Text("Adjusts glass translucency, specular rim highlights, and refraction across all cards, tabs, and controls.")
                    .font(.system(size: 11.5))
                    .foregroundColor(p.textSecondary)
            }
        }
        .padding(14)
        .macGlassCard(cornerRadius: 20, palette: p)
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
                    .textFieldStyle(.roundedBorder)
                    .accessibilityLabel("Device Name")
                Button("Save Name") {
                    vm.saveDeviceName()
                }
                .buttonStyle(.borderedProminent)
                .tint(p.indigo)
            }
        }
        .padding(14)
        .macGlassCard(cornerRadius: 20, palette: p)
    }

    private var aiSubsystemCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                ZStack {
                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                        .fill(p.indigoSubtle)
                        .frame(width: 34, height: 34)
                    Image(systemName: "sparkles")
                        .font(.system(size: 14, weight: .bold))
                        .foregroundColor(p.indigoText)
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
        .padding(14)
        .macGlassCard(cornerRadius: 20, palette: p)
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

            Divider().background(p.border.opacity(0.6))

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

            Divider().background(p.border.opacity(0.6))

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

            Divider().background(p.border.opacity(0.6))

            VStack(alignment: .leading, spacing: 6) {
                Text("Cloudflare Relay (WAN Browser Share)")
                    .font(.system(size: 12.5, weight: .semibold))
                    .foregroundColor(p.textPrimary)
                HStack(spacing: 8) {
                    TextField("https://glidedrop-relay.yourname.workers.dev", text: $vm.editingRelayUrl)
                        .textFieldStyle(.roundedBorder)
                        .accessibilityLabel("Cloudflare Relay URL")
                    Button("Save Relay") {
                        vm.saveRelayWorkerUrl(vm.editingRelayUrl)
                    }
                    .buttonStyle(.bordered)
                }
            }
        }
        .padding(14)
        .macGlassCard(cornerRadius: 20, palette: p)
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
        .padding(14)
        .macGlassCard(cornerRadius: 20, palette: p)

        let pinCard = VStack(alignment: .leading, spacing: 10) {
            Text("LocalSend PIN Protection")
                .font(.system(size: 14.5, weight: .bold))
                .foregroundColor(p.textPrimary)
            Text("Require senders on LocalSend v2 to enter this PIN before uploading files to this Mac.")
                .font(.system(size: 12))
                .foregroundColor(p.textSecondary)

            HStack(spacing: 8) {
                SecureField("Incoming LocalSend PIN (optional)", text: $vm.editingLocalSendPin)
                    .textFieldStyle(.roundedBorder)
                    .accessibilityLabel("Incoming LocalSend PIN")
                Button("Save PIN") {
                    vm.saveLocalSendPin()
                }
                .buttonStyle(.borderedProminent)
                .tint(p.indigo)
                if !vm.localSendPin.isEmpty {
                    Button("Clear") {
                        vm.editingLocalSendPin = ""
                        vm.saveLocalSendPin()
                    }
                    .buttonStyle(.bordered)
                }
            }

            if !vm.localSendEnabled {
                Text("Enable LocalSend v2 in the Sharing tab to activate PIN verification for incoming LAN transfers.")
                    .font(.system(size: 11.5))
                    .foregroundColor(p.textSecondary)
            }
        }
        .padding(14)
        .macGlassCard(cornerRadius: 20, palette: p)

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

            Divider().background(p.border.opacity(0.6))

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
        .padding(14)
        .macGlassCard(cornerRadius: 20, palette: p)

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
                        .padding(.horizontal, 11)
                        .padding(.vertical, 6)
                        .background(
                            RoundedRectangle(cornerRadius: 8, style: .continuous)
                                .fill(p.bgSubtle)
                                .overlay(RoundedRectangle(cornerRadius: 8, style: .continuous).stroke(p.border, lineWidth: 0.75))
                        )
                }
                .buttonStyle(MacScaleButtonStyle())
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
        .padding(14)
        .macGlassCard(cornerRadius: 20, palette: p)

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

            Divider().background(p.border.opacity(0.6))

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
                    Button("View Update") {
                        vm.updateModalVisible = true
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(p.indigo)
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
        .padding(14)
        .macGlassCard(cornerRadius: 20, palette: p)
    }

    // MARK: - Shared Controls

    private func segmentedCapsuleSelector<Content: View>(
        options: [(id: String, title: String, icon: String)],
        activeIndex: Int,
        @ViewBuilder button: @escaping ((id: String, title: String, icon: String)) -> Content
    ) -> some View {
        ZStack {
            GeometryReader { geo in
                let slotWidth = max(0, geo.size.width / CGFloat(max(1, options.count)))
                Capsule()
                    .fill(p.indigo)
                    .frame(width: slotWidth, height: geo.size.height)
                    .offset(x: slotWidth * CGFloat(activeIndex))
                    .animation(reduceMotion ? nil : .spring(response: 0.32, dampingFraction: 0.80), value: activeIndex)
            }

            HStack(spacing: 0) {
                ForEach(options, id: \.id) { item in
                    button(item)
                }
            }
        }
        .padding(4)
        .frame(height: 42)
        .background(
            Capsule()
                .fill(p.bgSubtle.opacity(p.isDark ? 0.65 : 0.75))
                .overlay(Capsule().stroke(Color.white.opacity(p.isDark ? 0.14 : 0.80), lineWidth: 0.75))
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

    private func glassPresetChip(title: String, value: Double) -> some View {
        let active = abs(vm.glassIntensity - value) < 0.03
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
                        .fill(active ? p.indigo : p.bgSubtle.opacity(p.isDark ? 0.72 : 0.80))
                        .overlay(
                            Capsule().stroke(
                                active ? Color.clear : Color.white.opacity(p.isDark ? 0.12 : 0.75),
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
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .fill(selected ? accent.opacity(p.isDark ? 0.16 : 0.10) : p.bgSubtle)
                    .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).stroke(selected ? accent : p.border, lineWidth: selected ? 1.1 : 0.75))
            )
        }
        .buttonStyle(MacScaleButtonStyle(cornerRadius: 12))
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
