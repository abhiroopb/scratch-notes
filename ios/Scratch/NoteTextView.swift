import ScratchKit
import SwiftUI
import UIKit

/// The note editor: a UITextView, so the checklist shorthand can set the cursor exactly. Finished items are struck
/// through, and tapping a box ticks it.
struct NoteTextView: UIViewRepresentable {
    @Binding var text: String
    var placeholder: String
    var focusOnAppear = false
    /// Set by the toolbar's checklist button; the view adds or removes a box on the cursor's line and clears it.
    @Binding var toggleMarker: Bool

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeUIView(context: Context) -> UITextView {
        let v = UITextView()
        v.delegate = context.coordinator
        v.backgroundColor = .clear
        v.font = UIFont.preferredFont(forTextStyle: .body)
        v.adjustsFontForContentSizeCategory = true
        v.textContainerInset = UIEdgeInsets(top: 8, left: 0, bottom: 24, right: 0)
        v.textContainer.lineFragmentPadding = 0
        v.keyboardDismissMode = .interactive
        v.alwaysBounceVertical = true
        v.accessibilityIdentifier = "noteText"
        let tap = UITapGestureRecognizer(target: context.coordinator, action: #selector(Coordinator.tapped(_:)))
        tap.delegate = context.coordinator
        v.addGestureRecognizer(tap)
        let label = UILabel()
        label.text = placeholder
        label.textColor = .placeholderText
        label.font = v.font
        label.translatesAutoresizingMaskIntoConstraints = false
        v.addSubview(label)
        NSLayoutConstraint.activate([
            label.topAnchor.constraint(equalTo: v.topAnchor, constant: 8),
            label.leadingAnchor.constraint(equalTo: v.leadingAnchor),
        ])
        context.coordinator.placeholderLabel = label
        context.coordinator.render(v, text, cursor: nil)
        if focusOnAppear { DispatchQueue.main.async { v.becomeFirstResponder() } }
        return v
    }

    func updateUIView(_ v: UITextView, context: Context) {
        context.coordinator.parent = self
        if v.text != text { context.coordinator.render(v, text, cursor: nil) }
        if toggleMarker {
            DispatchQueue.main.async {
                toggleMarker = false
                let e = Checklist.toggleLineMarker(v.text, cursor: v.selectedRange.location)
                context.coordinator.commit(v, e.text, cursor: e.cursor)
            }
        }
    }

    @MainActor final class Coordinator: NSObject, UITextViewDelegate, UIGestureRecognizerDelegate {
        var parent: NoteTextView
        weak var placeholderLabel: UILabel?

        init(_ parent: NoteTextView) { self.parent = parent }

        /// Draws the text with finished items struck through, keeping the cursor where it was or putting it at
        /// `cursor`.
        func render(_ v: UITextView, _ text: String, cursor: Int?) {
            let keep = cursor ?? v.selectedRange.location
            let font = v.font ?? UIFont.preferredFont(forTextStyle: .body)
            let a = NSMutableAttributedString(string: text, attributes: [.font: font, .foregroundColor: UIColor.label])
            for r in Checklist.doneLines(text) {
                a.addAttributes([.strikethroughStyle: NSUnderlineStyle.single.rawValue,
                                 .foregroundColor: UIColor.secondaryLabel], range: r)
            }
            v.attributedText = a
            v.typingAttributes = [.font: font, .foregroundColor: UIColor.label]
            v.selectedRange = NSRange(location: min(keep, (text as NSString).length), length: 0)
            placeholderLabel?.isHidden = !text.isEmpty
        }

        func commit(_ v: UITextView, _ text: String, cursor: Int) {
            render(v, text, cursor: cursor)
            parent.text = text
        }

        func textView(_ v: UITextView, shouldChangeTextIn range: NSRange, replacementText r: String) -> Bool {
            guard let e = Checklist.edit(v.text, range: range, replacement: r) else { return true }
            commit(v, e.text, cursor: e.cursor)
            return false
        }

        func textViewDidChange(_ v: UITextView) {
            let text = v.text ?? ""
            placeholderLabel?.isHidden = !text.isEmpty
            // Restyle when a finished line may have changed, without moving the cursor.
            if text.contains(Checklist.done) || parent.text.contains(Checklist.done) {
                let cursor = v.selectedRange.location
                if v.markedTextRange == nil { render(v, text, cursor: cursor) }
            }
            parent.text = text
        }

        @objc func tapped(_ g: UITapGestureRecognizer) {
            guard let v = g.view as? UITextView else { return }
            let point = g.location(in: v)
            let p = CGPoint(x: point.x - v.textContainerInset.left, y: point.y - v.textContainerInset.top)
            let index = v.layoutManager.characterIndex(for: p, in: v.textContainer, fractionOfDistanceBetweenInsertionPoints: nil)
            // Only a tap on the box itself, not the words after it.
            guard let toggled = Checklist.toggle(v.text, at: index) else { return }
            let glyph = v.layoutManager.glyphRange(forCharacterRange: NSRange(location: index, length: 1), actualCharacterRange: nil)
            let box = v.layoutManager.boundingRect(forGlyphRange: glyph, in: v.textContainer).insetBy(dx: -8, dy: -4)
            guard box.contains(p) else { return }
            UIImpactFeedbackGenerator(style: .light).impactOccurred()
            commit(v, toggled, cursor: v.selectedRange.location)
        }

        func gestureRecognizer(_ g: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith other: UIGestureRecognizer) -> Bool {
            true
        }
    }
}
