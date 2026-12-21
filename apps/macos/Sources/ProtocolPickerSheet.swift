import Foundation
import SwiftUI

enum MacPeerProtocolFamily: String, Equatable {
    case glideDrop = "glidedrop"
    case localSend = "localsend"
    case quickShare = "quickshare"
}

enum MacTransferProtocol: String, CaseIterable, Identifiable {
    case usb
    case lan
    case p2p
    case ble
    case localSend
    case quickShare

    var id: String { rawValue }

    var wireId: String {
        switch self {
        case .localSend: return "localsend"
        case .quickShare: return "quickshare"
        default: return rawValue
        }
    }

    var displayName: String {
        switch self {
        case .usb: return "USB Cable"
        case .lan: return "Same Wi-Fi"
        case .p2p: return "5 GHz Wi-Fi Direct"
        case .ble: return "Bluetooth LE"
        case .localSend: return "LocalSend v2"
        case .quickShare: return "Quick Share (LAN)"
        }
    }

    var shortLabel: String {
        switch self {
        case .usb: return "USB"
        case .lan: return "Same Wi-Fi"
        case .p2p: return "5 GHz Direct"
        case .ble: return "Bluetooth"
        case .localSend: return "LocalSend"
        case .quickShare: return "Quick Share"
        }
    }

    var symbolName: String {
        switch self {
        case .usb: return "cable.connector"
        case .lan: return "wifi"
        case .p2p: return "antenna.radiowaves.left.and.right"
        case .ble: return "dot.radiowaves.left.and.right"
        case .localSend: return "network"
        case .quickShare: return "bolt.horizontal.circle"
        }
    }
}

enum MacProtocolStatus: Equatable {
    case available
    case probing
    case unavailable
}

struct MacProtocolOption: Identifiable, Equatable {
    let protocolKind: MacTransferProtocol
    let status: MacProtocolStatus
    let recommended: Bool
    let speedBadge: String
    let detail: String
    let unavailableReason: String?

    var id: String { protocolKind.rawValue }

    init(
        protocolKind: MacTransferProtocol,
        status: MacProtocolStatus,
        recommended: Bool = false,
        speedBadge: String = "",
        detail: String = "",
        unavailableReason: String? = nil
    ) {
        self.protocolKind = protocolKind
        self.status = status
        self.recommended = recommended
        self.speedBadge = speedBadge
        self.detail = detail
        self.unavailableReason = unavailableReason
    }
}

private final class MacProtocolPickerSheetState: ObservableObject {
    @Published var unavailableExpanded: Bool = true
    @Published var appeared: Bool = false
}

struct MacProtocolPickerSheet: View {
    let p: MacThemePalette
    let peerName: String
    let payloadSummary: String
    let options: [MacProtocolOption]
    let selectedProtocol: MacTransferProtocol?
    let isProbing: Bool
    let onSelect: (MacTransferProtocol) -> Void
    let onRefresh: () -> Void
    let onConfirm: (MacTransferProtocol) -> Void
    let onCancel: () -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @StateObject private var sheetState = MacProtocolPickerSheetState()

    private var availableOptions: [MacProtocolOption] {
        options.filter { $0.status == .available }
    }

    private var probingOptions: [MacProtocolOption] {
        options.filter { $0.status == .probing }
    }

    private var unavailableOptions: [MacProtocolOption] {
        options.filter { $0.status == .unavailable }
    }

    private var resolvedSelection: MacProtocolOption? {
        if let selected = selectedProtocol,
           let match = availableOptions.first(where: { $0.protocolKind == selected }) {
            return match
        }
        return availableOptions.first(where: { $0.recommended }) ?? availableOptions.first
    }

