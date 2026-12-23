import UIKit

enum ShareStyle: String, CaseIterable, Identifiable, Sendable {
    case paper, night, vertical
    var id: String { rawValue }
    var titleKey: String { "image.\(rawValue)" }
    fileprivate var background: UIColor {
        switch self {
        case .paper: return UIColor(red: 0.969, green: 0.945, blue: 0.890, alpha: 1)
        case .night: return UIColor(red: 0.090, green: 0.129, blue: 0.114, alpha: 1)
        case .vertical: return UIColor(red: 0.984, green: 0.969, blue: 0.925, alpha: 1)
        }
    }
    fileprivate var text: UIColor {
        self == .night ? UIColor(red: 0.945, green: 0.937, blue: 0.902, alpha: 1) : UIColor(red: 0.169, green: 0.165, blue: 0.149, alpha: 1)
    }
    fileprivate var accent: UIColor {
        switch self {
        case .paper: return UIColor(red: 0.541, green: 0.294, blue: 0.176, alpha: 1)
        case .night: return UIColor(red: 0.663, green: 0.804, blue: 0.722, alpha: 1)
        case .vertical: return UIColor(red: 0.635, green: 0.231, blue: 0.165, alpha: 1)
        }
    }
}

struct SharePassage: Identifiable, Sendable {
    let verses: [Verse]
    let version: TextVersion
    let reference: String
    let versionTitle: String
    var id: String { "\(version.id)/\(verses.map(\.id).joined(separator: ","))" }
    /// Vertical columns suit Chinese only; Arabic, Latin and English keep horizontal lines.
    var allowsVertical: Bool { !["kjv", "vulgate", "quran_ar"].contains(version.id) }
}

/// Draws the complete passage or nothing: scripture is never shortened to fit a picture.
enum ShareImage {
    private static let width: CGFloat = 1080
    private static let margin: CGFloat = 96
    private static let maximum: CGFloat = 4000
    private static let columnRows = 20

    private static func font(_ size: CGFloat) -> UIFont {
        let base = UIFont.systemFont(ofSize: size)
        return base.fontDescriptor.withDesign(.serif).map { UIFont(descriptor: $0, size: size) } ?? base
    }
    private static func string(_ text: String, size: CGFloat, color: UIColor, spacing: CGFloat, rtl: Bool = false) -> NSAttributedString {
        let paragraph = NSMutableParagraphStyle()
        paragraph.lineHeightMultiple = spacing
        paragraph.baseWritingDirection = rtl ? .rightToLeft : .natural
        paragraph.alignment = rtl ? .right : .natural
        return NSAttributedString(string: text, attributes: [.font: font(size), .foregroundColor: color, .paragraphStyle: paragraph])
    }
    private static func height(_ text: NSAttributedString, width: CGFloat) -> CGFloat {
        ceil(text.boundingRect(with: CGSize(width: width, height: .greatestFiniteMagnitude), options: [.usesLineFragmentOrigin, .usesFontLeading], context: nil).height)
    }
    private static func image(_ size: CGSize, draw: (CGContext) -> Void) -> UIImage {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        return UIGraphicsImageRenderer(size: size, format: format).image { draw($0.cgContext) }
    }

    /// Nil when the passage is too long for one readable picture.
    static func render(_ passage: SharePassage, style: ShareStyle) -> UIImage? {
        guard !passage.verses.isEmpty else { return nil }
        return style == .vertical && passage.allowsVertical ? vertical(passage, style) : horizontal(passage, style)
    }

    private static func horizontal(_ passage: SharePassage, _ style: ShareStyle) -> UIImage? {
        let verses = passage.verses.sorted { $0.key.verse < $1.key.verse }
        let text = verses.count == 1 ? verses[0].text : verses.map { "\($0.key.verse)  \($0.text)" }.joined(separator: "\n")
        let inner = width - 2 * margin
        let footer = [string(passage.reference, size: 44, color: style.accent, spacing: 1.1),
                      string(passage.versionTitle, size: 32, color: style.text, spacing: 1.1),
                      string(passage.version.credit, size: 24, color: style.text.withAlphaComponent(0.67), spacing: 1.1)]
        let footerHeight = footer.map { height($0, width: inner) }.reduce(48, +)
        for size: CGFloat in [64, 56, 48, 42, 36] {
            let content = string(text, size: size, color: style.text, spacing: 1.35, rtl: passage.version.isRTL)
            let contentHeight = height(content, width: inner)
            let total = max(width, contentHeight + footerHeight + 3 * margin)
            if total > (size > 36 ? width * 1.5 : maximum) { continue }
            return image(CGSize(width: width, height: total)) { context in
                context.setFillColor(style.background.cgColor)
                context.fill(CGRect(x: 0, y: 0, width: width, height: total))
                let top = margin + (total - 3 * margin - footerHeight - contentHeight) / 2
                content.draw(with: CGRect(x: margin, y: top, width: inner, height: contentHeight), options: [.usesLineFragmentOrigin, .usesFontLeading], context: nil)
                var y = total - margin - footerHeight
                context.setFillColor(style.accent.cgColor)
                context.fill(CGRect(x: margin, y: y, width: 96, height: 6))
                y += 48
                for part in footer {
                    let partHeight = height(part, width: inner)
                    part.draw(with: CGRect(x: margin, y: y, width: inner, height: partHeight), options: [.usesLineFragmentOrigin, .usesFontLeading], context: nil)
                    y += partHeight
                }
            }
        }
        return nil
    }

