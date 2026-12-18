import SwiftUI
import TavliEngine

/// Only the gesture UI test needs a single Canvas-sized element with a CSV value.
struct BoardVoiceOverTestSignature: ViewModifier {
    let session: GameSession

    @ViewBuilder func body(content: Content) -> some View {
        if ProcessInfo.processInfo.arguments.contains("-uiTestGame") {
            content.accessibilityElement()
                .accessibilityIdentifier("board")
                .accessibilityValue((0...25).map { String(session.game.board.points[$0].count) }
                    .joined(separator: ","))
        } else {
            content
        }
    }
}

struct BoardVoiceOverView: View {
    @ObservedObject var session: GameSession
    let interactive: Bool
    let player: TavliEngine.Color
    let stacks: [[TavliEngine.Color]]

    @State private var cursor = 0
    @AccessibilityFocusState(for: .voiceOver) private var focus: BoardVoiceOverAction?
    @Environment(\.locale) private var locale

    private var variant: any GameVariant { session.game.variant }
    private var choices: [BoardVoiceOverAction] {
        BoardVoiceOverAction.choices(in: session, interactive: interactive)
    }

    var body: some View {
        let slots = BoardVoiceOverAction.inspectionSlots(player: player, variant: variant)
        VStack {
            ForEach(choices, id: \.self) { action in
                Button {
                    action.perform(in: session, interactive: interactive)
                    focus = choices.first
                } label: {
                    Text(verbatim: label(action))
                }
                .accessibilityFocused($focus, equals: action)
            }
            Text(verbatim: word(.inspect))
                .accessibilityValue(Text(verbatim: describe(slots[cursor % slots.count])))
                .accessibilityAdjustableAction { direction in
                    switch direction {
                    case .increment: cursor = (cursor + 1) % slots.count
                    case .decrement: cursor = (cursor + slots.count - 1) % slots.count
                    @unknown default: break
                    }
                }
        }
        .accessibilityElement(children: .contain)
    }

    private func label(_ action: BoardVoiceOverAction) -> String {
        switch action {
        case .source(let point):
            return word(.select) + ", " + describe(BoardLayout.displaySlot(forSource: point, variant: variant))
        case .destination(_, let to):
            return word((1...24).contains(to) ? .move : .bearOff) + ", " + describe(to)
        case .route(_, let to, let via):
            return word(.via) + " " + describe(via) + ", " + word(.move) + " " + place(to)
        case .cancel:
            return word(.cancel)
        }
    }

    private func place(_ slot: Int) -> String {
        if BoardLayout.isBarSlot(slot) {
            return word(slot == BoardLayout.barSlot(for: player) ? .myBar : .theirBar)
        }
        if !(1...24).contains(slot) {
            return word(slot == variant.bearOffPoint(for: player, boardSize: 24) ? .myOff : .theirOff)
        }
        return word(.point) + " " + String(MoveNotation.number(ofPoint: slot, mover: player, variant: variant))
    }

    private func describe(_ slot: Int) -> String {
        let stack = stacks[slot]
        let name = place(slot)
        guard (1...24).contains(slot) else { return "\(name), \(stack.count)" }
        guard let top = stack.last else { return name + ", " + word(.empty) }
        let count = stack.filter { $0 == top }.count
        var result = "\(name), \(word(top == player ? .mine : .theirs)), \(count)"
        if count < stack.count {
            result += ", \(word(top == player ? .theirPinned : .myPinned)), \(stack.count - count)"
        }
        return result
    }

    private enum Word {
        case select, move, via, bearOff, cancel, inspect, point, empty
        case mine, theirs, myPinned, theirPinned, myBar, theirBar, myOff, theirOff
    }

    private func word(_ key: Word) -> String {
        let index = ["en", "de", "nl", "el", "fa"].firstIndex(of: locale.language.languageCode?.identifier ?? "en") ?? 0
        let translations: [String]
        switch key {
        case .select: translations = ["Select", "Auswählen", "Selecteren", "Επιλογή", "انتخاب"]
        case .move: translations = ["Move to", "Ziehen auf", "Verplaats naar", "Μετακίνηση σε", "حرکت به"]
        case .via: translations = ["Via", "Über", "Via", "Μέσω", "از مسیر"]
        case .bearOff: translations = ["Bear off", "Vom Brett", "Uitnemen", "Μάζεμα", "خارج کردن مهره"]
        case .cancel: translations = ["Cancel selection", "Auswahl aufheben", "Selectie annuleren", "Ακύρωση επιλογής", "لغو انتخاب"]
        case .inspect: translations = ["Inspect board", "Brett erkunden", "Bord verkennen", "Εξερεύνηση ταμπλό", "بررسی صفحه"]
        case .point: translations = ["Point", "Punkt", "Punt", "Θέση", "خانه"]
        case .empty: translations = ["Empty", "Leer", "Leeg", "Κενή", "خالی"]
        case .mine: translations = ["Your checkers", "Deine Steine", "Jouw stenen", "Δικά σου πούλια", "مهره‌های شما"]
        case .theirs: translations = ["Opponent’s checkers", "Gegnerische Steine", "Stenen van de tegenstander", "Πούλια αντιπάλου", "مهره‌های حریف"]
        case .myPinned: translations = ["Yours pinned", "Deine gefangenen Steine", "Jouw vastgezette stenen", "Πλακωμένα δικά σου", "مهره‌های گرفتار شما"]
        case .theirPinned: translations = ["Opponent pinned", "Gefangene gegnerische Steine", "Vastgezette stenen van de tegenstander", "Πλακωμένα του αντιπάλου", "مهره‌های گرفتار حریف"]
        case .myBar: translations = ["Your bar", "Deine Steine auf der Bar", "Jouw stenen op de bar", "Δικά σου στη μπάρα", "مهره‌های شما روی بار"]
        case .theirBar: translations = ["Opponent’s bar", "Gegnerische Steine auf der Bar", "Tegenstander op de bar", "Αντίπαλος στη μπάρα", "مهره‌های حریف روی بار"]
        case .myOff: translations = ["You have borne off", "Deine Steine vom Brett", "Door jou uitgenomen", "Δικά σου μαζεμένα", "مهره‌های خارج‌شدهٔ شما"]
        case .theirOff: translations = ["Opponent has borne off", "Gegnerische Steine vom Brett", "Door de tegenstander uitgenomen", "Μαζεμένα αντιπάλου", "مهره‌های خارج‌شدهٔ حریف"]
        }
        return translations[index]
    }
}
