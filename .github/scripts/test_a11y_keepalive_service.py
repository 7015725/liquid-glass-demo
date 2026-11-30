"""Run polling rounds of the shipped keep-alive script against local text fixtures."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

SERVICE = (Path(__file__).resolve().parents[2]
           / 'androidApp/src/main/assets/a11y-keepalive/service.sh')
TARGET = 'org.alpha/.Reader'

# Android commands become text-file readers/writers; kill/kill -0 stay real so the
# stale-PID lock is exercised against real processes. $ROUNDS polling intervals end
# the round; no production loop/body is replaced.
PORTS = r'''
event() {
    [ -d "$FIXTURE/$1" ] || return 0
    printf 'event:%s\n' "$1" >> "$FIXTURE/trace"
    for slot in enabled a11y_keepalive.conf read-mode pm-mode; do
        [ ! -f "$FIXTURE/$1/$slot" ] || mv "$FIXTURE/$1/$slot" "$FIXTURE/$slot"
    done
}
sleep() {
    case "$1" in
        2) : ;;
        5) : ;;
        10)
            rounds=$((rounds + 1))
            event "round-$rounds"
            [ "$rounds" -lt "${ROUNDS:-1}" ] && return 0
            exit 0 ;;
        *) exit 91 ;;
    esac
}
settings() {
    case "$1:$2:$3" in
        get:secure:enabled_accessibility_services) cat "$FIXTURE/enabled" ;;
        put:secure:enabled_accessibility_services)
            printf 'list:%s\n' "$4" >> "$FIXTURE/trace"
            printf '%s\n' "$4" > "$FIXTURE/enabled" ;;
        put:secure:accessibility_enabled) printf 'global:%s\n' "$4" >> "$FIXTURE/trace" ;;
        *) exit 93 ;;
    esac
}
pm() {
    [ "$(cat "$FIXTURE/pm-mode" 2>/dev/null)" != missing ] || return 0
    printf 'package:%s\n' "$3"
}
dumpsys() { printf 'stopped=false\n'; }
pidof() { return 1; }
appops() { printf 'appops\n' >> "$FIXTURE/trace"; }
'''


class ServiceFixture(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.bin = self.root / 'bin'
        self.bin.mkdir()
        # Never inherit a path containing Android commands, su or device tools.
        for name in ('cat', 'date', 'grep', 'mkdir', 'mv', 'rm', 'sleep', 'tail', 'tr', 'wc'):
            utility = shutil.which(name, path=os.defpath)
            if not utility:
                self.fail(f'Missing host fixture tool: {name}')
            (self.bin / name).symlink_to(utility)
        self.state('enabled', '')
        self.state('a11y_keepalive.conf', TARGET)
        self.state('pm-mode', 'present')
        self.state('trace', '')

    def state(self, name, value):
        path = self.root / name
        path.parent.mkdir(exist_ok=True)
        path.write_text(value + '\n', encoding='utf-8')

    def round(self, rounds=1):
        script = SERVICE.read_text(encoding='utf-8')
        self.assertEqual(1, script.count('\nSTATE=/data/adb/flowglass\n'))
        script = script.replace('\nSTATE=/data/adb/flowglass\n', '\nSTATE="$FIXTURE"\n')
        run = subprocess.run(
            ['/bin/sh', '-s'], input=PORTS + script, cwd=self.root,
            env={'PATH': str(self.bin), 'FIXTURE': str(self.root), 'LC_ALL': 'C',
                 'ROUNDS': str(rounds)},
            text=True, capture_output=True, timeout=20,
        )
        self.assertEqual((0, ''), (run.returncode, run.stderr))
        return (self.root / 'enabled').read_text().rstrip('\n')


class KeepAliveServiceTest(ServiceFixture):
    def test_live_pid_from_another_program_does_not_block_startup(self):
        # A recycled PID in the lock file is not this module's watchdog. Trusting `kill -0`
        # alone makes the new script exit while the old/unrelated process keeps the PID.
        sleeper = subprocess.Popen(['sleep', '30'])
        self.addCleanup(sleeper.wait)
        self.addCleanup(sleeper.terminate)
        self.state('a11y_keepalive.pid', str(sleeper.pid))
        self.round()
        log_path = self.root / 'a11y_keepalive.log'
        log = log_path.read_text(encoding='utf-8') if log_path.exists() else ''
        self.assertIn('started', log)
        self.assertIsNone(sleeper.poll(), 'the unrelated process must not be signalled')

    def test_matching_live_instance_keeps_the_single_instance_lock(self):
        # The identity check must still accept a real module instance, otherwise every start
        # would spawn a second polling loop.
        script = self.root / 'service.sh'
        script.write_text('#!/bin/sh\nwhile :; do sleep 1; done\n', encoding='utf-8')
        instance = subprocess.Popen(['/bin/sh', str(script)])
        self.addCleanup(instance.wait)
        self.addCleanup(instance.terminate)
        self.state('a11y_keepalive.pid', str(instance.pid))
        self.round()
        log_path = self.root / 'a11y_keepalive.log'
        log = log_path.read_text(encoding='utf-8') if log_path.exists() else ''
        self.assertNotIn('started', log)
        self.assertIsNone(instance.poll(), 'the live module instance must be left alone')

    def test_missing_package_log_never_exceeds_the_documented_limit(self):
        # An uninstalled checked target logs every round; trimming only on changed=1 lets
        # the file grow past the 200-line contract.
        self.state('pm-mode', 'missing')
        self.state('a11y_keepalive.log', ''.join(f'old-{i}\n' for i in range(200)))
        self.round(rounds=3)
        log = (self.root / 'a11y_keepalive.log').read_text(encoding='utf-8')
        lines = log.splitlines()
        self.assertLessEqual(len(lines), 200, f'log grew to {len(lines)} lines')
        self.assertTrue(any('missing package' in line for line in lines))

    def test_missing_package_is_enabled_again_once_it_returns(self):
        self.state('pm-mode', 'missing')
        self.state('round-1/pm-mode', 'present')
        final = self.round(rounds=2)
        self.assertIn(TARGET, final.split(':'))
        log = (self.root / 'a11y_keepalive.log').read_text(encoding='utf-8')
        self.assertIn(f'enable {TARGET}', log)


if __name__ == '__main__':
    unittest.main()