    private static let verticalForms: [Character: Character] = ["（": "︵", "）": "︶", "「": "﹁", "」": "﹂", "『": "﹃", "』": "﹄", "“": "﹁", "”": "﹂",
        "‘": "﹃", "’": "﹄", "《": "︽", "》": "︾", "〈": "︿", "〉": "﹀", "─": "︱", "—": "︱", "…": "︙", "：": "︰"]
    /// Closing marks stay with the column before them.
    private static let noColumnStart = Set("，。、；：！？）」』”’》〉")

    static func columns(_ text: String, rows: Int) -> [String] {
        text.split(separator: "\n").flatMap { line -> [String] in
            var result = [""]
            for character in line where !character.isWhitespace {
                if result[result.count - 1].count >= rows && !noColumnStart.contains(character) { result.append("") }
                result[result.count - 1].append(character)
            }
            return result.filter { !$0.isEmpty }
        }
    }

    private static func vertical(_ passage: SharePassage, _ style: ShareStyle) -> UIImage? {
        let text = passage.verses.sorted { $0.key.verse < $1.key.verse }.map(\.text).joined(separator: "\n")
        let size: CGFloat = 56, step: CGFloat = 68, gap: CGFloat = 104
        let longest = text.split(separator: "\n").map(\.count).max() ?? 0
        let rows = longest <= columnRows / 2 ? columnRows / 2 : columnRows
        let lines = columns(text, rows: rows)
        let total = max(width, CGFloat(lines.count) * gap + 2 * margin)
        guard total <= maximum else { return nil }
        let inner = total - 2 * margin
        let title = string(passage.reference, size: 40, color: style.accent, spacing: 1.1)
        let credit = string(passage.versionTitle + "\n" + passage.version.credit, size: 24, color: style.text.withAlphaComponent(0.67), spacing: 1.1)
        let titleHeight = height(title, width: inner), creditHeight = height(credit, width: inner)
        let content = CGFloat(max(lines.map(\.count).max() ?? rows, rows)) * step
        let totalHeight = content + 3 * margin + titleHeight + creditHeight
        return image(CGSize(width: total, height: totalHeight)) { context in
            context.setFillColor(style.background.cgColor)
            context.fill(CGRect(x: 0, y: 0, width: total, height: totalHeight))
            context.setStrokeColor(style.accent.cgColor)
            context.setLineWidth(3)
            context.stroke(CGRect(x: 40, y: 40, width: total - 80, height: totalHeight - 80))
            var x = total / 2 + CGFloat(lines.count - 1) * gap / 2
            for line in lines {
                for (row, character) in line.enumerated() {
                    let glyph = NSAttributedString(string: String(verticalForms[character] ?? character), attributes: [.font: font(size), .foregroundColor: style.text])
                    let bounds = glyph.size()
                    // Commas and stops sit at the upper right of their cell in vertical text.
                    let mark = "，。、".contains(character)
                    var point = CGPoint(x: x - bounds.width / 2, y: margin + CGFloat(row) * step)
                    if mark {
                        point.x += size * 0.55
                        point.y -= size * 0.5
                    }
                    glyph.draw(at: point)
                }
                x -= gap
            }
            title.draw(with: CGRect(x: margin, y: margin * 2 + content, width: inner, height: titleHeight), options: [.usesLineFragmentOrigin, .usesFontLeading], context: nil)
            credit.draw(with: CGRect(x: margin, y: margin * 2 + content + titleHeight, width: inner, height: creditHeight), options: [.usesLineFragmentOrigin, .usesFontLeading], context: nil)
        }
    }
}
