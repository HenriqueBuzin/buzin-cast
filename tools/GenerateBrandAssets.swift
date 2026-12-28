#!/usr/bin/env swift
// Canonical Buzin Cast artwork renderer (macOS, public CoreGraphics/CoreText).
// Run from any directory: swift tools/GenerateBrandAssets.swift
// Optional --output-root <directory> renders an isolated copy for verification.
// No network, UI screenshots, corporate signatures, listing copy, or third-party
// graphics are involved. Every resolution is drawn directly, not stretched.
import Foundation
import CoreGraphics
import CoreText
import ImageIO

private let colorSpace = CGColorSpace(name: CGColorSpace.sRGB)!
private func rgb(_ hex: UInt32) -> CGColor {
    CGColor(colorSpace: colorSpace, components: [
        CGFloat((hex >> 16) & 255) / 255, CGFloat((hex >> 8) & 255) / 255,
        CGFloat(hex & 255) / 255, 1
    ])!
}
private let orange = rgb(0xFC4914)
private let graphite = rgb(0x1A1A1A)
private let white = rgb(0xF2F2F2)

// The two exact 100 × 100 paths used by buzin_mark.xml, BrandMark.java,
// and the animated startup reveal. The product B remains recognizable.
private func tilePath() -> CGPath {
    let p = CGMutablePath()
    p.move(to: CGPoint(x: 25, y: 0)); p.addLine(to: CGPoint(x: 75, y: 0))
    p.addQuadCurve(to: CGPoint(x: 100, y: 25), control: CGPoint(x: 100, y: 0))
    p.addLine(to: CGPoint(x: 100, y: 75))
    p.addQuadCurve(to: CGPoint(x: 75, y: 100), control: CGPoint(x: 100, y: 100))
    p.addLine(to: CGPoint(x: 25, y: 100))
    p.addQuadCurve(to: CGPoint(x: 0, y: 75), control: CGPoint(x: 0, y: 100))
    p.addLine(to: CGPoint(x: 0, y: 25))
    p.addQuadCurve(to: CGPoint(x: 25, y: 0), control: .zero); p.closeSubpath()
    return p
}
private func letterPath() -> CGPath {
    let p = CGMutablePath()
    p.move(to: CGPoint(x: 29, y: 18)); p.addLine(to: CGPoint(x: 54, y: 18))
    p.addCurve(to: CGPoint(x: 67, y: 50), control1: CGPoint(x: 79, y: 18), control2: CGPoint(x: 83, y: 43))
    p.addCurve(to: CGPoint(x: 54, y: 84), control1: CGPoint(x: 88, y: 59), control2: CGPoint(x: 77, y: 84))
    p.addLine(to: CGPoint(x: 29, y: 84)); p.closeSubpath()
    p.move(to: CGPoint(x: 43, y: 31)); p.addLine(to: CGPoint(x: 53, y: 31))
    p.addCurve(to: CGPoint(x: 53, y: 44), control1: CGPoint(x: 66, y: 31), control2: CGPoint(x: 66, y: 44))
    p.addLine(to: CGPoint(x: 43, y: 44)); p.closeSubpath()
    p.move(to: CGPoint(x: 43, y: 57)); p.addLine(to: CGPoint(x: 55, y: 57))
    p.addCurve(to: CGPoint(x: 55, y: 71), control1: CGPoint(x: 69, y: 57), control2: CGPoint(x: 69, y: 71))
    p.addLine(to: CGPoint(x: 43, y: 71)); p.closeSubpath()
    return p
}

// Keep the detailed external transmission symbol distinct from the simple B
// used by the in-app vector. These are the two rounded quarter circles from
// the original store artwork, fitted inside the current 100 × 100 tile.
private func signalPath() -> CGPath {
    let p = CGMutablePath(), k: CGFloat = 0.5522847498307936
    for (cx, cy, r): (CGFloat, CGFloat, CGFloat) in [(83, 25, 7), (91, 25, 15)] {
        p.move(to: CGPoint(x: cx, y: cy-r))
        p.addCurve(to: CGPoint(x: cx+r, y: cy),
                   control1: CGPoint(x: cx+k*r, y: cy-r),
                   control2: CGPoint(x: cx+r, y: cy-k*r))
    }
    return p
}

private func simpleMark(_ c: CGContext) {
    c.setFillColor(orange); c.addPath(tilePath()); c.fillPath()
    c.setFillColor(graphite); c.addPath(letterPath()); c.drawPath(using: .eoFill)
}

private func mark(_ c: CGContext, x: CGFloat, y: CGFloat, size: CGFloat) {
    c.saveGState(); c.translateBy(x: x, y: y); c.scaleBy(x: size / 100, y: size / 100)
    simpleMark(c)
    c.saveGState(); c.translateBy(x: 6, y: 4); c.scaleBy(x: 0.85, y: 0.85)
    c.setStrokeColor(graphite); c.setLineWidth(3.4); c.setLineCap(.round)
    c.addPath(signalPath()); c.strokePath(); c.restoreGState()
    c.restoreGState()
}

