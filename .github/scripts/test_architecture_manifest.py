"""离线校验架构清单、包索引、文档索引、ID 集合与生成文档防漂移。"""
import json
from pathlib import Path
import shutil
import sys
import tempfile
import unittest


sys.path.insert(0, str(Path(__file__).resolve().parent))
import architecture_manifest as am  # noqa: E402


REPO_ROOT = am.ROOT


def _copy_minimal_repo(tmp: Path) -> None:
    for rel in (
        ".github",
        "AGENTS.md",
        "docs",
        "engine/src",
        "androidApp/src/main/java",
        "androidApp/src/main/assets",
        "androidApp/src/test",
        "androidApp/build.gradle.kts",
        "backdrop/build.gradle.kts",
        "backdrop/src",
        "engine/build.gradle.kts",
        "tools",
    ):
        source = REPO_ROOT / rel
        target = tmp / rel
        if source.is_dir():
            shutil.copytree(
                source,
                target,
                ignore=shutil.ignore_patterns("__pycache__", "*.pyc"),
            )
        elif source.is_file():
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(source, target)


class ArchitectureManifestTest(unittest.TestCase):
    def test_packages_and_entry_points_match_source_tree(self):
        self.assertEqual(am.validate_packages(REPO_ROOT), [])

    def test_docs_readme_indexes_every_markdown_doc(self):
        self.assertEqual(am.validate_docs(REPO_ROOT), [])

    def test_manifest_ids_match_source_declarations(self):
        self.assertEqual(am.validate_source_ids(REPO_ROOT), [])

    def test_generated_architecture_index_is_up_to_date(self):
        self.assertEqual(am.validate_rendered_index(REPO_ROOT), [])

    def test_registries_inventory_sources_exist(self):
        self.assertEqual(am.validate_registries(REPO_ROOT), [])

    def test_temp_drift_detection_catches_stale_manifest(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            _copy_minimal_repo(root)
            self.assertEqual(am.collect_errors(root), [], "临时副本基线应无漂移")

            manifest_path = root / am.MANIFEST_REL
            manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
            removed = manifest["semantic"]["components"].pop(0)
            manifest_path.write_text(
                json.dumps(manifest, ensure_ascii=False, indent=2) + "\n",
                encoding="utf-8",
            )
            errors = am.collect_errors(root)
            self.assertTrue(errors, "清单遗漏组件必须被校验器拦截")
            self.assertTrue(
                any("组件" in error and removed["typeId"] in error for error in errors),
                f"应定位到被遗漏的组件 {removed['typeId']}，实际：{errors}",
            )

            # 恢复清单，改为手改自动生成的索引文档
            manifest["semantic"]["components"].insert(0, removed)
            manifest_path.write_text(
                json.dumps(manifest, ensure_ascii=False, indent=2) + "\n",
                encoding="utf-8",
            )
            index_path = root / am.INDEX_REL
            index_path.write_text(
                index_path.read_text(encoding="utf-8") + "\n手工篡改的行\n",
                encoding="utf-8",
            )
            errors = am.collect_errors(root)
            self.assertTrue(errors, "手改生成文档必须被校验器拦截")
            self.assertTrue(
                any("architecture-index.md" in error and "不一致" in error for error in errors),
                f"应报告生成索引不一致，实际：{errors}",
            )


if __name__ == "__main__":
    unittest.main()
