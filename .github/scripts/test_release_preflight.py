"""离线单测发布预检脚本；不依赖真实 APK、真实签名材料或 Android SDK。"""
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


sys.path.insert(0, str(Path(__file__).resolve().parent))
import release_preflight as rp  # noqa: E402


SCRIPT = Path(__file__).with_name("release_preflight.py")
CERT = "801316ba3da40cfb6700b3224d13f5ee786c609e3cc2369fa4768b9a5efdaee6"
OTHER_CERT = "ab" * 32
THIRD_CERT = "cd" * 32
BASELINE = {
    "applicationId": "com.flowglass.demo",
    "versionCode": 189,
    "versionName": "0.8.0-alpha151",
    "apk": "flowglass-0.8.0-alpha151.apk",
}
TOOL_NAMES = ("apksigner", "aapt2", "zipalign")


def metadata(code=190, name="0.8.0-alpha152", apk="flowglass-0.8.0-alpha152.apk",
             application_id="com.flowglass.demo"):
    return {
        "artifactType": {"type": "APK"},
        "applicationId": application_id,
        "variantName": "release",
        "elements": [{"versionCode": code, "versionName": name, "outputFile": apk}],
    }


def cert_output(digests):
    lines = []
    for index, digest in enumerate(digests, start=1):
        lines.append(f"Signer #{index} certificate DN: CN=FlowGlass Test")
        lines.append(f"Signer #{index} certificate SHA-256 digest: {digest}")
        lines.append(f"Signer #{index} certificate SHA-1 digest: {'00' * 20}")
    return "\n".join(lines) + "\n"


def badging_for(candidate):
    element = candidate["elements"][0]
    return (
        f"package: name='{candidate['applicationId']}' versionCode='{element['versionCode']}' "
        f"versionName='{element['versionName']}' platformBuildVersionCode='36'\n"
        "sdkVersion:'26'\n"
    )


def write_tool(directory, name, *, stdout="", stderr="", exit_code=0):
    """Create a fake executable that ignores its arguments and emits fixed output."""
    path = Path(directory) / name
    lines = ["#!/bin/sh"]
    if stdout:
        lines += ["cat <<'PREFLIGHT_EOF'", stdout, "PREFLIGHT_EOF"]
    if stderr:
        lines += ["cat >&2 <<'PREFLIGHT_EOF'", stderr, "PREFLIGHT_EOF"]
    lines.append(f"exit {exit_code}")
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")
    path.chmod(0o755)
    return path


class CertDigestTest(unittest.TestCase):
    def test_normalizes_case_colons_and_spaces(self):
        formatted = ":".join(CERT[index:index + 2] for index in range(0, 64, 2)).upper()
        self.assertEqual(CERT, rp.normalize_cert_digest(formatted))
        self.assertEqual(CERT, rp.normalize_cert_digest("  " + formatted.replace(":", " : ") + "\n"))

    def test_rejects_malformed_digests(self):
        for value in ("", "xyz", CERT[:63], CERT + "00", "g" * 64, 123):
            with self.subTest(value=value):
                with self.assertRaises(ValueError):
                    rp.normalize_cert_digest(value)