// Shape the wordmark with the macOS system font, then render its actual ink
// bounds as vector paths. This avoids baseline/side-bearing drift between sizes.
private func outlinedWord(_ value: String, fontName: String, tracking: CGFloat = 0) -> CGPath {
    let font = CTFontCreateWithName(fontName as CFString, 100, nil)
    let path = CGMutablePath()
    let attrs: [NSAttributedString.Key: Any] = [
        NSAttributedString.Key(kCTFontAttributeName as String): font,
        NSAttributedString.Key(kCTKernAttributeName as String): tracking
    ]
    let line = CTLineCreateWithAttributedString(NSAttributedString(string: value, attributes: attrs))
    for run in CTLineGetGlyphRuns(line) as! [CTRun] {
        let runFont = (CTRunGetAttributes(run) as NSDictionary)[kCTFontAttributeName] as! CTFont
        let count = CTRunGetGlyphCount(run)
        var glyphs = [CGGlyph](repeating: 0, count: count)
        var positions = [CGPoint](repeating: .zero, count: count)
        CTRunGetGlyphs(run, CFRange(location: 0, length: count), &glyphs)
        CTRunGetPositions(run, CFRange(location: 0, length: count), &positions)
        for i in 0..<count {
            if let shape = CTFontCreatePathForGlyph(runFont, glyphs[i], nil) {
                path.addPath(shape, transform: CGAffineTransform(translationX: positions[i].x, y: positions[i].y))
            }
        }
    }
    precondition(!path.isEmpty, "Could not outline \(value)")
    return path
}
private let buzin = outlinedWord("BUZIN", fontName: "HelveticaNeue-Bold")
private let cast = outlinedWord("Cast", fontName: "HelveticaNeue-Bold", tracking: 1)

private func wordWidth(_ path: CGPath, height: CGFloat) -> CGFloat {
    let box = path.boundingBoxOfPath
    return height * box.width / box.height
}
private func word(_ c: CGContext, _ path: CGPath, x: CGFloat, y: CGFloat, height: CGFloat, ink: CGColor) {
    let box = path.boundingBoxOfPath, scale = height / box.height
    c.saveGState()
    c.translateBy(x: x - box.minX * scale, y: y + box.maxY * scale)
    c.scaleBy(x: scale, y: -scale)
    c.setFillColor(ink); c.addPath(path); c.fillPath(); c.restoreGState()
}

private func background(_ c: CGContext, width: CGFloat, height: CGFloat, radii: [CGFloat]) {
    // The full-bleed background uses the same solid graphite as the B glyph,
    // with centered concentric orbits from the original external art.
    // No company Z pattern is applied.
    // All four edges remain opaque; the launcher controls the outer icon shape.
    c.setFillColor(graphite); c.fill(CGRect(x: 0, y: 0, width: width, height: height))
    c.saveGState(); c.setStrokeColor(orange.copy(alpha: 0.28)!)
    c.setLineWidth(max(0.65, width / 512))
    let center = CGPoint(x: width / 2, y: height / 2)
    for scale in radii {
        let radius = width * scale
        c.strokeEllipse(in: CGRect(x: center.x-radius, y: center.y-radius,
                                  width: 2*radius, height: 2*radius))
    }
    c.restoreGState()
}
private enum Art { case square, wide, background }
private func draw(_ c: CGContext, width: CGFloat, height: CGFloat, art: Art) {
    // Drop the mostly obscured inner orbit on square icons; keep all three
    // on the wide banner and standalone background.
    background(c, width: width, height: height, radii: art == .square ? [0.38, 0.50] : [0.27, 0.38, 0.50])
    switch art {
    case .background:
        // Amazon's background is intentionally free of logos and text.
        break
    case .square:
        // A large B above the wordmark remains understandable even at 114px.
        let s = width / 512, tile = 272*s, wordGap = 13*s
        let buzinHeight = 52*s, castHeight = 33*s
        let firstWidth = wordWidth(buzin, height: buzinHeight)
        let secondWidth = wordWidth(cast, height: castHeight)
        let textWidth = firstWidth + wordGap + secondWidth
        let gap = 29*s, groupHeight = tile + gap + buzinHeight
        let top = (height - groupHeight) / 2
        mark(c, x: (width - tile)/2, y: top, size: tile)
        let x = (width - textWidth)/2, y = top + tile + gap
        word(c, buzin, x: x, y: y, height: buzinHeight, ink: white)
        word(c, cast, x: x + firstWidth + wordGap, y: y + (buzinHeight - castHeight), height: castHeight, ink: orange)
    case .wide:
        // Keep the established horizontal B + Buzin/CAST brand signature.
        // Fit both the Fire TV 16:9 banner and 1024×500 feature graphic.
        let s = min(width / 1280, height / 720)
        let tile = 320*s, gap = 65*s
        let buzinHeight = 148*s, castHeight = 72*s, textGap = 28*s
        let textWidth = max(wordWidth(buzin, height: buzinHeight), wordWidth(cast, height: castHeight))
        let groupWidth = tile + gap + textWidth
        let x = (width - groupWidth)/2, y = (height - tile)/2
        mark(c, x: x, y: y, size: tile)
        let textX = x + tile + gap, textY = (height - (buzinHeight + textGap + castHeight))/2
        word(c, buzin, x: textX, y: textY, height: buzinHeight, ink: white)
        word(c, cast, x: textX, y: textY + buzinHeight + textGap, height: castHeight, ink: orange)
    }
}

