"""Run one round of the shipped shell script against local text files only."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


SERVICE = (Path(__file__).resolve().parents[2]
           / 'androidApp/src/main/assets/a11y-keepalive/service.sh')
TARGET = 'org.alpha/.Reader'
OTHER = 'org.beta/.Reader'
NEW = 'org.new/.Reader'

# A named event can replace a file as an independent settings/config writer.
# The second polling interval ends the round; no production loop/body is replaced.
PORTS = r'''
event() {
    [ -d "$FIXTURE/$1" ] || return 0
    printf 'event:%s\n' "$1" >> "$FIXTURE/trace"
    for slot in enabled a11y_keepalive.conf read-mode; do
        [ ! -f "$FIXTURE/$1/$slot" ] || mv "$FIXTURE/$1/$slot" "$FIXTURE/$slot"
    done
}
sleep() {
    case "$1" in
        2) waits=$((waits + 1)); event "wait-$waits" ;;
        5) : ;;
        10) exit 0 ;;
        *) exit 91 ;;
    esac
}
settings() {
    case "$1:$2:$3" in
        get:secure:enabled_accessibility_services)
            mode=$(cat "$FIXTURE/read-mode")
            case "$mode" in
                ok) cat "$FIXTURE/enabled" ;;
                fail) printf 'get:failed\n' >> "$FIXTURE/trace"; return 1 ;;
                silent) printf 'get:silent\n' >> "$FIXTURE/trace" ;;
                diagnostic) printf '%s\n' 'Error: service unavailable' ;;
                ambiguous) printf 'Error: service unavailable\n' >&2; printf '\n' ;;
                edit-after-read) cat "$FIXTURE/enabled"; event after-read ;;
                *) exit 92 ;;
            esac ;;
        put:secure:enabled_accessibility_services)
            printf 'list:%s\n' "$4" >> "$FIXTURE/trace"
            [ ! -f "$FIXTURE/reject-put" ] || return 1
            printf '%s\n' "$4" > "$FIXTURE/enabled"
            puts=$((puts + 1)); event "put-$puts" ;;
        put:secure:accessibility_enabled) printf 'global:%s\n' "$4" >> "$FIXTURE/trace" ;;
        *) exit 93 ;;
    esac
}
pm() { printf 'package:%s\n' "$3"; }
dumpsys() { event inspected; printf 'stopped=false\n'; }
pidof() { return 1; }
appops() { printf 'appops\n' >> "$FIXTURE/trace"; event before-enable; }
'''


class RebindPreservationTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.bin = self.root / 'bin'
        self.bin.mkdir()
        # Never inherit a path containing Android commands, su or device tools.
        for name in ('cat', 'date', 'grep', 'mkdir', 'mv', 'rm', 'tail', 'tr', 'wc'):
            utility = shutil.which(name, path=os.defpath)
            if not utility:
                self.fail(f'Missing host fixture tool: {name}')
            (self.bin / name).symlink_to(utility)
        self.state('enabled', f'{TARGET}:{OTHER}')
        self.state('a11y_keepalive.conf', TARGET)
        self.state('read-mode', 'ok')
        self.state('trace', '')

    def state(self, name, value):
        path = self.root / name
        path.parent.mkdir(exist_ok=True)
        path.write_text(value + '\n', encoding='utf-8')

    def round(self):
        script = SERVICE.read_text(encoding='utf-8')
        self.assertEqual(1, script.count('\nSTATE=/data/adb/flowglass\n'))
        script = script.replace('\nSTATE=/data/adb/flowglass\n', '\nSTATE="$FIXTURE"\n')
        run = subprocess.run(['/bin/sh', '-s'], input=PORTS + script, cwd=self.root,
                             env={'PATH': str(self.bin), 'FIXTURE': str(self.root), 'LC_ALL': 'C'},
                             text=True, capture_output=True, timeout=5)
        stderr = run.stderr
        if (self.root / 'read-mode').read_text() == 'ambiguous\n':
            # Only this fixture deliberately emits a diagnostic on stderr.
            stderr = stderr.replace('Error: service unavailable\n', '')
        self.assertEqual((0, ''), (run.returncode, stderr))
        self.events = (self.root / 'trace').read_text().splitlines()
        self.writes = [x for x in self.events if x.startswith(('list:', 'global:', 'appops'))]
        return (self.root / 'enabled').read_text().rstrip('\n')

    def test_unrelated_addition_during_wait_survives(self):
        self.state('wait-1/enabled', f'{OTHER}:{NEW}')
        final = self.round()
        self.assertIn('event:wait-1', self.events)
        self.assertEqual(f'list:{OTHER}', self.writes[0])
        self.assertCountEqual([OTHER, NEW, TARGET], final.split(':'))

    def test_unrelated_removal_during_wait_survives(self):
        self.state('enabled', f'{OTHER}:{TARGET}:{NEW}')
        self.state('wait-1/enabled', NEW)
        final = self.round()
        self.assertIn('event:wait-1', self.events)
        self.assertEqual(f'list:{OTHER}:{NEW}', self.writes[0])
        self.assertCountEqual([NEW, TARGET], final.split(':'))

    def test_unchecked_target_is_not_added_back(self):
        self.state('wait-1/a11y_keepalive.conf', TARGET + 'Extra')
        final = self.round()
        self.assertIn('event:wait-1', self.events)
        self.assertEqual(OTHER, final)
        self.assertEqual([f'list:{OTHER}'], self.writes)

    def test_failed_read_during_wait_is_not_empty(self):
        self.state('wait-1/enabled', f'{OTHER}:{NEW}')
        self.state('wait-1/read-mode', 'fail')
        final = self.round()
        self.assertIn('get:failed', self.events)
        self.assertEqual(f'{OTHER}:{NEW}', final)
        self.assertEqual([f'list:{OTHER}'], self.writes)

    def test_initial_failed_read_causes_no_write(self):
        self.state('read-mode', 'fail')
        final = self.round()
        self.assertIn('get:failed', self.events)
        self.assertEqual([], self.writes)
        self.assertEqual(f'{TARGET}:{OTHER}', final)

    def test_silent_read_is_not_an_empty_record(self):
        self.state('read-mode', 'silent')
        self.round()
        self.assertIn('get:silent', self.events)
        self.assertEqual([], self.writes)

    def test_diagnostic_text_is_not_a_list(self):
        self.state('read-mode', 'diagnostic')
        self.round()
        self.assertEqual([], self.writes)

    def test_empty_line_with_error_is_not_a_confirmed_empty_list(self):
        self.state('read-mode', 'ambiguous')
        self.round()
        self.assertEqual([], self.writes)

    def test_change_after_read_is_not_overwritten_with_a_prepared_list(self):
        self.state('wait-1/read-mode', 'edit-after-read')
        self.state('after-read/enabled', NEW)
        self.state('after-read/read-mode', 'ok')
        final = self.round()
        self.assertIn('event:after-read', self.events)
        self.assertIn(NEW, final.split(':'))
        self.assertNotIn(OTHER, final.split(':'))

    def test_no_write_if_target_already_restored(self):
        self.state('wait-1/enabled', f'{NEW}:{TARGET}:{OTHER}')
        self.assertEqual(f'{NEW}:{TARGET}:{OTHER}', self.round())
        self.assertEqual([f'list:{OTHER}'], self.writes)

    def test_no_stale_retry_if_restore_does_not_stick(self):
        self.state('put-2/enabled', NEW)
        final = self.round()
        self.assertIn('event:put-2', self.events)
        self.assertEqual(NEW, final)
        self.assertEqual(2, len(self.writes))

    def test_edit_during_inspection_is_not_clobbered_by_first_removal(self):
        self.state('inspected/enabled', f'{NEW}:{TARGET}')
        final = self.round()
        self.assertIn('event:inspected', self.events)
        for entry in [final] + [v[5:] for v in self.writes if v.startswith('list:')]:
            self.assertIn(NEW, entry.split(':'))
            self.assertNotIn(OTHER, entry.split(':'))

    def test_uncheck_during_missing_target_check_has_no_side_effects(self):
        self.state('enabled', OTHER)
        self.state('inspected/a11y_keepalive.conf', '')
        self.round()
        self.assertIn('event:inspected', self.events)
        self.assertEqual([], self.writes)

    def test_rejected_removal_is_not_followed_by_a_restore(self):
        self.state('reject-put', '')
        self.assertEqual(f'{TARGET}:{OTHER}', self.round())
        self.assertEqual([f'list:{OTHER}'], self.writes)

    def test_null_record_is_a_confirmed_empty_list(self):
        # settings get 对从未写入的键返回字面 null；此时仍必须补回勾选的服务。
        self.state('enabled', 'null')
        self.assertEqual(TARGET, self.round())
        self.assertEqual(['appops', f'list:{TARGET}', 'global:1'], self.writes)

    def test_confirmed_empty_record_after_removal_of_sole_target(self):
        self.state('enabled', TARGET)
        self.assertEqual(TARGET, self.round())
        self.assertEqual(['list:', f'list:{TARGET}'], self.writes)

    def test_missing_branch_does_not_replace_independent_edit(self):
        self.state('enabled', OTHER)
        self.state('before-enable/enabled', NEW)
        final = self.round()
        self.assertIn('event:before-enable', self.events)
        self.assertIn(NEW, final.split(':'))
        self.assertNotIn(OTHER, final.split(':'))

    def test_old_config_reader_cannot_reenable_a_second_unchecked_target(self):
        self.state('a11y_keepalive.conf', f'{TARGET}\n{NEW}')
        self.state('wait-1/a11y_keepalive.conf', '')
        self.assertEqual(OTHER, self.round())
        self.assertEqual([f'list:{OTHER}'], self.writes)


if __name__ == '__main__':
    unittest.main()