class ApksignerParserTest(unittest.TestCase):
    def test_parses_single_signer(self):
        self.assertEqual([CERT], rp.parse_apksigner_digests(cert_output([CERT])))

    def test_parses_multiple_signers(self):
        self.assertEqual(
            [OTHER_CERT, THIRD_CERT],
            rp.parse_apksigner_digests(cert_output([OTHER_CERT, THIRD_CERT])),
        )

    def test_normalizes_digest_in_output(self):
        formatted = ":".join(CERT[index:index + 2] for index in range(0, 64, 2)).upper()
        output = f"Signer #1 certificate SHA-256 digest: {formatted}\n"
        self.assertEqual([CERT], rp.parse_apksigner_digests(output))

    def test_rejects_empty_output(self):
        for value in ("", "   \n"):
            with self.subTest(value=value):
                with self.assertRaisesRegex(ValueError, "输出为空"):
                    rp.parse_apksigner_digests(value)

    def test_rejects_output_without_digest(self):
        with self.assertRaises(ValueError):
            rp.parse_apksigner_digests("Signer #1 certificate DN: CN=NoDigest\n")

    def test_parses_the_v3_scheme_prefix_emitted_by_build_tools_37(self):
        """build-tools 37.0.0 prints `V3.0 Signer: certificate SHA-256 digest: ...`.

        Captured from the real published APK; the older `Signer #1 ` prefix is not used there, so
        a prefix-blind parser silently fails every production artifact.
        """
        output = (
            "V3.0 Signer: certificate DN: CN=FlowGlass Release, OU=Android, O=FlowGlass, "
            "L=Beijing, ST=Beijing, C=CN\n"
            f"V3.0 Signer: certificate SHA-256 digest: {CERT}\n"
            "V3.0 Signer: certificate SHA-1 digest: 8864281bff5b8ea010a503650cc13d51e1f996ad\n"
            "V3.0 Signer: certificate MD5 digest: af10e8ac9ff3b7f29257590c9b1cdf48\n"
        )
        self.assertEqual([CERT], rp.parse_apksigner_digests(output))

    def test_v3_scheme_prefix_counts_each_signer_once(self):
        """Two v3 signers must parse as two, so the single-signer gate still fails closed."""
        output = (
            f"V3.0 Signer: certificate SHA-256 digest: {OTHER_CERT}\n"
            f"V3.0 Signer: certificate SHA-256 digest: {THIRD_CERT}\n"
        )
        self.assertEqual([OTHER_CERT, THIRD_CERT], rp.parse_apksigner_digests(output))

    def test_sha1_line_is_not_mistaken_for_sha256(self):
        output = (
            f"V3.0 Signer: certificate SHA-1 digest: {OTHER_CERT}\n"
            f"V3.0 Signer: certificate SHA-256 digest: {CERT}\n"
        )
        self.assertEqual([CERT], rp.parse_apksigner_digests(output))


class BadgingParserTest(unittest.TestCase):
    def test_parses_package_and_version(self):
        parsed = rp.parse_badging(badging_for(metadata()))
        self.assertEqual("com.flowglass.demo", parsed.package)
        self.assertEqual(190, parsed.version_code)
        self.assertEqual("0.8.0-alpha152", parsed.version_name)

    def test_rejects_missing_version_name(self):
        output = "package: name='com.flowglass.demo' versionCode='190' platformBuildVersionCode='36'\n"
        with self.assertRaisesRegex(ValueError, "versionName"):
            rp.parse_badging(output)

    def test_rejects_missing_version_code(self):
        output = "package: name='com.flowglass.demo' versionName='0.8.0-alpha152'\n"
        with self.assertRaisesRegex(ValueError, "versionCode"):
            rp.parse_badging(output)

    def test_rejects_empty_or_unparseable_output(self):
        for value in ("", "\n", "not a package line\n", "package: versionCode='1'\n"):
            with self.subTest(value=value):
                with self.assertRaises(ValueError):
                    rp.parse_badging(value)

    def test_rejects_non_numeric_version_code(self):
        output = "package: name='com.flowglass.demo' versionCode='abc' versionName='1.0'\n"
        with self.assertRaises(ValueError):
            rp.parse_badging(output)


class ToolResolutionTest(unittest.TestCase):
    def test_prefers_highest_build_tools_version(self):
        tmp = Path(self.enterContext(tempfile.TemporaryDirectory()))
        build_tools = tmp / "sdk" / "build-tools"
        for version in ("35.0.0", "37.0.0", "36.0.0"):
            directory = build_tools / version
            directory.mkdir(parents=True)
            write_tool(directory, "apksigner")
        resolved = rp.resolve_tool("apksigner", android_home=str(tmp / "sdk"), search_path="")
        self.assertEqual(build_tools / "37.0.0" / "apksigner", resolved)

    def test_falls_back_to_path(self):
        tmp = Path(self.enterContext(tempfile.TemporaryDirectory()))
        binary_dir = tmp / "bin"
        binary_dir.mkdir()
        binary = write_tool(binary_dir, "aapt2")
        resolved = rp.resolve_tool("aapt2", android_home=str(tmp / "no-sdk"), search_path=str(binary_dir))
        self.assertEqual(binary, resolved)

    def test_explicit_override_wins_and_must_be_executable(self):
        tmp = Path(self.enterContext(tempfile.TemporaryDirectory()))
        override = write_tool(tmp, "my-zipalign")
        self.assertEqual(override, rp.resolve_tool("zipalign", override=str(override)))
        with self.assertRaises(rp.ToolNotFoundError):
            rp.resolve_tool("zipalign", override=str(tmp / "does-not-exist"))

    def test_missing_tool_is_an_error(self):
        tmp = Path(self.enterContext(tempfile.TemporaryDirectory()))
        with self.assertRaises(rp.ToolNotFoundError):
            rp.resolve_tool("apksigner", android_home=str(tmp / "no-sdk"), search_path="")


