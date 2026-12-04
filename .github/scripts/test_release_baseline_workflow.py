"""Contract tests that the release baseline gate is on the real build/release path."""
import json
from pathlib import Path
import re
import unittest

import yaml


ROOT = Path(__file__).resolve().parents[2]
WORKFLOW = ROOT / '.github/workflows/build.yml'
BASELINE = ROOT / '.github/release-baseline.json'
MAIN_PUSH = "github.event_name == 'push' && github.ref == 'refs/heads/main'"


class ReleaseBaselineGateWorkflowTest(unittest.TestCase):
    def setUp(self):
        # BaseLoader keeps literal YAML scalars, including the `on` key and `if` expressions.
        self.workflow = yaml.load(WORKFLOW.read_text(encoding='utf-8'), Loader=yaml.BaseLoader)
        self.build_steps = self.workflow['jobs']['build']['steps']

    def test_gate_runs_after_assemble_release_and_before_signing_input_upload(self):
        assemble, = [
            i for i, step in enumerate(self.build_steps)
            if ':androidApp:assembleRelease' in step.get('run', '')
        ]
        gate, = [
            i for i, step in enumerate(self.build_steps)
            if 'check_release_version.py' in step.get('run', '')
        ]
        upload, = [
            i for i, step in enumerate(self.build_steps)
            if 'upload-artifact@' in step.get('uses', '')
            and step.get('with', {}).get('name') == 'release-signing-input'
        ]
        self.assertLess(assemble, gate)
        self.assertLess(gate, upload)
        gate_step = self.build_steps[gate]
        self.assertEqual(MAIN_PUSH, gate_step['if'])
        self.assertNotIn('continue-on-error', gate_step)
        self.assertIn('--baseline .github/release-baseline.json', gate_step['run'])
        self.assertIn('androidApp/build/outputs/apk/release/output-metadata.json', gate_step['run'])
        self.assertNotIn('|| true', gate_step['run'])
        self.assertIn('androidApp/build/outputs/apk/release/output-metadata.json',
                      self.build_steps[upload]['with']['path'])

    def test_baseline_is_a_valid_formal_release_behind_the_current_tree(self):
        baseline = json.loads(BASELINE.read_text(encoding='utf-8'))
        self.assertEqual({'applicationId', 'versionCode', 'versionName', 'apk'}, set(baseline))
        self.assertEqual('com.flowglass.demo', baseline['applicationId'])
        self.assertIs(type(baseline['versionCode']), int)
        self.assertGreater(baseline['versionCode'], 0)
        self.assertRegex(baseline['versionName'], r'^\d+\.\d+\.\d+(?:-[0-9A-Za-z.-]+)?$')
        self.assertEqual(f"flowglass-{baseline['versionName']}.apk", baseline['apk'])

        gradle = (ROOT / 'androidApp/build.gradle.kts').read_text(encoding='utf-8')
        code_match = re.search(r'versionCode\s*=\s*(\d+)', gradle)
        name_match = re.search(r'versionName\s*=\s*"([^"]+)"', gradle)
        if code_match is None or name_match is None:
            self.fail('androidApp/build.gradle.kts 缺少 versionCode/versionName')
        current_code = int(code_match.group(1))
        current_name = name_match.group(1)
        self.assertLess(baseline['versionCode'], current_code)
        self.assertNotEqual(baseline['versionName'], current_name)

    def test_checked_metadata_is_verified_again_before_latest_upload(self):
        sign_steps = self.workflow['jobs']['sign']['steps']
        stage, = [
            i for i, step in enumerate(sign_steps)
            if 'cp input/output-metadata.json out/output-metadata.json' in step.get('run', '')
        ]
        upload, = [
            i for i, step in enumerate(sign_steps)
            if 'upload-artifact@' in step.get('uses', '')
        ]
        self.assertLess(stage, upload)
        self.assertIn('out/output-metadata.json', sign_steps[upload]['with']['path'])

        publish_steps = self.workflow['jobs']['publish']['steps']
        verify, = [
            i for i, step in enumerate(publish_steps)
            if 'out/output-metadata.json' in step.get('run', '')
        ]
        release, = [
            i for i, step in enumerate(publish_steps)
            if 'softprops/action-gh-release@' in step.get('uses', '')
        ]
        self.assertLess(verify, release)
        self.assertIn('outputFile', publish_steps[verify]['run'])
        self.assertIn('versionName', publish_steps[verify]['run'])
        self.assertNotIn('secrets', str(publish_steps[verify]))
        # 固定 latest 标签没有版本 tag；版本一致性由 metadata 与 APK 文件名断言保证。
        self.assertEqual('latest', publish_steps[release]['with']['tag_name'])
        self.assertEqual('out/flowglass-*.apk', publish_steps[release]['with']['files'])


if __name__ == '__main__':
    unittest.main()
