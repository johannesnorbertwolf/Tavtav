import Foundation
import XCTest
@testable import TavliEngine

/// The host in android/tools/mixed_match.sh. Only invite codes and board checkpoints
/// cross the signal directory. Rolls and match data travel through the Worker.
@MainActor
final class MixedMatchTests: XCTestCase {
    private let portes = PortesVariant()

    func testPortesWithKotlin() async throws {
        let env = ProcessInfo.processInfo.environment
        guard let address = env["TAVLI_MIXED_MATCH_URL"],
              let directory = env["TAVLI_MIXED_MATCH_SIGNALS"] else {
            throw XCTSkip("Run android/tools/mixed_match.sh")
        }
        let url = try XCTUnwrap(URL(string: address))
        guard url.scheme == "http", url.host == "127.0.0.1", url.port != nil,
              url.user == nil, url.password == nil, url.path.isEmpty else {
            return XCTFail("The smoke test requires an explicit IPv4 loopback address")
        }
        let signals = URL(fileURLWithPath: directory, isDirectory: true)
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 10
        let session = URLSession(configuration: config)
        defer { session.invalidateAndCancel() }
        let auth = AuthClient(baseURL: url, clientHeader: "ios/mixed (0)",
                              transport: URLSessionTransport(session: session), store: MemoryAuthTokenStore())
        try await auth.developmentSignIn(subject: "mixed-swift")
        try await auth.chooseName("Mixed Swift")
        let host = try XCTUnwrap(auth.account?.id)
        let service = ServerMatchService(client: auth, sockets: URLSessionSocketFactory())
        defer { service.close() }

        let invite = try await service.createInvite(variant: portes.id, targetWins: 1)
        let id = invite.match.matchID
        XCTAssertNil(invite.match.data)
        XCTAssertEqual(invite.match.revision, 0)
        XCTAssertEqual(invite.match.currentPlayerID, host)
        try signal(invite.code, "invite", at: signals)
        let joinedID = try await awaitSignal("joined", at: signals)
        XCTAssertEqual(joinedID, id)

        let joined = try await service.loadSnapshot(matchID: id)
        XCTAssertEqual(joined.participants.map(\.status), [.active, .active])
        let guest = try XCTUnwrap(joined.participants.first { $0.colorValue == .black }?.playerID)
        let starter = try XCTUnwrap(Color(rawValue: joined.startingPlayer))
        let opening = OnlineMatchPayload(startingPlayer: starter, colorByPlayerID: [host: .white, guest: .black],
                                         variant: portes.id, loserStarts: joined.starterRule == "loser")
        let opened = try await write(auth, snapshot: joined, payload: opening,
                                     op: starter == .white ? "save-turn" : "end-turn")
        XCTAssertEqual(opened.currentPlayerID, starter == .white ? host : guest)
        XCTAssertEqual(try payload(in: opened), opening)
        try signal(boardState(replay(opening)), "opening", at: signals)
        _ = try await awaitSignal("opening-checked", at: signals)

        // Give each platform at least three turns and leave Black (Kotlin) on turn to resign.
        let count = starter == .white ? 7 : 6
        for index in 0..<count {
            let isSwiftTurn = (index.isMultiple(of: 2) ? starter : starter.opponent) == .white
            if isSwiftTurn {
                let current = try await service.loadSnapshot(matchID: id)
                XCTAssertEqual(current.currentPlayerID, host)
                var log = try payload(in: current)
                XCTAssertEqual(log.games[0].plies.count, index)
                let board = try replay(log)
                let roll: ServerAPI.RollRecord = try await auth.authorized(
                    method: "POST", path: "/v1/matches/\(id)/roll",
                    body: ServerAPI.RollRequest(gameIndex: 0, plyIndex: index))
                XCTAssertEqual(roll.player, "W")
                XCTAssertEqual(roll.plyIndex, index)
                let paths = legalPaths(board, .white, roll.die1, roll.die2)
                let moves = paths.first?.halfMoves ?? []

                var base = current
                if index < 2 {
                    let before = Array(moves.prefix(1))
                    before.forEach { portes.applyHalfMove($0, on: board) }
                    log.liveTurn = LiveTurn(gameIndex: 0, plyIndex: index, player: .white,
                                            die1: roll.die1, die2: roll.die2, halfMoves: pairs(before), seq: 1)
                    base = try await write(auth, snapshot: current, payload: log, op: "save-turn")
                    try signal(boardState(board), "preview-\(index)", at: signals)
                    _ = try await awaitSignal("preview-seen-\(index)", at: signals)
                    moves.dropFirst(before.count).forEach { portes.applyHalfMove($0, on: board) }
                } else {
                    moves.forEach { portes.applyHalfMove($0, on: board) }
                }
                log.liveTurn = nil
                log.games[0].plies.append(PlyRecord(die1: roll.die1, die2: roll.die2, halfMoves: pairs(moves)))
                let sent = try await write(auth, snapshot: base, payload: log, op: "end-turn")
                XCTAssertEqual(sent.currentPlayerID, guest)
                XCTAssertEqual(try payload(in: sent), log)
                try signal(boardState(board), "ply-\(index)", at: signals)
            } else {
                if index < 2 {
                    let expected = try await awaitSignal("preview-\(index)", at: signals)
                    let saved = try await service.loadSnapshot(matchID: id)
                    let log = try payload(in: saved)
                    let live = try XCTUnwrap(log.liveTurn)
                    let roll = try XCTUnwrap(saved.lastRoll)
                    XCTAssertEqual(log.games[0].plies.count, index)
                    XCTAssertEqual(live.plyIndex, index)
                    XCTAssertEqual(live.playerColor, .black)
                    XCTAssertEqual([live.die1, live.die2], [roll.die1, roll.die2])
                    let board = try replay(log)
                    let paths = legalPaths(board, .black, live.die1, live.die2)
                    if !live.halfMoves.isEmpty {
                        let path = try XCTUnwrap(paths.first { pairs($0.halfMoves).starts(with: live.halfMoves) })
                        path.halfMoves.prefix(live.halfMoves.count).forEach { portes.applyHalfMove($0, on: board) }
                    }
                    XCTAssertEqual(boardState(board), expected)
                    try signal("ok", "preview-seen-\(index)", at: signals)
                }
                let expected = try await awaitSignal("ply-\(index)", at: signals)
                let loaded = try await service.loadSnapshot(matchID: id)
                let log = try payload(in: loaded)
                XCTAssertEqual(loaded.currentPlayerID, host)
                XCTAssertEqual(log.games[0].plies.count, index + 1)
                XCTAssertNil(log.liveTurn)
                XCTAssertEqual(try boardState(replay(log)), expected, "After Kotlin ply \(index)")
            }
        }

        let expected = try await awaitSignal("ended", at: signals)
        let end = try await service.loadSnapshot(matchID: id)
        let finished = try payload(in: end)
        XCTAssertTrue(end.isEnded)
        XCTAssertNil(end.currentPlayerID)
        XCTAssertEqual(end.participant(host)?.outcome, .won)
        XCTAssertEqual(end.participant(guest)?.outcome, .lost)
        XCTAssertEqual(finished.games[0].plies.count, count)
        XCTAssertEqual(finished.games[0].resigned, true)
        XCTAssertEqual(finished.completedGameResults, [.win(.white, points: 1)])
        XCTAssertEqual(try boardState(replay(finished)), expected)
        print("Mixed match: \(count) committed plies, \(starter.rawValue) started, Swift verified Kotlin's resignation.")
    }

