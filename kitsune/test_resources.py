"""Contract checks for the locales maintained by this fork."""
from pathlib import Path
import re
import unittest
from xml.etree import ElementTree


RES = Path(__file__).resolve().parents[1] / "app/core/src/main/res"
ANDROID = "{http://schemas.android.com/apk/res/android}"


def messages(directory):
    result = {}
    for file in sorted((RES / directory).glob("kitsune*.xml")):
        if file.name == "kitsune_upstream.xml":
            continue
        for resource in ElementTree.parse(file).getroot():
            if resource.get("translatable") == "false":
                continue
            name = resource.attrib["name"]
            if name in result:
                raise ValueError(f"{directory} duplicate resource {name}")
            entries = list(resource) if resource.tag == "string-array" else [resource]
            result[name] = (resource.tag, ["".join(entry.itertext()).strip() for entry in entries])
    return result


class ResourceTests(unittest.TestCase):
    def test_upstream_russian_supplement(self):
        def strings(directory, supplement=False):
            return {
                entry.attrib["name"]: "".join(entry.itertext())
                for file in (RES / directory).glob("*.xml")
                if (file.name == "kitsune_upstream.xml") == supplement
                for entry in ElementTree.parse(file).getroot().findall("string")
                if entry.get("translatable") != "false"
            }

        english = strings("values")
        russian = strings("values-ru")
        extras = strings("values-ru", supplement=True)
        # A future upstream translation must replace its local equivalent.
        self.assertEqual(english.keys() - russian.keys(), extras.keys())
        for name, value in extras.items():
            with self.subTest(name=name):
                self.assertRegex(value, "[а-яА-ЯёЁ]")
                self.assertEqual(sorted(re.findall(r"%\d+\$[a-zA-Z]", english[name])),
                                 sorted(re.findall(r"%\d+\$[a-zA-Z]", value)))

    def test_localized_kitsune_messages(self):
        default = messages("values")
        self.assertIn("kitsune_notice", default)
        self.assertIn("kitsune_check_unsupported", default)
        self.assertIn("kitsune_check_assets", default)
        self.assertEqual(len(default["kitsune_auth_modes"][1]), 3)
        translated = messages("values-ru")
        self.assertEqual(default.keys(), translated.keys())
        for name, (kind, texts) in default.items():
            with self.subTest(name=name):
                other_kind, other = translated[name]
                self.assertEqual(kind, other_kind)
                self.assertEqual(len(texts), len(other))
                for en, ru in zip(texts, other):
                    self.assertTrue(en and ru)
                    self.assertRegex(ru, "[а-яА-ЯёЁ]")
                    self.assertEqual(sorted(re.findall(r"%\d+\$[a-zA-Z]", en)),
                                     sorted(re.findall(r"%\d+\$[a-zA-Z]", ru)))

    def test_legacy_download_service_disabled_on_api_34(self):
        # The scoped manifest lint exception relies on this API-level resource.
        manifest = ElementTree.parse(RES.parent / "AndroidManifest.xml")
        service = next(item for item in manifest.findall("./application/service")
                       if item.get(ANDROID + "name") == ".Service")
        self.assertEqual(service.get(ANDROID + "enabled"), "@bool/enable_fg_service")
        for folder, expected in (("values", "true"), ("values-v34", "false")):
            values = ElementTree.parse(RES / folder / "resources.xml")
            self.assertEqual(values.findtext("./bool[@name='enable_fg_service']"), expected)