class PreflightRunTest(unittest.TestCase):
    def run_case(self, *, signer_output=None, apksigner_rc=0, badging_output=None,
                 aapt2_rc=0, zipalign_rc=0, expected_cert=CERT, allow_input_key=False,
                 apk_name=None, metadata_obj=None, baseline_obj=None, apk_exists=True):
        tmp = Path(self.enterContext(tempfile.TemporaryDirectory()))
        candidate = metadata_obj if metadata_obj is not None else metadata()
        baseline = baseline_obj if baseline_obj is not None else dict(BASELINE)
        (tmp / "release-baseline.json").write_text(json.dumps(baseline), encoding="utf-8")
        (tmp / "output-metadata.json").write_text(json.dumps(candidate), encoding="utf-8")
        apk_name = apk_name or candidate["elements"][0]["outputFile"]
        apk = tmp / apk_name
        if apk_exists:
            apk.write_bytes(b"PK\x03\x04 fake apk bytes")
        bins = tmp / "bins"
        bins.mkdir()
        if signer_output is None:
            signer_output = cert_output([CERT])
        if badging_output is None:
            badging_output = badging_for(candidate)
        write_tool(bins, "apksigner", stdout=signer_output, exit_code=apksigner_rc)
        write_tool(bins, "aapt2", stdout=badging_output, exit_code=aapt2_rc)
        write_tool(bins, "zipalign", exit_code=zipalign_rc)

        out, err = io.StringIO(), io.StringIO()
        result = rp.run_preflight(
            apk=apk,
            metadata=tmp / "output-metadata.json",
            baseline=tmp / "release-baseline.json",
            expected_cert=expected_cert,
            allow_input_key=allow_input_key,
            tool_paths={name: bins / name for name in TOOL_NAMES},
            env={"PATH": "", "ANDROID_HOME": str(tmp / "no-sdk")},
            out=out,
            err=err,
        )
        return result, out.getvalue(), err.getvalue()

    def test_all_checks_run_and_pass(self):
        result, out, err = self.run_case()
        self.assertEqual(0, result.exit_code, err)
        self.assertGreater(len(result.checks), 0)
        self.assertEqual(5, len(result.checks))
        self.assertTrue(all(check.ok for check in result.checks), [c.name for c in result.checks])
        self.assertEqual(5, out.count("[OK]"))
        self.assertIn("发布预检通过：190 / 0.8.0-alpha152", out)

    def test_certificate_mismatch_fails_closed(self):
        result, _, err = self.run_case(signer_output=cert_output([OTHER_CERT]))
        self.assertNotEqual(0, result.exit_code)
        self.assertIn("签名证书", err)
        self.assertIn("不等于期望", err)

    def test_multiple_signers_fail_closed(self):
        result, _, err = self.run_case(signer_output=cert_output([CERT, OTHER_CERT]))
        self.assertNotEqual(0, result.exit_code)
        self.assertIn("签名者", err)

    def test_allow_input_key_accepts_one_unknown_signer_with_warning(self):
        result, out, err = self.run_case(
            signer_output=cert_output([OTHER_CERT]), allow_input_key=True
        )
        self.assertEqual(0, result.exit_code, err)
        self.assertIn("NOT FOR DISTRIBUTION", out)
        self.assertIn("签名证书", out)

    def test_allow_input_key_still_rejects_multiple_signers(self):
        result, _, err = self.run_case(
            signer_output=cert_output([OTHER_CERT, THIRD_CERT]), allow_input_key=True
        )
        self.assertNotEqual(0, result.exit_code)
        self.assertIn("签名者", err)

    def test_apk_filename_must_match_metadata(self):
        result, _, err = self.run_case(apk_name="flowglass-wrong.apk")
        self.assertNotEqual(0, result.exit_code)
        self.assertIn("APK 文件名", err)
        self.assertIn("outputFile", err)

    def test_missing_apk_file_fails(self):
        result, _, err = self.run_case(apk_exists=False)
        self.assertNotEqual(0, result.exit_code)
        self.assertIn("不存在", err)

    def test_baseline_rollback_fails(self):
        candidate = metadata(189, "0.8.0-alpha151", "flowglass-0.8.0-alpha151.apk")
        result, _, err = self.run_case(metadata_obj=candidate)
        self.assertNotEqual(0, result.exit_code)
        self.assertIn("版本基线", err)
        self.assertIn("versionCode", err)

    def test_empty_apksigner_output_is_not_a_pass(self):
        result, _, err = self.run_case(signer_output="")
        self.assertNotEqual(0, result.exit_code)
        self.assertIn("签名证书", err)
        self.assertIn("输出为空", err)

    def test_unparseable_apksigner_output_is_not_a_pass(self):
        result, _, err = self.run_case(signer_output="garbage without a digest\n")
        self.assertNotEqual(0, result.exit_code)
        self.assertIn("签名证书", err)

    def test_empty_badging_output_is_not_a_pass(self):
        result, _, err = self.run_case(badging_output="")
        self.assertNotEqual(0, result.exit_code)
        self.assertIn("包名与版本", err)
        self.assertIn("输出为空", err)

    def test_badging_without_version_name_fails(self):
        output = "package: name='com.flowglass.demo' versionCode='190'\n"
        result, _, err = self.run_case(badging_output=output)
        self.assertNotEqual(0, result.exit_code)
        self.assertIn("versionName", err)

    def test_badging_version_mismatch_fails(self):
        result, _, err = self.run_case(badging_output=badging_for(metadata(code=191)))
        self.assertNotEqual(0, result.exit_code)
        self.assertIn("包名与版本", err)
        self.assertIn("versionCode", err)

    def test_apksigner_nonzero_exit_fails(self):
        result, _, err = self.run_case(apksigner_rc=1, signer_output="ERROR: no signature\n")
        self.assertNotEqual(0, result.exit_code)
        self.assertIn("apksigner", err)

    def test_aapt2_nonzero_exit_fails(self):
        result, _, err = self.run_case(aapt2_rc=1, badging_output="ERROR: bad apk\n")
        self.assertNotEqual(0, result.exit_code)
        self.assertIn("aapt2", err)

    def test_zipalign_failure_fails_closed(self):
        result, _, err = self.run_case(zipalign_rc=1)
        self.assertNotEqual(0, result.exit_code)
        self.assertIn("zipalign", err)