    private func write(_ auth: AuthClient, snapshot: ServerAPI.MatchSnapshot,
                       payload: OnlineMatchPayload, op: String) async throws -> ServerAPI.MatchSnapshot {
        let result: ServerAPI.MatchSnapshot = try await auth.authorized(
            method: "POST", path: "/v1/matches/\(snapshot.matchID)/\(op)",
            body: ServerAPI.WriteTurnRequest(baseRevision: snapshot.revision, data: payload.encoded()))
        XCTAssertEqual(result.revision, snapshot.revision + 1)
        return result
    }

    private func payload(in snapshot: ServerAPI.MatchSnapshot) throws -> OnlineMatchPayload {
        try OnlineMatchPayload.decoded(from: XCTUnwrap(snapshot.data))
    }

    private func legalPaths(_ board: GameBoard, _ mover: Color, _ die1: Int, _ die2: Int) -> [Move] {
        let dice = Dice()
        dice.set(die1, die2)
        return portes.legalMovePaths(on: board, color: mover, dice: dice)
    }

    private func replay(_ payload: OnlineMatchPayload) throws -> GameBoard {
        let board = GameBoard(config: GameConfig(variant: portes))
        portes.setUpInitialPosition(on: board)
        var mover = payload.startingColor
        for ply in payload.games[0].plies {
            let paths = legalPaths(board, mover, ply.die1, ply.die2)
            if !paths.isEmpty || !ply.halfMoves.isEmpty {
                let move = try XCTUnwrap(paths.first { pairs($0.halfMoves) == ply.halfMoves },
                                         "The recorded turn must be a complete legal path in Swift")
                portes.apply(move, on: board)
            }
            mover = mover.opponent
        }
        return board
    }

    private func pairs(_ moves: [HalfMove]) -> [[Int]] {
        moves.map { [$0.from.position, $0.to.position] }
    }

    private func boardState(_ board: GameBoard) -> String {
        let slots = PortesVariant.signedSlots(board)
        return (slots.p + [slots.whiteOff, slots.blackOff]).map(String.init).joined(separator: ",")
    }

    private func signal(_ value: String, _ name: String, at directory: URL) throws {
        try Data(value.utf8).write(to: directory.appendingPathComponent(name), options: .atomic)
    }

    private func awaitSignal(_ name: String, at directory: URL) async throws -> String {
        let file = directory.appendingPathComponent(name)
        let clock = ContinuousClock()
        let deadline = clock.now + .seconds(60)
        while clock.now < deadline {
            if FileManager.default.fileExists(atPath: file.path) {
                return try String(contentsOf: file, encoding: .utf8)
            }
            try await Task.sleep(for: .milliseconds(50))
        }
        return try XCTUnwrap(nil as String?, "Timed out waiting for Kotlin signal \(name)")
    }
}
