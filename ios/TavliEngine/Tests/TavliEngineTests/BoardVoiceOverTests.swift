import XCTest
@testable import TavliEngine

@MainActor
final class BoardVoiceOverTests: XCTestCase {
    private typealias Action = BoardVoiceOverAction

    func testInspectionFollowsBothPathsAndOnlyPortesHasBars() {
        for variant in GameVariants.all {
            for player in Color.allCases {
                let slots = Action.inspectionSlots(player: player, variant: variant)
                XCTAssertEqual(slots.prefix(24).map {
                    MoveNotation.number(ofPoint: $0, mover: player, variant: variant)
                }, Array((1...24).reversed()))
                XCTAssertEqual(Set(slots), Set(0..<(variant.id == "portes" ? 28 : 26)))
            }
        }
    }

    func testLockedBoardAndRouteCancellation() {
        let session = GameSession(startingPlayer: .white, config: GameConfig(variant: GameVariants.portes),
                                  animationTimings: .off)
        PortesVariant.setPosition(on: session.game.board, white: [5: 1, 24: 14], black: [7: 1, 1: 14])
        session.setDice(2, 3)
        Action.source(5).perform(in: session, interactive: false)
        XCTAssertNil(session.selectedPoint)
        func play(_ action: Action) { action.perform(in: session, interactive: true) }
        play(.source(5))
        play(.destination(from: 5, to: 10))
        XCTAssertEqual(Action.choices(in: session, interactive: true), [
            .route(from: 5, to: 10, via: 7), .route(from: 5, to: 10, via: 8), .cancel
        ])
        play(.cancel)
        XCTAssertNil(session.selectedPoint)
        XCTAssertNil(session.routeChoice)
        XCTAssertEqual(session.game.board.points[5].count, 1)
    }
}
