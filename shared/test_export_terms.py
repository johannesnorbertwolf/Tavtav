import json
from pathlib import Path
import tempfile
import unittest
from xml.etree import ElementTree

import export_terms as terms


def translation(value, state="translated"):
    return {"stringUnit": {"state": state, "value": value}}


class ExportTermsTest(unittest.TestCase):
    def setUp(self):
        self.registry = {"schemaVersion": 1, "terms": {"game_term_undo": "Undo"}}
        self.localizations = {
            "de": translation("Rückgängig"),
            "el": translation("Αναίρεση"),
            "fa": translation("برگرداندن"),
            "nl": translation("Ongedaan maken"),
        }
        self.catalog = {
            "sourceLanguage": "en",
            "strings": {"Undo": {"localizations": self.localizations}},
        }

    def render(self):
        return terms.render_resources(self.registry, self.catalog)

    def test_source_key_fallback_and_explicit_english(self):
        outputs = self.render()
        for locale in terms.LOCALES:
            directory = "values" if locale == "en" else f"values-{locale}"
            resource = ElementTree.fromstring(outputs[terms.RESOURCES / directory / "game_terms.xml"])[0]
            text = "Undo" if locale == "en" else self.localizations[locale]["stringUnit"]["value"]
            self.assertEqual(resource.attrib["name"], "game_term_undo")
            self.assertEqual(resource.text, f'"{text}"')

        self.localizations["en"] = translation("Undo move")
        self.assertIn(b'"Undo move"', self.render()[terms.RESOURCES / "values/game_terms.xml"])

    def test_android_and_xml_escaping(self):
        self.localizations["en"] = translation(" @a & <b> ? \"it's\" \\ \n\t\r 100% ")
        xml = self.render()[terms.RESOURCES / "values/game_terms.xml"]
        self.assertIn(b"&amp; &lt;b&gt;", xml)
        self.assertEqual(
            ElementTree.fromstring(xml)[0].text,
            r'''" \@a & <b> \? \"it\'s\" \\ \n\t\u000d 100% "''',
        )

    def test_invalid_registry_schema_and_entries(self):
        for version in (True, 1.0, 2):
            with self.subTest(version=version), self.assertRaisesRegex(ValueError, "schemaVersion"):
                self.registry["schemaVersion"] = version
                self.render()
        self.registry["schemaVersion"] = 1

        for mapping, error in (
            ({}, "non-empty"),
            ({"Bad-ID": "Undo"}, "invalid Android resource ID"),
            ({"first": "Undo", "second": "Undo"}, "duplicate catalog mapping"),
            ({"undo": "Removed key"}, "missing catalog key"),
            ({"undo": "Move %lld"}, "formatted"),
        ):
            with self.subTest(mapping=mapping), self.assertRaisesRegex(ValueError, error):
                self.registry["terms"] = mapping
                self.render()

    def test_duplicate_json_keys(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "registry.json"
            path.write_text('{"terms":{"undo":"Undo","undo":"Done"}}', encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "duplicate JSON key 'undo'"):
                terms.read_object(path)

    def test_incomplete_or_non_static_translations(self):
        del self.localizations["fa"]
        with self.assertRaisesRegex(ValueError, r"\(fa\): missing translation"):
            self.render()

        for localization, error in (
            (translation(" ", "translated"), "non-empty"),
            (translation("draft", "needs_review"), "not marked translated"),
            (translation("bad\x00"), "XML-safe"),
            (translation("Move %1$lld"), "formatted"),
            (translation("%#@moves@"), "plural"),
            ({"variations": {"plural": {}}}, "plain stringUnit"),
            ({"stringUnit": translation("Undo")["stringUnit"], "substitutions": {}}, "plain stringUnit"),
        ):
            with self.subTest(localization=localization), self.assertRaisesRegex(ValueError, error):
                self.localizations["fa"] = localization
                self.render()

    def test_check_reports_missing_and_stale_outputs_without_writing(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for relative, data in ((terms.REGISTRY, self.registry), (terms.CATALOG, self.catalog)):
                path = root / relative
                path.parent.mkdir(parents=True)
                path.write_text(json.dumps(data), encoding="utf-8")
            terms.export(root, check=False)
            terms.export(root, check=True)

            missing = root / terms.RESOURCES / "values-de/game_terms.xml"
            stale = root / terms.RESOURCES / "values-el/game_terms.xml"
            missing.unlink()
            stale.write_bytes(b"<resources/>")
            with self.assertRaisesRegex(ValueError, "missing generated resource") as error:
                terms.export(root, check=True)
            self.assertIn("stale generated resource", str(error.exception))
            self.assertFalse(missing.exists())
            self.assertEqual(stale.read_bytes(), b"<resources/>")

            terms.export(root, check=False)
            terms.export(root, check=True)

    def test_repository_outputs_match_catalog(self):
        terms.export(terms.ROOT, check=True)


if __name__ == "__main__":
    unittest.main()
