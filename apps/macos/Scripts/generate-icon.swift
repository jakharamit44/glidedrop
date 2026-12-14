import AppKit
import Foundation
import zlib

func drawIcon(in ctx: CGContext, size: CGFloat, fullBleed: Bool = false, edgeToEdgeSquircle: Bool = false) {
    ctx.setAllowsAntialiasing(true)
    ctx.setShouldAntialias(true)

    let scale = size / 1024.0
    let margin: CGFloat = (fullBleed || edgeToEdgeSquircle) ? 0.0 : (100.0 * scale)
    let bodySize: CGFloat = size - 2 * margin
    let iconRect = CGRect(x: margin, y: margin, width: bodySize, height: bodySize)
    let cornerRadius: CGFloat = fullBleed ? 0.0 : (edgeToEdgeSquircle ? (230.0 * scale) : (185.0 * scale))
    let squirclePath = CGPath(roundedRect: iconRect, cornerWidth: cornerRadius, cornerHeight: cornerRadius, transform: nil)

    // 1. Native macOS Drop Shadow under Squircle (only when padded on macOS canvas)
    if !fullBleed && !edgeToEdgeSquircle {
        ctx.saveGState()
        ctx.setShadow(
            offset: CGSize(width: 0, height: -22.0 * scale),
            blur: 32.0 * scale,
            color: NSColor.black.withAlphaComponent(0.42).cgColor
        )
        ctx.addPath(squirclePath)
        ctx.setFillColor(NSColor(red: 0.015, green: 0.03, blue: 0.07, alpha: 1.0).cgColor)
        ctx.fillPath()
        ctx.restoreGState()
    }

    // 2. Base Surface (Clipped)
    ctx.saveGState()
    ctx.addPath(squirclePath)
    ctx.clip()

    let cs = CGColorSpaceCreateDeviceRGB()

    // Oceanic Deep Midnight / Sapphire Gradient
    let bgColors = [
        NSColor(red: 0.06, green: 0.13, blue: 0.29, alpha: 1.0).cgColor,
        NSColor(red: 0.027, green: 0.075, blue: 0.20, alpha: 1.0).cgColor,
        NSColor(red: 0.008, green: 0.024, blue: 0.08, alpha: 1.0).cgColor
    ] as CFArray
    if let bgGradient = CGGradient(colorsSpace: cs, colors: bgColors, locations: [0.0, 0.52, 1.0]) {
        ctx.drawLinearGradient(
            bgGradient,
            start: CGPoint(x: size / 2, y: size - margin),
            end: CGPoint(x: size / 2, y: margin),
            options: []
        )
    }

    let cx = size / 2.0
    let cy = size / 2.0
    let u = bodySize / 100.0
    func pt(_ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: cx + x * u, y: cy - y * u) }

    // 3. Ambient cyan/indigo glow
    if size >= 32 {
        let outerGlowColors = [
            NSColor(red: 0.08, green: 0.68, blue: 1.00, alpha: 0.30).cgColor,
            NSColor(red: 0.24, green: 0.42, blue: 0.96, alpha: 0.13).cgColor,
            NSColor.clear.cgColor
        ] as CFArray
        if let outerGlow = CGGradient(colorsSpace: cs, colors: outerGlowColors, locations: [0.0, 0.48, 1.0]) {
            ctx.drawRadialGradient(
                outerGlow,
                startCenter: CGPoint(x: cx, y: cy),
                startRadius: 0,
                endCenter: CGPoint(x: cx, y: cy),
                endRadius: 44.0 * u,
                options: []
            )
        }
    }

    // 4. Tapered luminous horizon beam through the center node
    if size >= 48 {
        ctx.saveGState()
        let beam = CGMutablePath()
        beam.move(to: pt(-28, 0))
        beam.addQuadCurve(to: pt(0, -1.2), control: pt(-13, -1.2))
        beam.addQuadCurve(to: pt(28, 0), control: pt(13, -1.2))
        beam.addQuadCurve(to: pt(0, 1.2), control: pt(13, 1.2))
        beam.addQuadCurve(to: pt(-28, 0), control: pt(-13, 1.2))
        beam.closeSubpath()
        ctx.addPath(beam)
        ctx.clip()
        let beamColors = [
            NSColor(red: 0.22, green: 0.80, blue: 1.0, alpha: 0.0).cgColor,
            NSColor(red: 0.45, green: 0.90, blue: 1.0, alpha: 0.48).cgColor,
            NSColor(red: 0.85, green: 0.98, blue: 1.0, alpha: 0.72).cgColor,
            NSColor(red: 0.45, green: 0.90, blue: 1.0, alpha: 0.48).cgColor,
            NSColor(red: 0.22, green: 0.80, blue: 1.0, alpha: 0.0).cgColor
        ] as CFArray
        if let bg = CGGradient(colorsSpace: cs, colors: beamColors, locations: [0.0, 0.28, 0.5, 0.72, 1.0]) {
            ctx.drawLinearGradient(bg, start: pt(-28, 0), end: pt(28, 0), options: [])
        }
        ctx.restoreGState()
    }

    // 5. Mirrored Aerodynamic Glide Chevrons / Transfer Wings
    func glideWing(mirrored: Bool) -> CGPath {
        let s: CGFloat = mirrored ? -1.0 : 1.0
        let p = CGMutablePath()
        p.move(to: pt(-31 * s, -10.5 * s))
        p.addQuadCurve(to: pt(29 * s, -24.0 * s), control: pt(-1 * s, -27.0 * s))
        p.addQuadCurve(to: pt(13.5 * s, 0.5 * s), control: pt(23.5 * s, -11.0 * s))
        p.addQuadCurve(to: pt(1.5 * s, -11.5 * s), control: pt(7.5 * s, -6.5 * s))
        p.addQuadCurve(to: pt(-31 * s, -10.5 * s), control: pt(-15 * s, -12.5 * s))
        p.closeSubpath()
        return p
    }

    let upperWing = glideWing(mirrored: false)
    let lowerWing = glideWing(mirrored: true)

    // Upper wing (Sky Cyan -> Ice White)
    if size >= 64 {
        ctx.saveGState()
        ctx.setShadow(offset: .zero, blur: 18.0 * scale, color: NSColor(red: 0.22, green: 0.80, blue: 1.0, alpha: 0.52).cgColor)
        ctx.addPath(upperWing)
        ctx.setFillColor(NSColor(red: 0.22, green: 0.80, blue: 1.0, alpha: 0.28).cgColor)
        ctx.fillPath()
        ctx.restoreGState()
    }

    ctx.saveGState()
    ctx.addPath(upperWing)
    ctx.clip()
    let upperColors = [
        NSColor(red: 0.96, green: 0.99, blue: 1.00, alpha: 1.0).cgColor,
        NSColor(red: 0.42, green: 0.87, blue: 1.00, alpha: 1.0).cgColor,
        NSColor(red: 0.06, green: 0.63, blue: 0.97, alpha: 1.0).cgColor
    ] as CFArray
    if let ug = CGGradient(colorsSpace: cs, colors: upperColors, locations: [0.0, 0.52, 1.0]) {
        ctx.drawLinearGradient(ug, start: pt(29, -24), end: pt(-31, -10.5), options: [])
    }
    ctx.restoreGState()

    // Lower wing (Luminous Cyan -> Electric Indigo)
    if size >= 64 {
        ctx.saveGState()
        ctx.setShadow(offset: .zero, blur: 18.0 * scale, color: NSColor(red: 0.35, green: 0.45, blue: 1.0, alpha: 0.52).cgColor)
        ctx.addPath(lowerWing)
        ctx.setFillColor(NSColor(red: 0.35, green: 0.45, blue: 1.0, alpha: 0.28).cgColor)
        ctx.fillPath()
        ctx.restoreGState()
    }

    ctx.saveGState()
    ctx.addPath(lowerWing)
    ctx.clip()
    let lowerColors = [
        NSColor(red: 0.56, green: 0.92, blue: 1.00, alpha: 1.0).cgColor,
        NSColor(red: 0.16, green: 0.66, blue: 0.98, alpha: 1.0).cgColor,
        NSColor(red: 0.38, green: 0.43, blue: 0.97, alpha: 1.0).cgColor
    ] as CFArray
    if let lg = CGGradient(colorsSpace: cs, colors: lowerColors, locations: [0.0, 0.52, 1.0]) {
        ctx.drawLinearGradient(lg, start: pt(-29, 24), end: pt(31, 10.5), options: [])
    }
    ctx.restoreGState()

    // Subtle specular rim on the wings at Retina sizes
    if size >= 128 {
        ctx.saveGState()
        ctx.setLineWidth(max(1.0, 2.0 * scale))
        ctx.addPath(upperWing)
        ctx.setStrokeColor(NSColor(white: 1.0, alpha: 0.42).cgColor)
        ctx.strokePath()
        ctx.addPath(lowerWing)
        ctx.setStrokeColor(NSColor(red: 0.72, green: 0.94, blue: 1.0, alpha: 0.34).cgColor)
        ctx.strokePath()
        ctx.restoreGState()
    }

    // 6. Central Glowing Cyan-White Horizon Node
    let nodeRadius: CGFloat = size <= 16 ? 1.4 : 4.8 * u
    if size >= 32 {
        let haloColors = [
            NSColor(red: 0.60, green: 0.96, blue: 1.0, alpha: 0.85).cgColor,
            NSColor(red: 0.18, green: 0.76, blue: 1.0, alpha: 0.20).cgColor,
            NSColor.clear.cgColor
        ] as CFArray
        if let hg = CGGradient(colorsSpace: cs, colors: haloColors, locations: [0.0, 0.55, 1.0]) {
            ctx.drawRadialGradient(
                hg,
                startCenter: CGPoint(x: cx, y: cy),
                startRadius: 0,
                endCenter: CGPoint(x: cx, y: cy),
                endRadius: nodeRadius * 2.5,
                options: []
            )
        }
    }

    ctx.saveGState()
    if size >= 64 {
        ctx.setShadow(offset: .zero, blur: 18.0 * scale, color: NSColor(red: 0.45, green: 0.92, blue: 1.0, alpha: 1.0).cgColor)
    }
    ctx.setFillColor(NSColor.white.cgColor)
    ctx.fillEllipse(in: CGRect(x: cx - nodeRadius, y: cy - nodeRadius, width: nodeRadius * 2, height: nodeRadius * 2))
    ctx.restoreGState()

    // 7. Glass Edge Rim along Squircle border
    if !fullBleed {
        ctx.addPath(squirclePath)
        ctx.setLineWidth(max(1.0, 2.0 * scale))
        let rimColors = [
            NSColor(white: 1.0, alpha: 0.32).cgColor,
            NSColor(white: 1.0, alpha: 0.06).cgColor
        ] as CFArray
        if let rimGrad = CGGradient(colorsSpace: cs, colors: rimColors, locations: [0.0, 1.0]) {
            ctx.replacePathWithStrokedPath()
            ctx.clip()
            ctx.drawLinearGradient(
                rimGrad,
                start: CGPoint(x: size / 2, y: size - margin),
                end: CGPoint(x: size / 2, y: margin),
                options: []
            )
        }
    }

    ctx.restoreGState()
}

