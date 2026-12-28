"""Check the Android 7 compatibility roots and their exact network scope."""
from hashlib import sha256
from pathlib import Path
import ssl
import unittest
from xml.etree import ElementTree

APP = Path(__file__).resolve().parents[1] / "app/apk/src/main"
RES = APP / "res"
ROOTS = {
    "update_isrg_root_x1": "96bcec06264976f37460779acf28c5a7cfe8a3c0aae11a8ffcee05c0bddf08c6",
    "update_isrg_root_x2": "69729b8e15a86efc177a57afb7171dfc64add28c2fca8cf1507e34453ccb1470",
    "update_sectigo_public_server_authentication_root_e46":
        "c90f26f0fb1b4018b22227519b5ca2b53e2ca5b3be5cf18efe1bef47380c5383",
}


class UpdateNetworkTest(unittest.TestCase):
    def test_public_roots(self):
        for name, fingerprint in ROOTS.items():
            pem = (RES / "raw" / (name + ".pem")).read_text(encoding="ascii")
            self.assertEqual(pem.count("-----BEGIN "), 1)
            self.assertEqual(sha256(ssl.PEM_cert_to_DER_cert(pem)).hexdigest(), fingerprint)

    def test_only_exact_hosts_on_android_seven(self):
        app = ElementTree.parse(APP / "AndroidManifest.xml").find("application")
        self.assertEqual(app.get("{http://schemas.android.com/apk/res/android}networkSecurityConfig"),
                         "@xml/update_network")
        modern = ElementTree.parse(RES / "xml-v26/update_network.xml").getroot()
        self.assertEqual((modern.tag, modern.attrib, list(modern)), ("network-security-config", {}, []))
        legacy = ElementTree.parse(RES / "xml/update_network.xml").getroot()
        self.assertEqual([x.tag for x in legacy], ["domain-config", "domain-config"])
        seen = {}
        for group in legacy:
            self.assertEqual(group.attrib, {"cleartextTrafficPermitted": "false"})
            certs = {c.get("src") for c in group.findall("trust-anchors/certificates")}
            for domain in group.findall("domain"):
                self.assertEqual(domain.attrib, {"includeSubdomains": "false"})
                self.assertNotIn(domain.text, seen)
                seen[domain.text] = certs
        isrg = {"system", "@raw/update_isrg_root_x1", "@raw/update_isrg_root_x2"}
        self.assertEqual(seen, {
            "api.github.com": isrg, "raw.githubusercontent.com": isrg,
            "release-assets.githubusercontent.com": isrg, "objects.githubusercontent.com": isrg,
            "github.com": isrg | {"@raw/update_sectigo_public_server_authentication_root_e46"},
        })

    def test_release_download_host_supports_both_chains_on_android_seven(self):
        config = ElementTree.parse(RES / "xml/update_network.xml").getroot()
        groups = [g for g in config if "github.com" in [d.text for d in g.findall("domain")]]
        self.assertEqual(len(groups), 1)
        roots = groups[0].findall("trust-anchors/certificates")
        self.assertCountEqual([c.attrib for c in roots],
                              [{"src": "system"}] + [{"src": "@raw/" + name} for name in ROOTS])
        self.assertEqual([d.text for d in groups[0].findall("domain")], ["github.com"])
