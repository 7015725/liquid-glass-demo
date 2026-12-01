"""离线测试发布基线版本门禁；不使用发布资产、真实数据或 GitHub API。"""
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


CHECK = Path(__file__).with_name("check_release_version.py")
BASELINE = {
    "applicationId": "com.flowglass.demo",
    "versionCode": 189,
    "versionName": "0.8.0-alpha151",
    "apk": "flowglass-0.8.0-alpha151.apk",
}


def metadata(code, name, apk):
    return {
        "artifactType": {"type": "APK"},
        "applicationId": "com.flowglass.demo",
        "variantName": "release",
        "elements": [{"versionCode": code, "versionName": name, "outputFile": apk}],
    }


class ReleaseIdentityTest(unittest.TestCase):
    def check(self, candidate, baseline=None, *, raw_candidate=None, raw_baseline=None, omit_baseline=False):
        with tempfile.TemporaryDirectory() as tmp:
            baseline_path = Path(tmp) / "release-baseline.json"
            candidate_path = Path(tmp) / "output-metadata.json"
            if not omit_baseline:
                baseline_path.write_text(
                    raw_baseline if raw_baseline is not None else json.dumps(baseline or BASELINE),
                    encoding="utf-8",
                )
            candidate_path.write_text(
                raw_candidate if raw_candidate is not None else json.dumps(candidate),
                encoding="utf-8",
            )
            result = subprocess.run(
                [sys.executable, "-B", str(CHECK), "--baseline", str(baseline_path), str(candidate_path)],
                capture_output=True, text=True, encoding="utf-8", timeout=10,
            )
            return result, baseline_path, candidate_path

    def test_candidate_equal_to_baseline_rejects_all_three_fields(self):
        result, _, _ = self.check(metadata(189, "0.8.0-alpha151", "flowglass-0.8.0-alpha151.apk"))
        self.assertEqual(1, result.returncode, result.stderr)
        for field in ("versionCode", "versionName", "outputFile"):
            self.assertIn(field, result.stderr)

    def test_code_rollback_rejected_even_if_download_identity_changes(self):
        result, _, _ = self.check(metadata(188, "next", "next.apk"))
        self.assertEqual(1, result.returncode, result.stderr)
        self.assertIn("versionCode", result.stderr)

    def test_code_bump_alone_does_not_make_download_distinguishable(self):
        result, _, _ = self.check(metadata(190, "0.8.0-alpha151", "flowglass-0.8.0-alpha151.apk"))
        self.assertEqual(1, result.returncode, result.stderr)
        self.assertIn("versionName", result.stderr)
        self.assertIn("outputFile", result.stderr)

    def test_same_download_name_rejected_even_if_both_version_fields_change(self):
        result, _, _ = self.check(metadata(190, "next", "FLOWGLASS-0.8.0-ALPHA151.APK"))
        self.assertEqual(1, result.returncode, result.stderr)
        self.assertIn("outputFile", result.stderr)

    def test_higher_code_and_distinct_install_and_download_labels_pass(self):
        result, _, _ = self.check(metadata(190, "0.8.0-alpha152", "flowglass-0.8.0-alpha152.apk"))
        self.assertEqual(0, result.returncode, result.stderr)

    def test_unusable_metadata_is_not_a_comparison_pass(self):
        missing_code = metadata(190, "next", "next.apk")
        del missing_code["elements"][0]["versionCode"]
        missing_name = metadata(190, "next", "next.apk")
        del missing_name["elements"][0]["versionName"]
        missing_apk = metadata(190, "next", "next.apk")
        del missing_apk["elements"][0]["outputFile"]
        invalid_candidates = [
            metadata(True, "next", "next.apk"),
            metadata(0, "next", "next.apk"),
            metadata(-1, "next", "next.apk"),
            metadata(190.0, "next", "next.apk"),
            metadata("190", "next", "next.apk"),
            metadata(190, "next", "../next.apk"),
            metadata(190, "next", "sub\\next.apk"),
            metadata(190, "", "next.apk"),
            missing_code,
            missing_name,
            missing_apk,
            {**metadata(190, "next", "next.apk"), "variantName": "debug"},
            {**metadata(190, "next", "next.apk"), "applicationId": "example.other"},
            {**metadata(190, "next", "next.apk"), "elements": []},
        ]
        for invalid in invalid_candidates:
            with self.subTest(invalid=invalid):
                result, _, _ = self.check(invalid)
                self.assertEqual(2, result.returncode, result.stderr)
                self.assertIn("无效", result.stderr)

    def test_duplicate_version_code_key_is_rejected(self):
        raw = """{
  "artifactType": {"type": "APK"},
  "applicationId": "com.flowglass.demo",
  "variantName": "release",
  "elements": [
    {"versionCode": 190, "versionCode": 191, "versionName": "next", "outputFile": "next.apk"}
  ]
}"""
        result, _, candidate_path = self.check(None, raw_candidate=raw)
        self.assertEqual(2, result.returncode, result.stderr)
        self.assertIn("重复的 JSON 键", result.stderr)
        self.assertIn("versionCode", result.stderr)
        self.assertIn(candidate_path.name, result.stderr)

    def test_nan_is_rejected(self):
        raw = """{
  "artifactType": {"type": "APK"},
  "applicationId": "com.flowglass.demo",
  "variantName": "release",
  "elements": [{"versionCode": 190, "versionName": "next", "outputFile": "next.apk"}],
  "extra": NaN
}"""
        result, _, candidate_path = self.check(None, raw_candidate=raw)
        self.assertEqual(2, result.returncode, result.stderr)
        self.assertIn("NaN", result.stderr)
        self.assertIn(candidate_path.name, result.stderr)

    def test_infinity_is_rejected(self):
        raw = """{
  "artifactType": {"type": "APK"},
  "applicationId": "com.flowglass.demo",
  "variantName": "release",
  "elements": [{"versionCode": 190, "versionName": "next", "outputFile": "next.apk"}],
  "extra": Infinity
}"""
        result, _, candidate_path = self.check(None, raw_candidate=raw)
        self.assertEqual(2, result.returncode, result.stderr)
        self.assertIn("Infinity", result.stderr)
        self.assertIn(candidate_path.name, result.stderr)

    def test_undefined_is_rejected(self):
        raw = """{
  "artifactType": {"type": "APK"},
  "applicationId": "com.flowglass.demo",
  "variantName": "release",
  "elements": [{"versionCode": 190, "versionName": "next", "outputFile": "next.apk"}],
  "extra": undefined
}"""
        result, _, candidate_path = self.check(None, raw_candidate=raw)
        self.assertEqual(2, result.returncode, result.stderr)
        self.assertIn(candidate_path.name, result.stderr)

    def test_baseline_missing_fields_are_rejected(self):
        for key in BASELINE:
            with self.subTest(missing=key):
                incomplete = {name: value for name, value in BASELINE.items() if name != key}
                result, baseline_path, _ = self.check(metadata(190, "next", "next.apk"), baseline=incomplete)
                self.assertEqual(2, result.returncode, result.stderr)
                self.assertIn(key, result.stderr)
                self.assertIn(baseline_path.name, result.stderr)

    def test_baseline_nonpositive_or_noninteger_code_is_rejected(self):
        for bad_code in (0, -1, True, 1.5, "189"):
            with self.subTest(code=bad_code):
                result, _, _ = self.check(
                    metadata(190, "next", "next.apk"), baseline={**BASELINE, "versionCode": bad_code}
                )
                self.assertEqual(2, result.returncode, result.stderr)
                self.assertIn("versionCode", result.stderr)

    def test_baseline_duplicate_key_is_rejected(self):
        raw = """{
  "applicationId": "com.flowglass.demo",
  "versionCode": 189,
  "versionCode": 190,
  "versionName": "0.8.0-alpha151",
  "apk": "flowglass-0.8.0-alpha151.apk"
}"""
        result, baseline_path, _ = self.check(metadata(191, "next", "next.apk"), raw_baseline=raw)
        self.assertEqual(2, result.returncode, result.stderr)
        self.assertIn("重复的 JSON 键", result.stderr)
        self.assertIn("versionCode", result.stderr)
        self.assertIn(baseline_path.name, result.stderr)

    def test_missing_baseline_fails_closed(self):
        result, baseline_path, _ = self.check(metadata(190, "next", "next.apk"), omit_baseline=True)
        self.assertEqual(2, result.returncode, result.stderr)
        self.assertIn(baseline_path.name, result.stderr)

    def test_baseline_application_id_mismatch_is_rejected(self):
        result, _, _ = self.check(
            metadata(190, "next", "next.apk"), baseline={**BASELINE, "applicationId": "example.other"}
        )
        self.assertEqual(2, result.returncode, result.stderr)
        self.assertIn("applicationId", result.stderr)

    def test_previous_metadata_is_not_accepted_as_baseline(self):
        result, baseline_path, _ = self.check(
            metadata(190, "next", "next.apk"),
            baseline=metadata(189, "0.8.0-alpha151", "flowglass-0.8.0-alpha151.apk"),
        )
        self.assertEqual(2, result.returncode, result.stderr)
        self.assertIn("缺少字段", result.stderr)
        self.assertIn("versionCode", result.stderr)
        self.assertIn(baseline_path.name, result.stderr)

    def test_default_baseline_is_the_repository_file(self):
        repository_baseline = json.loads(
            (CHECK.parents[1] / "release-baseline.json").read_text(encoding="utf-8")
        )
        candidate = metadata(
            repository_baseline["versionCode"] + 1,
            repository_baseline["versionName"] + "-next",
            repository_baseline["apk"].replace(".apk", "-next.apk"),
        )
        with tempfile.TemporaryDirectory() as tmp:
            candidate_path = Path(tmp) / "output-metadata.json"
            candidate_path.write_text(json.dumps(candidate), encoding="utf-8")
            result = subprocess.run(
                [sys.executable, "-B", str(CHECK), str(candidate_path)],
                capture_output=True, text=True, encoding="utf-8", timeout=10,
            )
        self.assertEqual(0, result.returncode, result.stderr)


if __name__ == "__main__":
    unittest.main()