private func pngCrc32(_ data: Data) -> UInt32 {
    return data.withUnsafeBytes { ptr in
        guard let base = ptr.bindMemory(to: Bytef.self).baseAddress else { return 0 }
        return UInt32(zlib.crc32(0, base, uInt(ptr.count)))
    }
}

private func makePngChunk(type: String, payload: Data) -> Data {
    var chunk = Data()
    var lenBE = UInt32(payload.count).bigEndian
    chunk.append(Data(bytes: &lenBE, count: 4))
    let typeData = Data(type.utf8)
    chunk.append(typeData)
    chunk.append(payload)
    var crcInput = Data(capacity: 4 + payload.count)
    crcInput.append(typeData)
    crcInput.append(payload)
    var crcBE = pngCrc32(crcInput).bigEndian
    chunk.append(Data(bytes: &crcBE, count: 4))
    return chunk
}

private func zlibCompressBest(_ input: [UInt8]) -> Data {
    var bound = compressBound(uLong(input.count))
    var out = [UInt8](repeating: 0, count: Int(bound))
    let rc = input.withUnsafeBufferPointer { inPtr in
        out.withUnsafeMutableBufferPointer { outPtr in
            compress2(outPtr.baseAddress, &bound, inPtr.baseAddress, uLong(input.count), Z_BEST_COMPRESSION)
        }
    }
    guard rc == Z_OK else {
        fatalError("zlib compress2 failed with status \(rc)")
    }
    return Data(out.prefix(Int(bound)))
}

