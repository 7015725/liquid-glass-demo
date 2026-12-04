"""The permissions users see must match what the release actually does."""
import pathlib
import unittest
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parents[2]


class UserDisclosureTest(unittest.TestCase):
    def test_script_guides_do_not_promise_a_sandbox(self):
        script = (ROOT / 'docs/javascript-script-action.md').read_text(encoding='utf-8')
        variables = (ROOT / 'docs/variables.md').read_text(encoding='utf-8')
        for guide in (script, variables):
            self.assertNotIn('Rhino 沙箱', guide)
            self.assertIn('无沙箱', guide)
        self.assertNotIn('脚本无法访问', script)
        self.assertNotIn('initSafeStandardObjects()', script)
        self.assertIn('本应用', script)
        self.assertIn('权限', script)
        self.assertIn('不会运行脚本', script)

    def test_android_accessibility_disclosure_describes_real_actions(self):
        res = ROOT / 'androidApp/src/main/res'
        attrs = ET.parse(res / 'xml/accessibility_config.xml').getroot().attrib
        ref = attrs['{http://schemas.android.com/apk/res/android}description']
        self.assertTrue(ref.startswith('@string/'))
        text = ET.parse(res / 'values/strings.xml').getroot().findtext(
            "string[@name='%s']" % ref.removeprefix('@string/'))
        # Both XML inputs are tracked repository resources, not files accepted from users.
        if text is None:
            self.fail('The configured accessibility description must exist')
        self.assertNotIn('不做任何操作', text)
        self.assertIn('前台', text)
        self.assertIn('输入', text)
        self.assertIn('配置', text)
        self.assertIn('触发系统截屏', text)
        self.assertIn('锁屏', text)
        # A checked keep-alive target may be re-enabled after the system switch is turned off.
        self.assertIn('取消勾选', text)
        self.assertIn('保活', text)
