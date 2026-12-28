import CoreImage
import UIKit

extension Paint {
    /// The facecam's name tag, in the look of its frame.
    static func tag(_ f: FacecamFrame, height: CGFloat, room: CGFloat) -> CIImage {
        let font = UIFont.systemFont(ofSize: height * 0.52, weight: .bold), pad = height * 0.55
        let text = f.tag.trimmingCharacters(in: .whitespaces) as NSString
        let want = ceil(text.size(withAttributes: [.font: font]).width), w = max(height, min(room, want + 2 * pad)).rounded()
        return image(CGSize(width: w, height: height)) { c in
            let line = max(1.5, height * 0.06), r = CGRect(x: line / 2, y: line / 2, width: w - line, height: height - line)
            let path = UIBezierPath(roundedRect: r, cornerRadius: r.height / 2)
            path.lineWidth = line
            let ink = UIColor.white
            var fill = UIColor(white: 0, alpha: 0.67), edge: UIColor?
            if f.style == .f7 { fill = argb(0xFFB3122E); edge = .white }   // the Dhaka border's red
            else if f.style.drawn { fill = argb(0xFF0D1018); edge = argb(0xFF000000 | (f.color ?? 0xFFFFFF)) }
            fill.setFill(); path.fill()
            if let edge { edge.setStroke(); path.stroke() }
            let p = NSMutableParagraphStyle(); p.alignment = .center; p.lineBreakMode = .byTruncatingTail
            text.draw(in: CGRect(x: pad / 2, y: (height - font.lineHeight) / 2, width: w - pad, height: font.lineHeight), withAttributes: [.font: font, .foregroundColor: ink, .paragraphStyle: p])
        }
    }
}