private struct QuantizedColor: Hashable {
    let r: UInt8
    let g: UInt8
    let b: UInt8
    let a: UInt8
}

private func encodeCompactIndexedPng(width: Int, height: Int, premultipliedRgba: UnsafePointer<UInt8>, maxColors: Int) -> Data {
    let pixelCount = width * height
    var unpremul = [QuantizedColor](repeating: QuantizedColor(r: 0, g: 0, b: 0, a: 0), count: pixelCount)
    var counts: [QuantizedColor: Int] = [:]
    counts.reserveCapacity(16384)

    for i in 0..<pixelCount {
        let base = i * 4
        let pr = Int(premultipliedRgba[base])
        let pg = Int(premultipliedRgba[base + 1])
        let pb = Int(premultipliedRgba[base + 2])
        let pa = Int(premultipliedRgba[base + 3])
        let c: QuantizedColor
        if pa == 0 {
            c = QuantizedColor(r: 0, g: 0, b: 0, a: 0)
        } else if pa == 255 {
            c = QuantizedColor(r: UInt8(pr), g: UInt8(pg), b: UInt8(pb), a: 255)
        } else {
            let r = min(255, (pr * 255 + pa / 2) / pa)
            let g = min(255, (pg * 255 + pa / 2) / pa)
            let b = min(255, (pb * 255 + pa / 2) / pa)
            c = QuantizedColor(r: UInt8(r), g: UInt8(g), b: UInt8(b), a: UInt8(pa))
        }
        unpremul[i] = c
        counts[c, default: 0] += 1
    }

    var palette: [QuantizedColor]
    if counts.count <= maxColors {
        palette = Array(counts.keys)
    } else {
        typealias ColorBox = [(color: QuantizedColor, count: Int)]
        var boxes: [ColorBox] = [counts.map { ($0.key, $0.value) }]

        func boxScore(_ box: ColorBox) -> Double {
            guard box.count > 1 else { return 0 }
            var minR = 255, maxR = 0, minG = 255, maxG = 0, minB = 255, maxB = 0, minA = 255, maxA = 0
            var total = 0
            for (c, n) in box {
                total += n
                let r = Int(c.r), g = Int(c.g), b = Int(c.b), a = Int(c.a)
                if r < minR { minR = r }; if r > maxR { maxR = r }
                if g < minG { minG = g }; if g > maxG { maxG = g }
                if b < minB { minB = b }; if b > maxB { maxB = b }
                if a < minA { minA = a }; if a > maxA { maxA = a }
            }
            let spread = max(maxR - minR, max(maxG - minG, max(maxB - minB, maxA - minA)))
            return sqrt(Double(total)) * Double(spread)
        }

        while boxes.count < maxColors {
            guard let bestIdx = boxes.indices.max(by: { boxScore(boxes[$0]) < boxScore(boxes[$1]) }),
                  boxScore(boxes[bestIdx]) > 0 else {
                break
            }
            var box = boxes.remove(at: bestIdx)
            var minR = 255, maxR = 0, minG = 255, maxG = 0, minB = 255, maxB = 0, minA = 255, maxA = 0
            for (c, _) in box {
                let r = Int(c.r), g = Int(c.g), b = Int(c.b), a = Int(c.a)
                if r < minR { minR = r }; if r > maxR { maxR = r }
                if g < minG { minG = g }; if g > maxG { maxG = g }
                if b < minB { minB = b }; if b > maxB { maxB = b }
                if a < minA { minA = a }; if a > maxA { maxA = a }
            }
            let rSpan = maxR - minR, gSpan = maxG - minG, bSpan = maxB - minB, aSpan = maxA - minA
            let maxSpan = max(rSpan, max(gSpan, max(bSpan, aSpan)))
            if aSpan == maxSpan {
                box.sort { $0.color.a < $1.color.a }
            } else if rSpan == maxSpan {
                box.sort { $0.color.r < $1.color.r }
            } else if gSpan == maxSpan {
                box.sort { $0.color.g < $1.color.g }
            } else {
                box.sort { $0.color.b < $1.color.b }
            }
            let mid = box.count / 2
            boxes.append(Array(box[..<mid]))
            boxes.append(Array(box[mid...]))
        }

        palette = boxes.map { box in
            var sr = 0, sg = 0, sb = 0, sa = 0, tot = 0
            for (c, n) in box {
                sr += Int(c.r) * n
                sg += Int(c.g) * n
                sb += Int(c.b) * n
                sa += Int(c.a) * n
                tot += n
            }
            let div = max(1, tot)
            return QuantizedColor(
                r: UInt8((sr + div / 2) / div),
                g: UInt8((sg + div / 2) / div),
                b: UInt8((sb + div / 2) / div),
                a: UInt8((sa + div / 2) / div)
            )
        }
    }

    palette.sort { lhs, rhs in
        if lhs.a != rhs.a { return lhs.a < rhs.a }
        let lLum = Int(lhs.r) * 299 + Int(lhs.g) * 587 + Int(lhs.b) * 114
        let rLum = Int(rhs.r) * 299 + Int(rhs.g) * 587 + Int(rhs.b) * 114
        return lLum < rLum
    }

    var colorMap: [QuantizedColor: UInt8] = [:]
    colorMap.reserveCapacity(counts.count)
    for c in counts.keys {
        var bestIdx = 0
        var bestDist = Int.max
        let cr = Int(c.r), cg = Int(c.g), cb = Int(c.b), ca = Int(c.a)
        for (idx, p) in palette.enumerated() {
            let dr = cr - Int(p.r)
            let dg = cg - Int(p.g)
            let db = cb - Int(p.b)
            let da = ca - Int(p.a)
            let dist = dr * dr + dg * dg + db * db + da * da
            if dist < bestDist {
                bestDist = dist
                bestIdx = idx
                if dist == 0 { break }
            }
        }
        colorMap[c] = UInt8(bestIdx)
    }

    var filter0 = [UInt8](repeating: 0, count: height * (1 + width))
    var filter1 = [UInt8](repeating: 0, count: height * (1 + width))
    var filter2 = [UInt8](repeating: 0, count: height * (1 + width))
    var prevRow = [UInt8](repeating: 0, count: width)

    for y in 0..<height {
        let outBase = y * (1 + width)
        filter0[outBase] = 0
        filter1[outBase] = 1
        filter2[outBase] = 2
        var left: UInt8 = 0
        for x in 0..<width {
            let idx = colorMap[unpremul[y * width + x]] ?? 0
            filter0[outBase + 1 + x] = idx
            filter1[outBase + 1 + x] = idx &- left
            filter2[outBase + 1 + x] = idx &- prevRow[x]
            left = idx
            prevRow[x] = idx
        }
    }

    let c0 = zlibCompressBest(filter0)
    let c1 = zlibCompressBest(filter1)
    let c2 = zlibCompressBest(filter2)
    let bestIdat = [c0, c1, c2].min(by: { $0.count < $1.count })!

    var ihdr = Data(capacity: 13)
    var wBE = UInt32(width).bigEndian
    var hBE = UInt32(height).bigEndian
    ihdr.append(Data(bytes: &wBE, count: 4))
    ihdr.append(Data(bytes: &hBE, count: 4))
    ihdr.append(contentsOf: [8, 3, 0, 0, 0]) // 8-bit indexed color

    var plte = Data(capacity: palette.count * 3)
    var trns = Data(capacity: palette.count)
    for p in palette {
        plte.append(contentsOf: [p.r, p.g, p.b])
        trns.append(p.a)
    }

    var png = Data([0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A])
    png.append(makePngChunk(type: "IHDR", payload: ihdr))
    png.append(makePngChunk(type: "PLTE", payload: plte))
    if palette.contains(where: { $0.a < 255 }) {
        png.append(makePngChunk(type: "tRNS", payload: trns))
    }
    png.append(makePngChunk(type: "IDAT", payload: bestIdat))
    png.append(makePngChunk(type: "IEND", payload: Data()))
    return png
}