    private var previewProtocol: MacTransferProtocol? {
        resolvedSelection?.protocolKind ?? probingOptions.first?.protocolKind
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            headerView

            MacProtocolTransferPathPreview(
                p: p,
                peerName: peerName,
                protocolKind: previewProtocol,
                hasAvailable: !availableOptions.isEmpty,
                isProbing: isProbing,
                reduceMotion: reduceMotion
            )

            ScrollView(.vertical, showsIndicators: true) {
                VStack(alignment: .leading, spacing: 8) {
                    if !availableOptions.isEmpty {
                        ForEach(availableOptions) { option in
                            let isSelected = resolvedSelection?.protocolKind == option.protocolKind
                            availableProtocolCard(option: option, isSelected: isSelected)
                        }
                    }

                    if !probingOptions.isEmpty {
                        ForEach(probingOptions) { option in
                            probingProtocolRow(option: option)
                        }
                    }

                    if availableOptions.isEmpty && probingOptions.isEmpty {
                        emptyAvailableNotice
                    }

                    if !unavailableOptions.isEmpty {
                        unavailableSection
                    }
                }
                .padding(.vertical, 1)
            }
            .frame(maxHeight: 340)

            footerView
        }
        .padding(14)
        .frame(maxWidth: 420)
        .macGlassCard(
            cornerRadius: 20,
            palette: p,
            highlightBorder: p.border,
            borderWidth: 1
        )
        .scaleEffect(reduceMotion || sheetState.appeared ? 1.0 : 0.98)
        .opacity(reduceMotion || sheetState.appeared ? 1.0 : 0.0)
        .animation(reduceMotion ? nil : .spring(response: 0.30, dampingFraction: 1.0), value: resolvedSelection?.protocolKind)
        .animation(reduceMotion ? nil : .spring(response: 0.30, dampingFraction: 1.0), value: sheetState.unavailableExpanded)
        .onAppear {
            if reduceMotion {
                sheetState.appeared = true
            } else {
                withAnimation(.spring(response: 0.35, dampingFraction: 1.0)) {
                    sheetState.appeared = true
                }
            }
        }
        .onExitCommand {
            onCancel()
        }
    }

    private var headerView: some View {
        HStack(alignment: .center, spacing: 10) {
            VStack(alignment: .leading, spacing: 4) {
                Text("Send to \(peerName)")
                    .font(.system(size: 16, weight: .bold))
                    .foregroundColor(p.textPrimary)
                    .lineLimit(1)
                    .truncationMode(.tail)

                HStack(spacing: 6) {
                    Text(payloadSummary)
                        .font(.system(size: 11.5, weight: .semibold).monospacedDigit())
                        .foregroundColor(p.indigoText)
                        .lineLimit(1)
                        .padding(.horizontal, 8)
                        .padding(.vertical, 3)
                        .background(
                            Capsule()
                                .fill(p.indigoSubtle)
                                .overlay(
                                    Capsule().stroke(p.indigo.opacity(0.28), lineWidth: 1)
                                )
                        )

                    if isProbing {
                        Text("Probing links…")
                            .font(.system(size: 11, weight: .medium))
                            .foregroundColor(p.textSecondary)
                            .lineLimit(1)
                    }
                }
            }

            Spacer(minLength: 8)

            Button(action: {
                if !isProbing {
                    onRefresh()
                }
            }) {
                ZStack {
                    Circle()
                        .fill(p.bgSubtle)
                        .frame(width: 32, height: 32)
                        .overlay(
                            Circle().stroke(p.border.opacity(0.8), lineWidth: 1)
                        )

                    if isProbing {
                        ProgressView()
                            .controlSize(.small)
                    } else {
                        Image(systemName: "arrow.clockwise")
                            .font(.system(size: 12.5, weight: .semibold))
                            .foregroundColor(p.textPrimary)
                    }
                }
                .frame(width: 36, height: 36)
                .contentShape(Circle())
            }
            .buttonStyle(MacProtocolPressStyle(isEnabled: !isProbing, cornerRadius: 18, reduceMotion: reduceMotion))
            .disabled(isProbing)
            .help("Re-probe available transfer protocols")
            .accessibilityLabel("Re-probe transfer protocols")
        }
    }

    private func availableProtocolCard(option: MacProtocolOption, isSelected: Bool) -> some View {
        let accentBorder = isSelected ? p.indigo : p.border.opacity(0.85)
        let cardFill = isSelected
            ? p.indigoSubtle.opacity(p.isDark ? 0.78 : 0.85)
            : p.bgSubtle.opacity(p.isDark ? 0.65 : 0.72)

        return Button(action: {
            onSelect(option.protocolKind)
        }) {
            HStack(spacing: 10) {
                ZStack {
                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                        .fill(isSelected ? p.indigo : p.bgSurface)
                        .frame(width: 34, height: 34)
                        .overlay(
                            RoundedRectangle(cornerRadius: 10, style: .continuous)
                                .stroke(isSelected ? p.indigo : p.border.opacity(0.8), lineWidth: 1)
                        )
                    Image(systemName: option.protocolKind.symbolName)
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundColor(isSelected ? .white : p.indigoText)
                }

                VStack(alignment: .leading, spacing: 2) {
                    HStack(spacing: 6) {
                        Text(option.protocolKind.displayName)
                            .font(.system(size: 13.5, weight: .semibold))
                            .foregroundColor(p.textPrimary)
                            .lineLimit(1)

                        if option.protocolKind == .localSend && option.detail.hasPrefix("HTTP ") {
                            Text("HTTP")
                                .font(.system(size: 10, weight: .bold))
                                .foregroundColor(p.amberText)
                                .padding(.horizontal, 6)
                                .padding(.vertical, 2)
                                .background(
                                    Capsule()
                                        .fill(p.amberSubtle)
                                        .overlay(
                                            Capsule().stroke(p.amber.opacity(0.35), lineWidth: 1)
                                        )
                                )
                        }

                        if option.recommended {
                            Text("Recommended")
                                .font(.system(size: 10.5, weight: .semibold))
                                .foregroundColor(p.emeraldText)
                                .padding(.horizontal, 7)
                                .padding(.vertical, 2)
                                .background(
                                    Capsule()
                                        .fill(p.emeraldSubtle)
                                        .overlay(
                                            Capsule().stroke(p.emerald.opacity(0.30), lineWidth: 1)
                                        )
                                )
                        }
                    }

                    if !option.detail.isEmpty {
                        Text(option.detail)
                            .font(.system(size: 11.5))
                            .foregroundColor(p.textSecondary)
                            .lineLimit(1)
                            .truncationMode(.tail)
                    }
                }

                Spacer(minLength: 6)

                if !option.speedBadge.isEmpty {
                    Text(option.speedBadge)
                        .font(.system(size: 11, weight: .semibold).monospacedDigit())
                        .foregroundColor(isSelected ? p.indigoText : p.textSecondary)
                        .padding(.horizontal, 8)
                        .padding(.vertical, 3)
                        .background(
                            Capsule()
                                .fill(p.bgSurface)
                                .overlay(
                                    Capsule().stroke(
                                        isSelected ? p.indigo.opacity(0.45) : p.border.opacity(0.75),
                                        lineWidth: 1
                                    )
                                )
                        )
                }

                ZStack {
                    Circle()
                        .fill(isSelected ? p.indigo : Color.clear)
                        .frame(width: 18, height: 18)
                        .overlay(
                            Circle().stroke(isSelected ? Color.clear : p.border, lineWidth: 1.5)
                        )
                    if isSelected {
                        Image(systemName: "checkmark")
                            .font(.system(size: 9.5, weight: .bold))
                            .foregroundColor(.white)
                    }
                }
            }
            .padding(12)
            .background(
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .fill(cardFill)
                    .overlay(
                        RoundedRectangle(cornerRadius: 12, style: .continuous)
                            .stroke(accentBorder, lineWidth: isSelected ? 1.5 : 1.0)
                    )
            )
            .rotation3DEffect(
                .degrees(reduceMotion ? 0 : (isSelected ? -1.5 : 0)),
                axis: (x: 0, y: 1, z: 0),
                perspective: 0.45
            )
        }
        .buttonStyle(MacProtocolPressStyle(isEnabled: true, cornerRadius: 12, reduceMotion: reduceMotion))
        .accessibilityAddTraits(isSelected ? .isSelected : [])
        .accessibilityLabel("\(option.protocolKind.displayName), \(option.speedBadge)")
    }

    private func probingProtocolRow(option: MacProtocolOption) -> some View {
        HStack(spacing: 10) {
            ZStack {
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .fill(p.bgSurface)
                    .frame(width: 32, height: 32)
                    .overlay(
                        RoundedRectangle(cornerRadius: 10, style: .continuous)
                            .stroke(p.border.opacity(0.75), lineWidth: 1)
                    )
                Image(systemName: option.protocolKind.symbolName)
                    .font(.system(size: 14, weight: .semibold))
                    .foregroundColor(p.textMuted)
            }

            VStack(alignment: .leading, spacing: 2) {
                Text(option.protocolKind.displayName)
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundColor(p.textSecondary)
                Text(option.detail.isEmpty ? "Checking availability…" : option.detail)
                    .font(.system(size: 11.5))
                    .foregroundColor(p.textMuted)
                    .lineLimit(1)
            }

            Spacer()

            ProgressView()
                .controlSize(.small)
        }
        .padding(12)
        .background(
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .fill(p.bgSubtle.opacity(0.65))
                .overlay(
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .stroke(p.border.opacity(0.7), lineWidth: 1)
                )
        )
    }

    private var emptyAvailableNotice: some View {
        HStack(spacing: 10) {
            Image(systemName: "exclamationmark.triangle.fill")
                .font(.system(size: 14, weight: .semibold))
                .foregroundColor(p.amberText)
            Text(isProbing
                 ? "Checking available links to peer…"
                 : "No transfer links available. Connect a USB cable or join the same Wi-Fi, then Re-check.")
                .font(.system(size: 12))
                .foregroundColor(p.amberText)
                .fixedSize(horizontal: false, vertical: true)
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .fill(p.amberSubtle.opacity(0.78))
                .overlay(
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .stroke(p.amber.opacity(0.40), lineWidth: 1)
                )
        )
    }

    private var unavailableSection: some View {
        VStack(alignment: .leading, spacing: 6) {
            Button(action: {
                sheetState.unavailableExpanded.toggle()
            }) {
                HStack {
                    Text("Unavailable (\(unavailableOptions.count))")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundColor(p.textSecondary)
                    Spacer()
                    Image(systemName: sheetState.unavailableExpanded ? "chevron.up" : "chevron.down")
                        .font(.system(size: 11, weight: .semibold))
                        .foregroundColor(p.textMuted)
                }
                .padding(.horizontal, 4)
                .padding(.vertical, 5)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)

            if sheetState.unavailableExpanded {
                ForEach(unavailableOptions) { option in
                    unavailableProtocolRow(option: option)
                }
            }
        }
    }

    private func unavailableProtocolRow(option: MacProtocolOption) -> some View {
        let reason = (option.unavailableReason?.isEmpty == false) ? option.unavailableReason! : "Unavailable"
        return HStack(spacing: 10) {
            ZStack {
                RoundedRectangle(cornerRadius: 9, style: .continuous)
                    .fill(p.bgMuted.opacity(0.7))
                    .frame(width: 30, height: 30)
                Image(systemName: option.protocolKind.symbolName)
                    .font(.system(size: 13.5, weight: .medium))
                    .foregroundColor(p.textMuted)
            }

            VStack(alignment: .leading, spacing: 2) {
                Text(option.protocolKind.displayName)
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundColor(p.textSecondary)
                    .lineLimit(1)
                Text(reason)
                    .font(.system(size: 11.5))
                    .foregroundColor(p.textMuted)
                    .lineLimit(1)
                    .truncationMode(.tail)
            }

            Spacer(minLength: 0)
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 10)
        .background(
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .fill(p.bgSubtle.opacity(0.55))
                .overlay(
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .stroke(p.border.opacity(0.65), lineWidth: 1)
                )
        )
        .opacity(0.52)
        .allowsHitTesting(false)
        .accessibilityElement(children: .combine)
        .accessibilityLabel("\(option.protocolKind.displayName), unavailable: \(reason)")
    }

    private var footerView: some View {
        let hasAvailable = !availableOptions.isEmpty
        let canSend = hasAvailable && resolvedSelection != nil
        let ctaLabel = resolvedSelection.map { "Send via \($0.protocolKind.shortLabel)" } ?? "Send via Link"

        return HStack(spacing: 8) {
            Button(action: onCancel) {
                Text("Cancel")
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundColor(p.textSecondary)
                    .padding(.horizontal, 14)
                    .padding(.vertical, 9)
                    .background(
                        Capsule()
                            .fill(p.bgSubtle)
                            .overlay(Capsule().stroke(p.border.opacity(0.75), lineWidth: 1))
                    )
            }
            .buttonStyle(MacProtocolPressStyle(isEnabled: true, cornerRadius: 20, reduceMotion: reduceMotion))

            if !hasAvailable {
                Button(action: {
                    if !isProbing {
                        onRefresh()
                    }
                }) {
                    HStack(spacing: 5) {
                        Image(systemName: "arrow.clockwise")
                            .font(.system(size: 11.5, weight: .semibold))
                        Text(isProbing ? "Checking…" : "Re-check")
                            .font(.system(size: 13, weight: .semibold))
                    }
                    .foregroundColor(isProbing ? p.textMuted : p.indigoText)
                    .padding(.horizontal, 14)
                    .padding(.vertical, 9)
                    .background(
                        Capsule()
                            .fill(p.indigoSubtle)
                            .overlay(Capsule().stroke(p.indigo.opacity(0.28), lineWidth: 1))
                    )
                }
                .buttonStyle(MacProtocolPressStyle(isEnabled: !isProbing, cornerRadius: 20, reduceMotion: reduceMotion))
                .disabled(isProbing)
            }

            Spacer(minLength: 4)

            Button(action: {
                if let chosen = resolvedSelection?.protocolKind {
                    onConfirm(chosen)
                }
            }) {
                HStack(spacing: 6) {
                    Image(systemName: "paperplane.fill")
                        .font(.system(size: 12, weight: .semibold))
                    Text(ctaLabel)
                        .font(.system(size: 13, weight: .semibold))
                        .lineLimit(1)
                }
                .foregroundColor(canSend ? .white : p.textMuted)
                .padding(.horizontal, 16)
                .padding(.vertical, 9)
                .background(
                    Capsule()
                        .fill(canSend ? p.indigo : p.bgMuted)
                        .overlay(
                            Capsule().stroke(canSend ? p.indigo : p.border.opacity(0.7), lineWidth: 1)
                        )
                )
            }
            .buttonStyle(MacProtocolPressStyle(isEnabled: canSend, cornerRadius: 20, reduceMotion: reduceMotion))
            .disabled(!canSend)
        }
    }
}

