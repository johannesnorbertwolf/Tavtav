/// Legal VoiceOver buttons, in path order. Keep engine indices for dispatch:
/// in Portes the same end index can mean a source bar or a destination tray.
public enum BoardVoiceOverAction: Hashable {
    case source(Int)
    case destination(from: Int, to: Int)
    case route(from: Int, to: Int, via: Int)
    case cancel

    @MainActor
    public static func choices(in session: GameSession, interactive: Bool) -> [Self] {
        guard interactive, !session.isShowingRemoteTurn, session.heldAttempt == nil,
              session.phase == .picking || session.phase == .moving else { return [] }
        func ordered(_ positions: Set<Int>) -> [Int] {
            let variant = session.game.variant
            func number(_ point: Int) -> Int {
                MoveNotation.number(ofPoint: point, mover: session.currentPlayer, variant: variant)
            }
            return positions.sorted { number($0) > number($1) }
        }
        if let choice = session.routeChoice {
            return ordered(choice.intermediatePoints).map {
                Self.route(from: choice.source, to: choice.destination, via: $0)
            } + [.cancel]
        }
        if let from = session.selectedPoint {
            return ordered(session.validTargets).map { Self.destination(from: from, to: $0) } + [.cancel]
        }
        return ordered(session.selectableSources).map(Self.source)
    }

    @MainActor
    public func perform(in session: GameSession, interactive: Bool) {
        guard Self.choices(in: session, interactive: interactive).contains(self) else { return }
        switch self {
        case .source(let point): session.selectPoint(point)
        case .destination(let from, let to): session.commitHalfMove(from: from, to: to)
        case .route(_, _, let via): session.chooseRoute(via: via)
        case .cancel:
            if session.routeChoice != nil { session.cancelRouteChoice() }
            else { session.selectPoint(-1) } // Same as tapping outside the board.
        }
    }

    /// Display slots from point 24 down to 1, then trays and applicable bars.
    public static func inspectionSlots(player: Color, variant: any GameVariant) -> [Int] {
        var slots = (1...24).map { variant.point(atPath: $0, for: player, boardSize: 24) }
        for side in [player, player.opponent] {
            slots.append(variant.bearOffPoint(for: side, boardSize: 24))
            if variant.id == GameVariants.portes.id {
                slots.append(BoardLayout.barSlot(for: side))
            }
        }
        return slots
    }
}
