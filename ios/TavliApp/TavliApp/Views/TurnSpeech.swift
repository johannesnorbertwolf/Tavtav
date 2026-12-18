import SwiftUI
import TavliEngine

/// Use the same mover-relative paths and hit/pin detection as move history.
/// Announce committed plies only, never the transient online drag or dice animation.
@MainActor
enum TurnSpeech {
    static func word(_ key: String) -> String {
        Bundle.main.localizedString(forKey: key, value: nil, table: "TurnSpeech")
    }

    static func announce(_ text: String) {
        guard UIAccessibility.isVoiceOverRunning, !text.isEmpty else { return }
        let queued = NSAttributedString(string: text, attributes: [.accessibilitySpeechQueueAnnouncement: true])
        UIAccessibility.post(notification: .announcement, argument: queued)
    }

    static func dice(_ numbers: [Int]) -> String {
        numbers.map { $0.formatted() }.joined(separator: ", ")
    }

    static func remaining(_ session: GameSession) -> String {
        let options = session.moveBuilder.remainingDiceOptions.filter { !$0.isEmpty }.map(dice)
        guard !options.isEmpty else { return "" }
        return word("Remaining dice") + " " + options.joined(separator: " " + word("or") + " ")
    }

    static func move(_ notation: MoveNotation) -> String {
        func place(_ p: MoveNotation.Place) -> String {
            switch p {
            case .bar: return word("Bar")
            case .off: return word("Off the board")
            case .point(let n): return n.formatted()
            }
        }
        if notation.noMove { return word("No legal move") }
        return notation.segments.map { segment in
            var parts = [place(segment.from)]
            for stop in segment.stops {
                parts.append(word("to") + " " + place(stop.place))
                switch stop.mark {
                case .hit: parts.append(word("Hit"))
                case .pin: parts.append(word("Pinned"))
                case nil: break
                }
            }
            if segment.count > 1 { parts.append(word("Repeat count") + " " + segment.count.formatted()) }
            return parts.joined(separator: ", ")
        }.joined(separator: ". ")
    }

    static func committed(_ session: GameSession, after oldCount: Int, naming: WinnerNaming) {
        guard UIAccessibility.isVoiceOverRunning, session.history.count > oldCount,
              let ply = session.history.last else { return }
        let mover = session.history.count.isMultiple(of: 2) ? session.startingPlayer.opponent : session.startingPlayer
        var phrases: [String] = []
        if mover != naming.localColor || ply.halfMoves.isEmpty {
            let last = MoveNotation.game(session.history, startingPlayer: session.startingPlayer,
                                         config: session.game.board.config, handicap: session.record.handicap).last
            if let last {
                phrases += [naming.name(mover), word("Dice") + " " + dice([ply.die1, ply.die2]), move(last)]
            }
        }
        if case .gameOver = session.phase {
            // The result is presented by the game-over card.
        } else {
            let name = ChromeTheme.displayName(mover.opponent)
            phrases.append(String(localized: "\(name)'s turn"))
        }
        announce(phrases.joined(separator: ". "))
    }
}