func renderExactPng(pixels: Int, fullBleed: Bool = false, edgeToEdgeSquircle: Bool = false, maxColors: Int = 160) -> Data {
    let size = CGFloat(pixels)
    let colorSpace = CGColorSpaceCreateDeviceRGB()
    let bitmapInfo = CGImageAlphaInfo.premultipliedLast.rawValue
    guard let ctx = CGContext(
        data: nil,
        width: pixels,
        height: pixels,
        bitsPerComponent: 8,
        bytesPerRow: pixels * 4,
        space: colorSpace,
        bitmapInfo: bitmapInfo
    ) else {
        fatalError("Failed to create CGContext for \(pixels)x\(pixels)")
    }

    drawIcon(in: ctx, size: size, fullBleed: fullBleed, edgeToEdgeSquircle: edgeToEdgeSquircle)

    if let rawPtr = ctx.data?.assumingMemoryBound(to: UInt8.self) {
        return encodeCompactIndexedPng(width: pixels, height: pixels, premultipliedRgba: rawPtr, maxColors: maxColors)
    }

    guard let cgImage = ctx.makeImage() else {
        fatalError("Failed to create CGImage")
    }
    let rep = NSBitmapImageRep(cgImage: cgImage)
    guard let pngData = rep.representation(using: .png, properties: [:]) else {
        fatalError("Failed to export PNG data")
    }
    return pngData
}

