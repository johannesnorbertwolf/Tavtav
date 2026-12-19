import Foundation
import XCTest
@testable import TavliEngine

final class AndroidReplayTests: XCTestCase {
    // The snapshots travel alongside the unwrapped OnlineMatchPayload JSON.
    private struct PositionSnapshot: Codable, Equatable {
        let slots: [Int]
        let whiteOff: Int
        let blackOff: Int

        init(_ board: GameBoard) {
            (slots, whiteOff, blackOff) = PortesVariant.signedSlots(board)
        }
    }

    private let portes = GameVariants.portes
    private let turnLimit = 1024

    @MainActor
    func testLocalPortesRoundTrip() throws {
        let (payload, positions) = try makeGame()
        let decoded = try OnlineMatchPayload.decoded(from: payload.encoded())
        XCTAssertEqual(decoded, payload)
        try checkReplay(decoded, positions: positions)
    }

    func testV1Defaults() throws {
        let legacy = Data("""
            {"startingPlayer":"W","colorByPlayerID":{"host":"W","guest":"B"},
             "plies":[{"die1":3,"die2":5,"halfMoves":[[1,4],[1,6]]}]}
            """.utf8)
        let payload = try OnlineMatchPayload.decoded(from: legacy)
        XCTAssertEqual(payload.schemaVersion, 1)
        XCTAssertEqual(payload.targetWins, 1)
        XCTAssertEqual(payload.variant, "plakoto")
        XCTAssertEqual(payload.startingColor, .white)
        XCTAssertEqual(payload.color(forPlayerID: "guest"), .black)
        XCTAssertFalse(payload.loserStarts)
        XCTAssertNil(payload.liveTurn)
        XCTAssertNil(payload.diceHandicap)
        XCTAssertEqual(payload.dice, .fair)
        XCTAssertEqual(payload.games, [
            GameLog(plies: [PlyRecord(die1: 3, die2: 5, halfMoves: [[1, 4], [1, 6]])]),
        ])

        let encoded = try payload.encoded()
        XCTAssertNil(try jsonObject(encoded)["plies"])
        XCTAssertEqual(try OnlineMatchPayload.decoded(from: encoded), payload)
    }

    @MainActor
    func testExchangeFixtures() throws {
        let env = ProcessInfo.processInfo.environment
        guard let path = env["PORTES_EXCHANGE_DIR"], !path.isEmpty,
              let stage = env["PORTES_EXCHANGE_STAGE"], !stage.isEmpty else {
            throw XCTSkip("Set PORTES_EXCHANGE_DIR and PORTES_EXCHANGE_STAGE to exchange fixtures.")
        }
        let directory = URL(fileURLWithPath: path, isDirectory: true)
        switch stage {
        case "write":
            let (payload, positions) = try makeGame()
            try payload.encoded().write(to: directory.appendingPathComponent("swift.json"))
            try JSONEncoder().encode(positions).write(
                to: directory.appendingPathComponent("swift-positions.json"))
        case "exchange":
            let original = try Data(contentsOf: directory.appendingPathComponent("kotlin.json"))
            let payload = try OnlineMatchPayload.decoded(from: original)
            let positions = try JSONDecoder().decode([PositionSnapshot].self, from: Data(
                contentsOf: directory.appendingPathComponent("kotlin-positions.json")))
            try checkReplay(payload, positions: positions)
            let returned = try payload.encoded()
            XCTAssertEqual(try jsonObject(returned), try jsonObject(original))
            try returned.write(to: directory.appendingPathComponent("kotlin-from-swift.json"))

            let sent = try Data(contentsOf: directory.appendingPathComponent("swift.json"))
            let echo = try Data(contentsOf: directory.appendingPathComponent("swift-from-kotlin.json"))
            XCTAssertEqual(try jsonObject(echo), try jsonObject(sent))
            XCTAssertEqual(try OnlineMatchPayload.decoded(from: echo),
                           try OnlineMatchPayload.decoded(from: sent))
        default:
            XCTFail("Unknown Swift exchange stage: \(stage)")
        }
    }

    private func jsonObject(_ data: Data) throws -> NSDictionary {
        try XCTUnwrap(try JSONSerialization.jsonObject(with: data) as? NSDictionary)
    }

