"""Check the exact mobile artifacts, independently of Core ML and Android tooling."""

import hashlib
import json
from pathlib import Path
import struct
import unittest

from ai.checkpoint_io import load_state_dict
from config.config_loader import ConfigLoader

ROOT = Path(__file__).resolve().parents[1]
ENGINE = ROOT / "ios/TavliEngine"
RESOURCES = ENGINE / "Sources/TavliEngine/ExplainResources"
FIXTURES = ENGINE / "Tests/TavliEngineTests/ExplainFixtures"
LOCALES = ("en", "de", "nl", "el", "fa")


class MobileExportsTest(unittest.TestCase):
    def test_variant_bundles(self):
        for suffix in ("", "_plakoto_standard", "_fevga", "_portes"):
            with self.subTest(suffix=suffix):
                self.check_bundle(suffix)

    def check_bundle(self, suffix):
        config = ConfigLoader(ROOT / "config" / ("config" + suffix.replace("_", "-") + ".yml"))
        checkpoint = ROOT / config.get_gold_model_path()
        weights, meta = load_state_dict(checkpoint)
        vocab = json.loads((RESOURCES / f"ExplainerVocabulary{suffix}.json").read_text())
        fixtures = json.loads((FIXTURES / f"explain_fixtures{suffix}.json").read_text())
        self.assertEqual(config.get_variant(), meta["variant"])
        self.assertEqual(vocab["variant"], meta["variant"])
        self.assertEqual(vocab["encoder"], meta["encoder_version"])
        self.assertEqual(vocab["model"], checkpoint.stem)
        self.assertEqual(vocab["model_sha256"], hashlib.sha256(checkpoint.read_bytes()).hexdigest())
        self.assertEqual(vocab["version"], fixtures["vocab_version"])

        # Read the device format the way the clients do. Check every layer,
        # including its dimensions, before comparing the concept labels.
        with (RESOURCES / f"ExplainerNet{suffix}.bin").open("rb") as stream:
            magic, count = struct.unpack("<4sI", stream.read(8))
            self.assertEqual(magic, b"TXN1")
            self.assertEqual(count, len(meta["hidden_sizes"]) + 1)
            for i in range(count):
                w, b = (weights[f"layers.{i}.{part}"] for part in ("weight", "bias"))
                self.assertEqual(struct.unpack("<II", stream.read(8)), tuple(w.shape))
                for tensor in (w, b):
                    expected = tensor.numpy().astype("<f4").tobytes()
                    self.assertTrue(stream.read(len(expected)) == expected, f"Wrong weights in layer {i}")
            self.assertEqual(stream.read(1), b"")

        source = json.loads((ROOT / "explain" / f"vocab_i18n{suffix}.json").read_text())
        fields = {"names": "name", "summaries": "summary", "plain_names": "plain", "examples": "example"}
        self.assertTrue(vocab["concepts"])
        seen = set()
        for concept in vocab["concepts"]:
            unit = concept["unit"]
            self.assertIn(unit, range(meta["hidden_sizes"][vocab["layer"] - 1]))
            self.assertNotIn(unit, seen)
            seen.add(unit)
            self.assertEqual(concept["id"], f"C{unit}")
            for field, key in fields.items():
                for locale in LOCALES:
                    expected = source[str(unit)][locale][key]
                    self.assertTrue(expected.strip())
                    self.assertEqual(concept[field][locale], expected, f"C{unit} {field} {locale}")