private func png(width: Int, height: Int, art: Art) -> Data {
    // `.noneSkipLast` guarantees an opaque RGB image (no transparent corners).
    let c = CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0,
                      space: colorSpace, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
    c.setAllowsAntialiasing(true); c.setShouldAntialias(true)
    c.translateBy(x: 0, y: CGFloat(height)); c.scaleBy(x: 1, y: -1)
    draw(c, width: CGFloat(width), height: CGFloat(height), art: art)
    let data = NSMutableData()
    let dest = CGImageDestinationCreateWithData(data, "public.png" as CFString, 1, nil)!
    let image = c.makeImage()!
    CGImageDestinationAddImage(dest, image, nil)
    precondition(CGImageDestinationFinalize(dest), "PNG encoding failed")
    return data as Data
}

// Vega's in-app symbol is a transparent raster of the same simple paths as
// Android's vector; external launcher art above deliberately includes waves.
private func simpleMarkPng() -> Data {
    let size = 256
    let c = CGContext(data: nil, width: size, height: size, bitsPerComponent: 8, bytesPerRow: 0,
                      space: colorSpace, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
    c.clear(CGRect(x: 0, y: 0, width: size, height: size))
    c.setAllowsAntialiasing(true); c.setShouldAntialias(true)
    c.translateBy(x: 0, y: CGFloat(size)); c.scaleBy(x: CGFloat(size) / 100, y: -CGFloat(size) / 100)
    simpleMark(c)
    let data = NSMutableData()
    let dest = CGImageDestinationCreateWithData(data, "public.png" as CFString, 1, nil)!
    CGImageDestinationAddImage(dest, c.makeImage()!, nil)
    precondition(CGImageDestinationFinalize(dest), "PNG encoding failed")
    return data as Data
}

private let repo = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
private let args = Array(CommandLine.arguments.dropFirst())
guard args.isEmpty || (args.count == 2 && args[0] == "--output-root") else {
    FileHandle.standardError.write(Data("Usage: swift tools/GenerateBrandAssets.swift [--output-root DIRECTORY]\n".utf8)); exit(2)
}
private let destination = args.isEmpty ? repo : URL(fileURLWithPath: args[1], isDirectory: true)
private let res = "app/src/main/res"
private let amazon = "store/amazon/images"
private let fastlane = "fastlane/metadata/android/en-US/images"

private func deliver(_ bytes: Data, to paths: [String]) throws {
    for path in paths {
        let url = destination.appendingPathComponent(path)
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try bytes.write(to: url, options: .atomic)
        print(path)
    }
}

// Identical-size aliases share the exact same PNG bytes, not only the same art.
for (density, size) in [("mdpi",128),("hdpi",192),("xhdpi",256),("xxhdpi",384),("xxxhdpi",512)] {
    var files = ["\(res)/mipmap-\(density)/buzin_launcher.png", "\(res)/mipmap-television-\(density)/buzin_launcher.png"]
    if size == 512 {
        files += ["\(res)/drawable-nodpi/buzin_fire_icon.png", "\(amazon)/icon-512.png", "\(fastlane)/icon.png", "vega/assets/image/buzin_launcher.png"]
    }
    try deliver(png(width: size, height: size, art: .square), to: files)
}
try deliver(png(width: 1024, height: 1024, art: .square), to: ["\(res)/drawable-nodpi/buzin_icon.png"])
try deliver(png(width: 114, height: 114, art: .square), to: ["\(amazon)/icon-114.png"])
try deliver(png(width: 1280, height: 720, art: .wide), to: ["\(res)/drawable-nodpi/buzin_banner.png", "\(amazon)/fire-tv-icon-1280x720.png", "vega/src/assets/buzin_banner.png"])
try deliver(png(width: 320, height: 180, art: .wide), to: ["\(res)/drawable-xhdpi/buzin_tv_banner.png"])
try deliver(png(width: 1024, height: 500, art: .wide), to: ["\(fastlane)/featureGraphic.png"])
try deliver(png(width: 1920, height: 1080, art: .background), to: ["\(amazon)/fire-tv-background-1920x1080.png"])
try deliver(simpleMarkPng(), to: ["vega/src/assets/buzin_mark.png"])