private struct MacProtocolTransferPathPreview: View {
    let p: MacThemePalette
    let peerName: String
    let protocolKind: MacTransferProtocol?
    let hasAvailable: Bool
    let isProbing: Bool
    let reduceMotion: Bool

    private var isActive: Bool {
        (hasAvailable || isProbing) && protocolKind != nil
    }

    private var accentColor: Color {
        switch protocolKind {
        case .usb: return p.catGreen
        case .lan: return p.indigo
        case .p2p: return p.catTeal
        case .ble: return p.catIndigo
        case .localSend: return p.catGreen
        case .quickShare: return p.catTeal
        case .none: return p.border
        }
    }

    private var cycleDuration: Double {
        switch protocolKind {
        case .usb: return 0.95
        case .p2p: return 1.15
        case .lan: return 1.45
        case .ble: return 1.85
        case .localSend: return 1.35
        case .quickShare: return 1.25
        case .none: return 1.60
        }
    }

    private var morphTiltDegrees: Double {
        guard !reduceMotion && isActive else { return 0 }
        switch protocolKind {
        case .usb: return -2.5
        case .lan: return 0.0
        case .p2p: return 2.5
        case .ble: return -1.5
        case .localSend: return 0.0
        case .quickShare: return 1.5
        case .none: return 0.0
        }
    }

