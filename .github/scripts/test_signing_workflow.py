"""Offline release-boundary regression checks (system Python + python3-yaml)."""
from pathlib import Path
import unittest

import yaml


WORKFLOW = Path(__file__).resolve().parents[1] / 'workflows/build.yml'
MAIN_PUSH = "github.event_name == 'push' && github.ref == 'refs/heads/main'"


class SigningBoundaryTest(unittest.TestCase):
    def setUp(self):
        # BaseLoader constructs only strings and collections (including the literal YAML key `on`).
        self.workflow = yaml.load(WORKFLOW.read_text(), Loader=yaml.BaseLoader)
        self.jobs = self.workflow['jobs']

    def test_minimal_checks_are_unconditional_and_have_no_release_secrets(self):
        self.assertIn('pull_request', self.workflow['on'])
        self.assertNotIn('pull_request_target', self.workflow['on'])
        build = self.jobs['build']
        self.assertNotIn('if', build)
        self.assertNotIn('environment', build)
        self.assertNotIn('secrets', str(build))
        self.assertNotIn('secrets', str(self.workflow.get('env', {})))
        runs = '\n'.join(s.get('run', '') for s in build['steps'] if 'if' not in s)
        self.assertIn(':androidApp:assembleDebug', runs)
        for task in (':engine:testAndroidHostTest', ':androidApp:testDebugUnitTest',
                     ':androidApp:lintRelease'):
            self.assertNotIn(task, runs, '全量检查必须由用户显式选择，不能自动执行')
        self.assertNotIn(':androidApp:assembleRelease', runs)

    def test_full_checks_are_manual_boolean_opt_in(self):
        dispatch = self.workflow['on']['workflow_dispatch'] or {}
        inputs = dispatch.get('inputs', {})
        self.assertIn('full_checks', inputs, '全量入口必须存在且默认关闭')
        self.assertEqual('boolean', inputs['full_checks']['type'])
        self.assertEqual('false', inputs['full_checks']['default'])
        full = "github.event_name == 'workflow_dispatch' && inputs.full_checks == true"
        by_name = {step.get('name'): step for step in self.jobs['build']['steps']}
        for name in ('Cache Robolectric runtime jars', 'Run engine unit tests',
                     'Run Android app unit tests', 'Lint release'):
            self.assertEqual(full, by_name[name]['if'])
            self.assertNotIn('continue-on-error', by_name[name])
        for name in ('Verify test counts', 'Upload unit test reports'):
            self.assertEqual('${{ !cancelled() && ' + full + ' }}', by_name[name]['if'])
            self.assertNotIn('continue-on-error', by_name[name])

    def test_minimal_mode_preserves_main_release_build_and_identity_guards(self):
        by_name = {step.get('name'): step for step in self.jobs['build']['steps']}
        for name in ('Build input for release signer', 'Enforce release version baseline',
                     'Transfer signer input (not for distribution)'):
            self.assertEqual(MAIN_PUSH, by_name[name]['if'])
            self.assertNotIn('full_checks', str(by_name[name]))
            self.assertNotIn('continue-on-error', by_name[name])
        self.assertIn(':androidApp:assembleRelease', by_name['Build input for release signer']['run'])
        self.assertIn('check_release_version.py', by_name['Enforce release version baseline']['run'])
        self.assertIn('release-baseline.json', by_name['Enforce release version baseline']['run'])

    def test_release_secrets_only_in_single_main_signing_step(self):
        secret = 'secrets.FLOWGLASS_'
        sites = [(job, s) for job, j in self.jobs.items() for s in j['steps'] if secret in str(s)]
        self.assertEqual(['sign'], [job for job, _ in sites])
        sign = self.jobs['sign']
        self.assertEqual(MAIN_PUSH, sign['if'])
        self.assertEqual('build', sign['needs'])
        self.assertEqual('release', sign['environment'])
        self.assertEqual({'contents': 'read'}, self.workflow['permissions'])
        self.assertNotIn('write', str(sign.get('permissions', {})))
        for job in self.jobs.values():
            self.assertNotIn(secret, str({k: v for k, v in job.items() if k != 'steps'}))
        self.assertNotIn(secret, str({k: v for k, v in self.workflow.items() if k != 'jobs'}))
        self.assertNotIn('checkout@', str(sign))
        self.assertNotIn('gradle', str(sign).lower())
        self.assertNotIn('cache@', str(sign))

    def test_publish_only_consumes_verified_sign_job_artifact(self):
        publish = self.jobs['publish']
        self.assertEqual(MAIN_PUSH, publish['if'])
        self.assertEqual('sign', publish['needs'])
        self.assertEqual({'contents': 'write'}, publish['permissions'])
        sign_steps = self.jobs['sign']['steps']
        cert = '801316ba3da40cfb6700b3224d13f5ee786c609e3cc2369fa4768b9a5efdaee6'
        verify, = [i for i, s in enumerate(sign_steps) if cert in s.get('run', '')]
        upload, = [i for i, s in enumerate(sign_steps) if 'upload-artifact@' in s.get('uses', '')]
        self.assertLess(verify, upload)
        for s in (sign_steps[verify], sign_steps[upload]):
            self.assertNotIn('continue-on-error', s)
            self.assertNotIn('if', s)
        download, = [s for s in publish['steps'] if 'download-artifact@' in s.get('uses', '')]
        self.assertEqual(sign_steps[upload]['with']['name'], download['with']['name'])
        self.assertNotIn(download['with']['name'], str(self.jobs['build']))