private func compactIcnsPngChunks(icnsPath: String, pngByChunkType: [String: Data]) throws {
    let url = URL(fileURLWithPath: icnsPath)
    let orig = try Data(contentsOf: url)
    guard orig.count >= 8, String(data: orig.subdata(in: 0..<4), encoding: .ascii) == "icns" else {
        return
    }
    var body = Data()
    var offset = 8
    while offset + 8 <= orig.count {
        let typeData = orig.subdata(in: offset..<(offset + 4))
        let chunkType = String(data: typeData, encoding: .ascii) ?? ""
        let lenBE = orig.subdata(in: (offset + 4)..<(offset + 8)).withUnsafeBytes {
            $0.load(as: UInt32.self).bigEndian
        }
        let chunkLen = Int(lenBE)
        guard chunkLen >= 8, offset + chunkLen <= orig.count else { break }
        let payload = orig.subdata(in: (offset + 8)..<(offset + chunkLen))
        let replacement = (payload.starts(with: [0x89, 0x50, 0x4E, 0x47]) ? pngByChunkType[chunkType] : nil) ?? payload
        var newLenBE = UInt32(8 + replacement.count).bigEndian
        body.append(typeData)
        body.append(Data(bytes: &newLenBE, count: 4))
        body.append(replacement)
        offset += chunkLen
    }
    var out = Data("icns".utf8)
    var totalLenBE = UInt32(8 + body.count).bigEndian
    out.append(Data(bytes: &totalLenBE, count: 4))
    out.append(body)
    try out.write(to: url, options: .atomic)
}