class MissingToolCliTest(unittest.TestCase):
    def test_cli_reports_missing_tools_with_actionable_hint(self):
        tmp = Path(self.enterContext(tempfile.TemporaryDirectory()))
        (tmp / "release-baseline.json").write_text(json.dumps(BASELINE), encoding="utf-8")
        (tmp / "output-metadata.json").write_text(json.dumps(metadata()), encoding="utf-8")
        apk = tmp / "flowglass-0.8.0-alpha152.apk"
        apk.write_bytes(b"PK\x03\x04 fake apk bytes")
        missing = tmp / "missing"

        env = dict(os.environ)
        env.update({"PATH": "", "ANDROID_HOME": str(missing / "sdk"), "PYTHONDONTWRITEBYTECODE": "1"})
        result = subprocess.run(
            [
                sys.executable, "-B", str(SCRIPT),
                "--apk", str(apk),
                "--metadata", str(tmp / "output-metadata.json"),
                "--baseline", str(tmp / "release-baseline.json"),
                "--expected-cert", CERT,
                "--apksigner", str(missing / "apksigner"),
                "--aapt2", str(missing / "aapt2"),
                "--zipalign", str(missing / "zipalign"),
            ],
            capture_output=True, text=True, encoding="utf-8", timeout=30, env=env,
        )
        self.assertNotEqual(0, result.returncode)
        for tool in TOOL_NAMES:
            self.assertIn(tool, result.stderr)
        self.assertIn("缺少必需工具", result.stderr)
        self.assertIn("修复", result.stderr)
        self.assertIn("build-tools", result.stderr)


if __name__ == "__main__":
    unittest.main()