    private var receiverSymbol: String {
        let lower = peerName.lowercased()
        if lower.contains("mac") || lower.contains("book") || lower.contains("desktop") || lower.contains("linux") || lower.contains("pc") {
            return "laptopcomputer"
        }
        return "iphone.gen3"
    }

    var body: some View {
        TimelineView(.animation(minimumInterval: 1.0 / 60.0, paused: reduceMotion || !isActive)) { timeline in
            let now = timeline.date.timeIntervalSinceReferenceDate
            let phase: Double = (reduceMotion || !isActive)
                ? 0.5
                : (now.truncatingRemainder(dividingBy: cycleDuration) / cycleDuration)

            HStack(spacing: 10) {
                endpointNode(symbol: "laptopcomputer")

                GeometryReader { geo in
                    let w = max(48, geo.size.width)
                    let tileSize: CGFloat = 20
                    let usableW = max(16, w - tileSize)
                    let packetX = CGFloat(phase - 0.5) * usableW
                    let packetLift = (reduceMotion || !isActive) ? 0 : -CGFloat(sin(phase * .pi)) * 3.0
                    let packetYaw = (reduceMotion || !isActive) ? 0.0 : sin(phase * .pi * 2.0) * 12.0

                    ZStack {
                        Canvas { context, size in
                            let midY = size.height * 0.5
                            switch protocolKind {
                            case .usb:
                                var rail = Path()
                                rail.move(to: CGPoint(x: 0, y: midY))
                                rail.addLine(to: CGPoint(x: size.width, y: midY))
                                context.stroke(rail, with: .color(accentColor.opacity(0.26)), style: StrokeStyle(lineWidth: 5, lineCap: .round))
                                context.stroke(
                                    rail,
                                    with: .linearGradient(
                                        Gradient(colors: [accentColor.opacity(0.75), accentColor, p.catTeal]),
                                        startPoint: CGPoint(x: 0, y: midY),
                                        endPoint: CGPoint(x: size.width, y: midY)
                                    ),
                                    style: StrokeStyle(lineWidth: 3, lineCap: .round)
                                )
                                let leftCollar = Path(roundedRect: CGRect(x: 0, y: midY - 4, width: 6, height: 8), cornerRadius: 2)
                                let rightCollar = Path(roundedRect: CGRect(x: size.width - 6, y: midY - 4, width: 6, height: 8), cornerRadius: 2)
                                context.fill(leftCollar, with: .color(accentColor))
                                context.fill(rightCollar, with: .color(accentColor))

                            case .lan, .localSend, .quickShare:
                                var rail = Path()
                                rail.move(to: CGPoint(x: 0, y: midY))
                                rail.addLine(to: CGPoint(x: size.width, y: midY))
                                context.stroke(
                                    rail,
                                    with: .linearGradient(
                                        Gradient(colors: [accentColor.opacity(0.35), accentColor, accentColor.opacity(0.35)]),
                                        startPoint: CGPoint(x: 0, y: midY),
                                        endPoint: CGPoint(x: size.width, y: midY)
                                    ),
                                    style: StrokeStyle(lineWidth: 2.5, lineCap: .round)
                                )
                                let routerX = size.width * 0.5
                                let waveRadius = 8.0 + (reduceMotion ? 0.4 : phase) * 8.0
                                let waveAlpha = reduceMotion ? 0.22 : (1.0 - phase) * 0.35
                                let waveRect = CGRect(x: routerX - waveRadius, y: midY - waveRadius, width: waveRadius * 2, height: waveRadius * 2)
                                context.stroke(Path(ellipseIn: waveRect), with: .color(accentColor.opacity(waveAlpha)), lineWidth: 1.5)
                                let hubRect = CGRect(x: routerX - 6, y: midY - 6, width: 12, height: 12)
                                context.fill(Path(ellipseIn: hubRect), with: .color(p.bgSurface))
                                context.stroke(Path(ellipseIn: hubRect), with: .color(accentColor), lineWidth: 1.6)

                            case .p2p:
                                var rail = Path()
                                rail.move(to: CGPoint(x: 0, y: midY))
                                rail.addLine(to: CGPoint(x: size.width, y: midY))
                                context.stroke(
                                    rail,
                                    with: .linearGradient(
                                        Gradient(colors: [accentColor.opacity(0.35), accentColor, p.indigo]),
                                        startPoint: CGPoint(x: 0, y: midY),
                                        endPoint: CGPoint(x: size.width, y: midY)
                                    ),
                                    style: StrokeStyle(lineWidth: 3, lineCap: .round)
                                )
                                let shift = reduceMotion ? 0.0 : phase * 14.0
                                for i in 0..<3 {
                                    let rawX = size.width * 0.22 + CGFloat(i) * (size.width * 0.24) + CGFloat(shift)
                                    let cx = rawX.truncatingRemainder(dividingBy: max(1, size.width))
                                    var arc = Path()
                                    arc.addArc(
                                        center: CGPoint(x: cx, y: midY),
                                        radius: 7,
                                        startAngle: .degrees(-50),
                                        endAngle: .degrees(50),
                                        clockwise: false
                                    )
                                    context.stroke(arc, with: .color(accentColor.opacity(0.55)), style: StrokeStyle(lineWidth: 1.6, lineCap: .round))
                                }

                            case .ble:
                                var rail = Path()
                                rail.move(to: CGPoint(x: 0, y: midY))
                                rail.addLine(to: CGPoint(x: size.width, y: midY))
                                context.stroke(
                                    rail,
                                    with: .color(accentColor.opacity(0.45)),
                                    style: StrokeStyle(lineWidth: 2, lineCap: .round, dash: [6, 6])
                                )
                                if !reduceMotion {
                                    let pulseX = CGFloat(phase) * usableW + tileSize * 0.5
                                    let pulseRect = CGRect(x: pulseX - 11, y: midY - 11, width: 22, height: 22)
                                    context.fill(Path(ellipseIn: pulseRect), with: .color(accentColor.opacity((1.0 - phase) * 0.28)))
                                }

                            case .none:
                                var rail = Path()
                                rail.move(to: CGPoint(x: 0, y: midY))
                                rail.addLine(to: CGPoint(x: size.width, y: midY))
                                context.stroke(
                                    rail,
                                    with: .color(p.border),
                                    style: StrokeStyle(lineWidth: 2, lineCap: .round, dash: [5, 6])
                                )
                            }
                        }
                        .drawingGroup()

                        if isActive, let activeKind = protocolKind {
                            ZStack {
                                RoundedRectangle(cornerRadius: 6, style: .continuous)
                                    .fill(accentColor)
                                    .frame(width: tileSize, height: tileSize)
                                    .overlay(
                                        RoundedRectangle(cornerRadius: 6, style: .continuous)
                                            .stroke(Color.white.opacity(0.55), lineWidth: 0.75)
                                    )
                                Image(systemName: activeKind.symbolName)
                                    .font(.system(size: 10, weight: .bold))
                                    .foregroundColor(.white)
                            }
                            .rotation3DEffect(
                                .degrees(packetYaw),
                                axis: (x: 0, y: 1, z: 0),
                                perspective: 0.5
                            )
                            .offset(x: packetX, y: packetLift)
                        }
                    }
                }
                .frame(height: 36)

                endpointNode(symbol: receiverSymbol)
            }
        }
        .padding(.horizontal, 12)
        .frame(height: 54)
        .background(
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .fill(p.bgSubtle.opacity(0.85))
                .overlay(
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .stroke(isActive ? accentColor.opacity(0.35) : p.border.opacity(0.75), lineWidth: 1)
                )
        )
        .rotation3DEffect(
            .degrees(morphTiltDegrees),
            axis: (x: 1, y: 0, z: 0),
            perspective: 0.5
        )
        .animation(reduceMotion ? nil : .spring(response: 0.30, dampingFraction: 1.0), value: protocolKind)
    }