    private func makeGame() throws -> (OnlineMatchPayload, [PositionSnapshot]) {
        let board = GameBoard(config: GameConfig(variant: portes))
        portes.setUpInitialPosition(on: board)
        let dice = Dice()
        let starter = Color.white
        var mover = starter
        var plies: [PlyRecord] = []
        var positions = [PositionSnapshot(board)]
        var seed: UInt64 = 372

        func roll() -> Int {
            seed = seed &* 6364136223846793005 &+ 1
            return Int((seed >> 32) % 6) + 1
        }

        for _ in 0..<turnLimit {
            let die1 = roll()
            let die2 = roll()
            dice.set(die1, die2)
            let move = portes.legalMoves(on: board, color: mover, dice: dice).first
            let pairs = move?.halfMoves.map { [$0.from.position, $0.to.position] } ?? []
            if let move { portes.apply(move, on: board) }
            plies.append(PlyRecord(die1: die1, die2: die2, halfMoves: pairs))
            positions.append(PositionSnapshot(board))
            if portes.hasWon(mover, on: board) {
                let game = GameLog(plies: plies,
                                   result: .win(mover, points: portes.resultPoints(winner: mover, on: board)))
                return (OnlineMatchPayload(startingPlayer: starter,
                                           colorByPlayerID: ["swift-white": .white, "swift-black": .black],
                                           games: [game], variant: portes.id), positions)
            }
            mover = mover.opponent
        }
        throw FixtureError.gameDidNotFinish(turnLimit: turnLimit)
    }

    @MainActor
    private func checkReplay(_ payload: OnlineMatchPayload, positions: [PositionSnapshot]) throws {
        XCTAssertEqual(payload.schemaVersion, OnlineMatchPayload.currentSchemaVersion)
        XCTAssertEqual(payload.variant, portes.id)
        XCTAssertEqual(payload.targetWins, 1)
        XCTAssertEqual(Set(payload.colorByPlayerID.values), ["W", "B"])
        XCTAssertEqual(payload.games.count, 1)
        let log = try XCTUnwrap(payload.games.first)
        let winner = try XCTUnwrap(log.winner)
        let initialMover = try XCTUnwrap(Color(rawValue: payload.startingPlayer))
        XCTAssertFalse(log.plies.isEmpty)
        guard positions.count == log.plies.count + 1 else {
            return XCTFail("Expected one snapshot at setup and after each ply")
        }

        let board = GameBoard(config: GameConfig(variant: portes))
        portes.setUpInitialPosition(on: board)
        XCTAssertEqual(PositionSnapshot(board), positions[0])
        let dice = Dice()
        var mover = initialMover
        for (index, ply) in log.plies.enumerated() {
            guard (1...6).contains(ply.die1), (1...6).contains(ply.die2) else {
                return XCTFail("Invalid dice at ply \(index)")
            }
            dice.set(ply.die1, ply.die2)
            let moves = portes.legalMovePaths(on: board, color: mover, dice: dice)
            let builder = MoveBuilder(legalMoves: moves, board: board, die1: ply.die1, die2: ply.die2)
            for pair in ply.halfMoves {
                guard pair.count == 2,
                      board.points.indices.contains(pair[0]), board.points.indices.contains(pair[1]),
                      let hop = builder.path(from: pair[0], to: pair[1]).first,
                      hop.to.position == pair[1] else {
                    return XCTFail("Illegal hop \(pair) at ply \(index)")
                }
                builder.commit(halfMove: hop)
                portes.applyHalfMove(hop, on: board)
            }
            XCTAssertTrue(moves.isEmpty ? ply.halfMoves.isEmpty : builder.canFinishNow,
                          "Incomplete turn at ply \(index)")
            XCTAssertEqual(PositionSnapshot(board), positions[index + 1], "After ply \(index)")
            XCTAssertEqual(portes.hasWon(mover, on: board), index == log.plies.count - 1,
                           "Terminal state after ply \(index)")
            mover = mover.opponent
        }
        XCTAssertEqual(winner, mover.opponent)
        XCTAssertEqual(log.result, .win(winner, points: portes.resultPoints(winner: winner, on: board)))

        let resumed = GameSession.resume(from: payload.gameSave())
        XCTAssertEqual(resumed.record.plies, log.plies)
        XCTAssertEqual(PositionSnapshot(resumed.game.board), positions.last)
    }

    private enum FixtureError: Error {
        case gameDidNotFinish(turnLimit: Int)
    }
}
