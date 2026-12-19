"""Write Portes JVM test resources into the output directory passed on the command line."""

import argparse
import json
import random
import struct
import sys
from pathlib import Path

import numpy as np
import torch

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT))

from ai.checkpoint_io import load_agent_from_checkpoint
from config.config_loader import ConfigLoader
from domain.constants import BLACK, WHITE
from domain.dice import Dice
from domain.portes_board import PortesBoard
from domain.portes_move_generation import legal_moves

WEIGHTS = ROOT / (
    "ios/TavliEngine/Sources/TavliEngine/ExplainResources/ExplainerNet_portes.bin"
)


def verify_weights(evaluator):
    """Compare every exported weight and bias byte to the configured checkpoint."""
    expected = bytearray(struct.pack("<4sI", b"TXN1", len(evaluator.layers)))
    for layer in evaluator.layers:
        expected.extend(struct.pack("<II", layer.out_features, layer.in_features))
        for tensor in (layer.weight, layer.bias):
            expected.extend(tensor.detach().numpy().astype("<f4").tobytes(order="C"))
    released = WEIGHTS.read_bytes()
    if released != expected:
        raise ValueError(f"{WEIGHTS.name} differs from the configured Portes checkpoint")


def evaluate(agent, boards, side):
    encodings = np.stack([agent.board_encoder.encode_board(board, side == WHITE) for board in boards])
    with torch.inference_mode():
        values = agent.board_evaluator(torch.from_numpy(encodings)).flatten().tolist()
    return encodings, values


def case(name, board, side, encoding, value):
    return dict(name=name, slots=board.p, side="WHITE" if side == WHITE else "BLACK",
                encoding=encoding.tolist(), value=value)


def roll_case(agent, name, board, side, roll):
    """Keep moves and mover-perspective scores in Python search order."""
    dice = Dice()
    dice.set(*roll)
    moves = legal_moves(board, side, dice)
    scores = agent.evaluate_moves(board, moves, side, lookahead_plies=1)
    return dict(name=name, slots=board.p, side="WHITE" if side == WHITE else "BLACK",
                dice=roll, moves=[[[half.src, half.dst] for half in move.halves] for move in moves],
                scores=scores)


def near_tie(agent):
    """Return a close top-two result from seeded self-play and its source roll."""
    dice = Dice(rng=random.Random(137))
    for _ in range(4):
        board, side = PortesBoard.initial(), WHITE
        for ply in range(100):
            dice.roll()
            if ply == 0:
                while dice.is_pasch():
                    dice.roll()
            afterstates = []
            for move in legal_moves(board, side, dice):
                after = board.clone()
                after.apply(move, side)
                afterstates.append(after)
            if any(after.has_won(side) for after in afterstates):
                break
            if afterstates:
                encodings, values = evaluate(agent, afterstates, -side)
                # The model is evaluated for the opponent on roll. Lower is better for the mover.
                ranked = sorted(range(len(values)), key=values.__getitem__)
                best = ranked[0]
                if len(ranked) >= 2:
                    second = ranked[1]
                    gap = values[second] - values[best]
                    if 1e-5 <= gap <= 2e-4:
                        roll = [dice.die1.value, dice.die2.value]
                        tie = dict(gap=gap, roll=roll,
                                   better=case("near tie best", afterstates[best], -side,
                                               encodings[best], values[best]),
                                   runnerUp=case("near tie runner-up", afterstates[second], -side,
                                                 encodings[second], values[second]))
                        return tie, roll_case(agent, "near tie", board, side, roll)
                board = afterstates[best]
            side = -side
        # A new game keeps using the same seeded dice stream.
    raise ValueError("No close top-two Portes afterstates found in the seeded games")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output_dir", type=Path)
    args = parser.parse_args()

    torch.set_num_threads(1)
    config = ConfigLoader(ROOT / "config/config-portes.yml")
    checkpoint = config.get_gold_model_path()
    agent, meta = load_agent_from_checkpoint(ROOT / checkpoint, config)
    if meta["encoder_version"] != "portes_v1":
        raise ValueError(f"Unexpected Portes encoder: {meta['encoder_version']}")
    verify_weights(agent.board_evaluator)

    boards = {
        "opening": PortesBoard.initial(),
        "contact with bar overflow and a prime": PortesBoard.from_counts(
            white={0: 5, 3: 2, 9: 1, 14: 1, 20: 2, 21: 2, 22: 2},
            black={25: 6, 4: 4, 6: 2, 16: 1, 24: 2},
        ),
        "race with unequal borne-off counts": PortesBoard.from_counts(
            white={19: 2, 20: 2, 24: 4}, black={1: 1, 2: 3, 4: 2}, white_off=7, black_off=9,
        ),
        "full unary stacks": PortesBoard.from_counts(white={24: 15}, black={1: 15}),
    }
    cases = []
    for side in (WHITE, -WHITE):
        encodings, values = evaluate(agent, list(boards.values()), side)
        for (name, board), encoding, value in zip(boards.items(), encodings, values):
            cases.append(case(name, board, side, encoding, value))
    tie, tie_roll = near_tie(agent)
    opening = boards["opening"]
    contact = boards["contact with bar overflow and a prime"]
    race = boards["race with unequal borne-off counts"]
    roll_inputs = [
        ("opening white", opening, WHITE, (6, 1)),
        ("opening black", opening, BLACK, (2, 5)),
        ("opening doubles", opening, WHITE, (3, 3)),
        ("forced pass", contact, BLACK, (3, 4)),
        ("hit on bar entry", PortesBoard.from_counts(
            white={0: 1, 19: 14}, black={1: 1, 3: 2, 24: 12},
        ), WHITE, (1, 3)),
        ("terminal single win", PortesBoard.from_counts(
            white={23: 1, 24: 1}, black={1: 14}, white_off=13, black_off=1,
        ), WHITE, (1, 2)),
        ("terminal double win", PortesBoard.from_counts(
            white={24: 15}, black={1: 1}, black_off=14,
        ), BLACK, (1, 2)),
        ("contact with bar overflow and a prime", contact, WHITE, (2, 1)),
        ("race with unequal borne-off counts", race, BLACK, (5, 2)),
    ]
    rolls = [roll_case(agent, *roll_input) for roll_input in roll_inputs]
    rolls.append(tie_roll)
    fixtures = dict(schemaVersion=1, variant=meta["variant"], encoder=meta["encoder_version"],
                    checkpoint=checkpoint, cases=cases, nearTie=tie, rolls=rolls)

    args.output_dir.mkdir(parents=True, exist_ok=True)
    (args.output_dir / "portes_model_cases.json").write_text(
        json.dumps(fixtures, allow_nan=False, separators=(",", ":")) + "\n", encoding="utf-8"
    )


if __name__ == "__main__":
    main()