private enum IconGenError: Error, LocalizedError {
    case iconutilFailed(Int32)

    var errorDescription: String? {
        switch self {
        case .iconutilFailed(let code):
            return "iconutil failed with exit code \(code)"
        }
    }
}

private func runGenerateIcon() throws {
    let fileManager = FileManager.default
    let scriptURL = URL(fileURLWithPath: CommandLine.arguments[0])
    let scriptDir = scriptURL.deletingLastPathComponent().path
    let defaultIcnsPath: String
    if fileManager.fileExists(atPath: (scriptDir as NSString).appendingPathComponent("generate-icon.swift")) {
        defaultIcnsPath = ((scriptDir as NSString).deletingLastPathComponent as NSString).appendingPathComponent("Resources/AppIcon.icns")
    } else if fileManager.fileExists(atPath: "apps/macos/Scripts/generate-icon.swift") {
        defaultIcnsPath = "apps/macos/Resources/AppIcon.icns"
    } else {
        defaultIcnsPath = (scriptDir as NSString).appendingPathComponent("AppIcon.icns")
    }

    // Optional mode: --web <icon512Path> <appleTouch180Path>
    if CommandLine.arguments.count >= 4 && CommandLine.arguments[1] == "--web" {
        let icon512 = renderExactPng(pixels: 512, fullBleed: false, edgeToEdgeSquircle: true)
        let touch180 = renderExactPng(pixels: 180, fullBleed: true, edgeToEdgeSquircle: false)
        try icon512.write(to: URL(fileURLWithPath: CommandLine.arguments[2]))
        try touch180.write(to: URL(fileURLWithPath: CommandLine.arguments[3]))
        print("[+] Generated web icon PNGs")
        return
    }

    let targetIcnsPath = CommandLine.arguments.count > 1 ? CommandLine.arguments[1] : defaultIcnsPath

    let tempWorkDir = fileManager.temporaryDirectory
        .appendingPathComponent("glidedrop-icon-\(UUID().uuidString)", isDirectory: true)
    try fileManager.createDirectory(
        at: tempWorkDir,
        withIntermediateDirectories: true,
        attributes: [.posixPermissions: 0o700]
    )
    defer {
        try? fileManager.removeItem(at: tempWorkDir)
    }

    let iconsetDir = tempWorkDir.appendingPathComponent("AppIcon.iconset", isDirectory: true)
    try fileManager.createDirectory(
        at: iconsetDir,
        withIntermediateDirectories: true,
        attributes: [.posixPermissions: 0o700]
    )

    let iconSizes: [(name: String, pixels: Int, icnsType: String, maxColors: Int)] = [
        ("icon_16x16.png", 16, "icp4", 256),
        ("icon_16x16@2x.png", 32, "ic11", 256),
        ("icon_32x32.png", 32, "icp5", 256),
        ("icon_32x32@2x.png", 64, "ic12", 256),
        ("icon_128x128.png", 128, "ic07", 256),
        ("icon_128x128@2x.png", 256, "ic13", 256),
        ("icon_256x256.png", 256, "ic08", 256),
        ("icon_256x256@2x.png", 512, "ic14", 256),
        ("icon_512x512.png", 512, "ic09", 256),
        ("icon_512x512@2x.png", 1024, "ic10", 256)
    ]

    var pngByChunkType: [String: Data] = [:]
    var renderedByKey: [String: Data] = [:]
    for entry in iconSizes {
        let cacheKey = "\(entry.pixels)-\(entry.maxColors)"
        let pngData: Data
        if let cached = renderedByKey[cacheKey] {
            pngData = cached
        } else {
            pngData = renderExactPng(pixels: entry.pixels, maxColors: entry.maxColors)
            renderedByKey[cacheKey] = pngData
        }
        pngByChunkType[entry.icnsType] = pngData
        let destURL = iconsetDir.appendingPathComponent(entry.name)
        try pngData.write(to: destURL)
    }

    print("[+] Successfully generated all 10 canonical resolutions in \(iconsetDir.path)")

    let process = Process()
    process.executableURL = URL(fileURLWithPath: "/usr/bin/iconutil")
    process.arguments = ["-c", "icns", iconsetDir.path, "-o", targetIcnsPath]

    try process.run()
    process.waitUntilExit()

    if process.terminationStatus == 0 {
        try compactIcnsPngChunks(icnsPath: targetIcnsPath, pngByChunkType: pngByChunkType)
        print("[+] Successfully compiled ICNS to: \(targetIcnsPath)")
    } else {
        throw IconGenError.iconutilFailed(process.terminationStatus)
    }
}

private let _generateIconEntryPoint: Void = {
    do {
        try runGenerateIcon()
    } catch {
        fputs("[-] \(error.localizedDescription)\n", stderr)
        exit(1)
    }
}()
