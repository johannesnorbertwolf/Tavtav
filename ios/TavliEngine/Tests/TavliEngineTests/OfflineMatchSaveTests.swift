import XCTest
@testable import TavliEngine

@MainActor
final class OfflineMatchSaveTests: XCTestCase {
    func testGameTwoWithPendingRollThroughBothSavePaths() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let store = SaveStore(directory: directory)
        let score = MatchState.bestOfThree(baseStartingPlayer: .white, gameWinners: [.white], loserStarts: true)
        let game = GameSession(startingPlayer: score.currentStartingPlayer, animationTimings: .off)
        game.setDice(3, 5)
        let save = game.snapshot(name: "Game two", fullTavli: nil, offlineMatch: score)
        try store.writeAutosave(save)
        let file = try store.writeManual(save)
        for restored in [try XCTUnwrap(store.loadAutosave()), try store.load(filename: file)] {
            XCTAssertEqual(restored.offlineMatch, score)
            XCTAssertEqual(restored.offlineMatch?.currentGameNumber, 2)
            XCTAssertFalse(restored.betweenMatchGames)
            let resumed = GameSession.resume(from: restored, animationTimings: .off)
            resumed.start()
            XCTAssertEqual(resumed.startingPlayer, .black)
            XCTAssertEqual(resumed.pendingRoll, save.pendingRoll)
            XCTAssertEqual(resumed.phase, .picking)
        }
    }

    func testInterruptedTransitionNeverScoresAgain() throws {
        let game = GameSession(startingPlayer: .white, animationTimings: .off)
        game.surrender(as: .black)
        var score = MatchState.bestOfThree(baseStartingPlayer: .white, loserStarts: true)
        score.record(try XCTUnwrap(game.record.result))
        var save = game.snapshot(name: "Transition", fullTavli: nil, offlineMatch: score)
        for _ in 0..<2 {
            let loaded = try JSONDecoder().decode(GameSave.self, from: JSONEncoder().encode(save))
            XCTAssertTrue(loaded.betweenMatchGames)
            let resumed = GameSession.resume(from: loaded, animationTimings: .off)
            XCTAssertEqual(resumed.phase, .gameOver(winner: .white))
            XCTAssertEqual(loaded.offlineMatch?.score(for: .white), 1)
            XCTAssertEqual(loaded.offlineMatch?.currentStartingPlayer, .black)
            save = resumed.snapshot(name: loaded.name, fullTavli: nil, offlineMatch: loaded.offlineMatch)
        }
    }

    func testDrawDoubleAndLegacy() throws {
        let game = GameSession(startingPlayer: .white, config: GameConfig(variantID: "plakoto_standard"))
        let old = game.snapshot(name: "Single")
        let legacy = try JSONDecoder().decode(GameSave.self, from: JSONEncoder().encode(old))
        XCTAssertNil(legacy.offlineMatch)
        XCTAssertFalse(legacy.betweenMatchGames)
        var score = MatchState.bestOfThree(baseStartingPlayer: .white, loserStarts: true)
        score.record(.draw)
        var save = old
        save.offlineMatch = score
        save.outcome = GameSave.drawOutcome
        XCTAssertTrue(save.betweenMatchGames)
        let resumed = GameSession.resume(from: save)
        XCTAssertEqual(resumed.record.result, .draw)
        XCTAssertEqual(save.offlineMatch?.currentStartingPlayer, .black)
        score.record(.win(.black, points: 2))
        save.offlineMatch = score
        save.outcome = Color.black.rawValue
        save.points = 2
        XCTAssertFalse(save.betweenMatchGames)
        XCTAssertEqual(save.offlineMatch?.matchWinner, .black)
    }
}