    private func endpointNode(symbol: String) -> some View {
        ZStack {
            RoundedRectangle(cornerRadius: 10, style: .continuous)
                .fill(isActive ? accentColor.opacity(0.14) : p.bgSurface)
                .frame(width: 32, height: 32)
                .overlay(
                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                        .stroke(isActive ? accentColor.opacity(0.42) : p.border.opacity(0.75), lineWidth: 1)
                )
            Image(systemName: symbol)
                .font(.system(size: 14, weight: .semibold))
                .foregroundColor(isActive ? accentColor : p.textMuted)
        }
    }
}

private final class MacProtocolPressHoverState: ObservableObject {
    @Published var isHovered: Bool = false
}

private struct MacProtocolPressStyle: ButtonStyle {
    let isEnabled: Bool
    let cornerRadius: CGFloat
    let reduceMotion: Bool

    func makeBody(configuration: Configuration) -> some View {
        MacProtocolPressBody(
            configuration: configuration,
            isEnabled: isEnabled,
            cornerRadius: cornerRadius,
            reduceMotion: reduceMotion
        )
    }
}

private struct MacProtocolPressBody: View {
    let configuration: ButtonStyleConfiguration
    let isEnabled: Bool
    let cornerRadius: CGFloat
    let reduceMotion: Bool
    @StateObject private var hoverState = MacProtocolPressHoverState()

    var body: some View {
        let pressed = isEnabled && configuration.isPressed
        let scale: CGFloat = pressed ? 0.96 : 1.0
        let tiltDegrees: Double = (isEnabled && !reduceMotion)
            ? (pressed ? 3.0 : (hoverState.isHovered ? -2.0 : 0.0))
            : 0.0

        configuration.label
            .scaleEffect(scale)
            .rotation3DEffect(
                .degrees(tiltDegrees),
                axis: (x: 1, y: 0, z: 0),
                perspective: 0.45
            )
            .opacity(pressed ? 0.93 : 1.0)
            .animation(
                reduceMotion ? nil : .easeOut(duration: 0.15),
                value: pressed
            )
            .animation(
                reduceMotion ? nil : .easeOut(duration: 0.15),
                value: hoverState.isHovered
            )
            .onHover { hovering in
                hoverState.isHovered = isEnabled ? hovering : false
            }
    }
}
