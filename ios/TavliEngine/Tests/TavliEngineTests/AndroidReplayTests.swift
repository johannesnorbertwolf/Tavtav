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

    private enum MoveOrder: String, CaseIterable {
        case forward, reverse

        var finalHalfMoves: [[Int]] {
            switch self {
            case .forward: [[5, 8], [8, 10]]
            case .reverse: [[8, 10], [5, 8]]
            }
        }
    }

    @MainActor
    func testLocalPortesRoundTrip() throws {
        let (payload, positions) = try makeGame()
        let decoded = try OnlineMatchPayload.decoded(from: payload.encoded())
        XCTAssertEqual(decoded, payload)
        try checkReplay(decoded, positions: positions)
    }

    func testPortesMoveOrders() throws {
        let (forward, forwardPositions) = try makeMoveOrderGame(.forward)
        let (reverse, reversePositions) = try makeMoveOrderGame(.reverse)
        XCTAssertEqual(forwardPositions.last, reversePositions.last)
        XCTAssertEqual(try XCTUnwrap(forwardPositions.dropLast().last).slots[8], 2)
        XCTAssertEqual(try XCTUnwrap(reversePositions.dropLast().last).slots[8], 0)
        XCTAssertEqual(try OnlineMatchPayload.decoded(from: forward.encoded()), forward)
        XCTAssertEqual(try OnlineMatchPayload.decoded(from: reverse.encoded()), reverse)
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
            // White resigns on their own turn and starts again. Hand off a partial
            // roll in game two and have Android play the second checker.
            var first = GameLog(plies: Array(try makeMoveOrderGame(.forward).0.games[0].plies.prefix(2)), winner: .black)
            first.resigned = true
            let series = OnlineMatchPayload(
                targetWins: 2, startingPlayer: .white, colorByPlayerID: ["alex": .white, "sam": .black],
                games: [first, GameLog()], variant: "portes",
                liveTurn: LiveTurn(gameIndex: 1, plyIndex: 0, player: .white, die1: 4, die2: 3,
                                   halfMoves: [[1, 5]], seq: 9),
                diceHandicap: OnlineDiceHandicap(whiteLevel: -2, rev: 1, by: .black), loserStarts: true)
            try series.encoded().write(to: directory.appendingPathComponent("swift-series.json"))
            try JSONEncoder().encode(positions).write(
                to: directory.appendingPathComponent("swift-positions.json"))
            for order in MoveOrder.allCases {
                let (payload, positions) = try makeMoveOrderGame(order)
                try payload.encoded().write(
                    to: directory.appendingPathComponent("swift-\(order.rawValue).json"))
                try JSONEncoder().encode(positions).write(
                    to: directory.appendingPathComponent("swift-\(order.rawValue)-positions.json"))
            }
        case "exchange":
            let updated = try OnlineMatchPayload.decoded(from: Data(
                contentsOf: directory.appendingPathComponent("kotlin-series.json")))
            var expected = try OnlineMatchPayload.decoded(from: Data(
                contentsOf: directory.appendingPathComponent("swift-series.json")))
            expected.liveTurn = nil
            expected.games[1].plies = [PlyRecord(die1: 4, die2: 3, halfMoves: [[1, 5], [1, 4]], weighted: -2)]
            XCTAssertEqual(updated, expected)
            XCTAssertEqual(updated.matchState.score(for: .black), 1)
            XCTAssertEqual(updated.startingPlayer(forGameIndex: 1), .white)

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
            for order in MoveOrder.allCases {
                try exchangeMoveOrder(order, in: directory)
            }
        default:
            XCTFail("Unknown Swift exchange stage: \(stage)")
        }
    }

    private func jsonObject(_ data: Data) throws -> NSDictionary {
        try XCTUnwrap(try JSONSerialization.jsonObject(with: data) as? NSDictionary)
    }

    private func makeMoveOrderGame(_ order: MoveOrder) throws -> (OnlineMatchPayload, [PositionSnapshot]) {
        let turns = [
            PlyRecord(die1: 4, die2: 3, halfMoves: [[1, 5], [1, 4]]),
            PlyRecord(die1: 1, die2: 1, halfMoves: [[8, 7], [8, 7], [8, 7], [7, 6]]),
            PlyRecord(die1: 4, die2: 2, halfMoves: [[4, 8], [12, 14]]),
            PlyRecord(die1: 3, die2: 4, halfMoves: [[6, 3], [6, 2]]),
            PlyRecord(die1: 2, die2: 3, halfMoves: order.finalHalfMoves),
        ]
        let board = GameBoard(config: GameConfig(variant: portes))
        portes.setUpInitialPosition(on: board)
        let dice = Dice()
        var mover = Color.white
        var plies: [PlyRecord] = []
        var positions = [PositionSnapshot(board)]

        for (index, turn) in turns.enumerated() {
            dice.set(turn.die1, turn.die2)
            let moves = portes.legalMovePaths(on: board, color: mover, dice: dice)
            let builder = MoveBuilder(legalMoves: moves, board: board, die1: turn.die1, die2: turn.die2)
            for pair in turn.halfMoves {
                let before = PositionSnapshot(board)
                let builtBefore = builder.built
                let path = builder.path(from: pair[0], to: pair[1])
                let hop = try XCTUnwrap(path.count == 1 ? path.first : nil,
                                        "Expected one legal hop for \(pair) at ply \(index)")
                builder.commit(halfMoves: path)
                portes.applyHalfMove(hop, on: board)

                if index == turns.count - 1 {
                    let after = PositionSnapshot(board)
                    XCTAssertEqual(builder.lastGesture, [hop])
                    portes.undoHalfMove(hop, on: board)
                    builder.undoGesture()
                    XCTAssertEqual(PositionSnapshot(board), before)
                    XCTAssertEqual(builder.built, builtBefore)

                    let replay = builder.path(from: pair[0], to: pair[1])
                    XCTAssertEqual(replay, path)
                    let replayHop = try XCTUnwrap(replay.count == 1 ? replay.first : nil)
                    builder.commit(halfMoves: replay)
                    portes.applyHalfMove(replayHop, on: board)
                    XCTAssertEqual(PositionSnapshot(board), after)
                }
                positions.append(PositionSnapshot(board))
            }
            XCTAssertTrue(builder.canFinishNow, "Incomplete turn at ply \(index)")
            XCTAssertFalse(portes.hasWon(mover, on: board))
            let played = PlyRecord(die1: turn.die1, die2: turn.die2,
                                   halfMoves: builder.built.map { [$0.from.position, $0.to.position] })
            XCTAssertEqual(played, turn)
            plies.append(played)
            mover = mover.opponent
        }
        XCTAssertEqual(positions.count, 13)
        let payload = OnlineMatchPayload(startingPlayer: .white,
                                         colorByPlayerID: ["swift-white": .white, "swift-black": .black],
                                         games: [GameLog(plies: plies)], variant: portes.id)
        return (payload, positions)
    }

    private func exchangeMoveOrder(_ order: MoveOrder, in directory: URL) throws {
        let label = order.rawValue
        let (swiftPayload, swiftPositions) = try makeMoveOrderGame(order)
        let original = try Data(contentsOf: directory.appendingPathComponent("kotlin-\(label).json"))
        let payload = try OnlineMatchPayload.decoded(from: original)
        let positions = try JSONDecoder().decode([PositionSnapshot].self, from: Data(
            contentsOf: directory.appendingPathComponent("kotlin-\(label)-positions.json")))

        var expected = swiftPayload
        expected.colorByPlayerID = ["kotlin-white": "W", "kotlin-black": "B"]
        XCTAssertEqual(payload, expected, "Kotlin \(label) payload")
        XCTAssertEqual(positions, swiftPositions, "Kotlin \(label) half-move positions")
        let returned = try payload.encoded()
        XCTAssertEqual(try jsonObject(returned), try jsonObject(original))
        try returned.write(to: directory.appendingPathComponent("kotlin-\(label)-from-swift.json"))

        let sent = try Data(contentsOf: directory.appendingPathComponent("swift-\(label).json"))
        let echo = try Data(contentsOf: directory.appendingPathComponent("swift-\(label)-from-kotlin.json"))
        XCTAssertEqual(try jsonObject(echo), try jsonObject(sent))
        XCTAssertEqual(try OnlineMatchPayload.decoded(from: echo), swiftPayload)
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
