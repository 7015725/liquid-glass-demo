#!/usr/bin/env python3
"""Flowglass 架构清单同步与防漂移校验。

单一真源：
- `.github/architecture-packages.json`：人工维护的模块/包职责/入口与映射表清单；
- `.github/architecture-manifest.json`：机器可读清单（`semantic` 由 ArchitectureManifestSyncTest 导出，
  其余结构段由本脚本扫描源码树与 docs/ 生成）；
- `docs/architecture-index.md`：由本脚本从清单确定性渲染，禁止手改。

用法：
    python3 .github/scripts/architecture_manifest.py --check   # 只读校验（CI）
    python3 .github/scripts/architecture_manifest.py --sync    # 刷新结构段 + 重渲染索引
    python3 .github/scripts/architecture_manifest.py --render  # 仅重渲染索引
"""

from __future__ import annotations

import argparse
import copy
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
CONFIG_REL = ".github/architecture-packages.json"
MANIFEST_REL = ".github/architecture-manifest.json"
INDEX_REL = "docs/architecture-index.md"
README_REL = "docs/README.md"
MANIFEST_COMMENT = (
    "由 ArchitectureManifestSyncTest (FLOWGLASS_ARCH_MANIFEST_UPDATE=1) 与 "
    ".github/scripts/architecture_manifest.py --sync 生成，禁止手改。"
)

SCAN_ROOTS = (
    "engine/src/commonMain/kotlin",
    "engine/src/androidMain/kotlin",
    "androidApp/src/main/java",
)

ENCODING_LABELS = {
    "hardcoded": "硬编码",
    "declarative-code": "代码内声明式",
    "softcoded-asset": "JSON 软编码",
}

HOOK_INTENT_LABELS = {
    "OBSERVE": "只读观察",
    "INTERCEPT": "拦截",
}

COMPONENT_GROUPS = (
    ("TRIGGER", "触发器"),
    ("CONDITION", "条件"),
    ("ACTION", "动作"),
    ("BLOCK", "流程块"),
)

HOOK_SOURCE_FILES = {
    "system_server": (
        "androidApp/src/main/java/com/flowglass/demo/xposed/SystemHookCandidates.kt",
    ),
    "com.android.systemui": (
        "androidApp/src/main/java/com/flowglass/demo/xposed/systemui/SystemUiHookCandidates.kt",
    ),
}

BUILTIN_COMPONENT_FILES = (
    "engine/src/commonMain/kotlin/com/flowglass/engine/BuiltInComponents.kt",
    "engine/src/commonMain/kotlin/com/flowglass/engine/BuiltInActions.kt",
    "engine/src/commonMain/kotlin/com/flowglass/engine/BuiltInBlocks.kt",
)

PERMS_FILE = "androidApp/src/main/java/com/flowglass/demo/system/Perms.kt"
UISTYLE_FILE = "androidApp/src/main/java/com/flowglass/demo/ui/UiStyle.kt"
SETTINGS_FILE = "androidApp/src/main/java/com/flowglass/demo/ui/SettingsScreens.kt"


# ---------------------------------------------------------------------------
# IO helpers
# ---------------------------------------------------------------------------


def _read_text(path: Path) -> str:
    with path.open("r", encoding="utf-8", newline=None) as handle:
        return handle.read()


def _write_text_atomic(path: Path, text: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_name(f".{path.name}.tmp")
    with tmp.open("w", encoding="utf-8", newline="\n") as handle:
        handle.write(text)
    tmp.replace(path)


def _read_json(path: Path):
    with path.open("r", encoding="utf-8") as handle:
        return json.load(handle)


def _dump_json(data) -> str:
    return json.dumps(data, ensure_ascii=False, indent=2) + "\n"


# ---------------------------------------------------------------------------
# Structure scanning
# ---------------------------------------------------------------------------


def compute_structure(root: Path, config: dict) -> dict:
    docs_dir = root / "docs"
    doc_files = sorted(
        path.relative_to(root).as_posix() for path in docs_dir.rglob("*.md") if path.is_file()
    ) if docs_dir.is_dir() else []
    non_readme = [doc for doc in doc_files if doc != README_REL]
    return {
        "modules": copy.deepcopy(config.get("modules", [])),
        "packages": copy.deepcopy(config.get("packages", [])),
        "registries": copy.deepcopy(config.get("registries", [])),
        "docs": {
            "total": len(non_readme),
            "files": doc_files,
        },
    }


def scan_package_dirs(root: Path) -> dict[str, str]:
    """Return `relative_dir -> derived_package` for every Kotlin package directory."""
    actual: dict[str, str] = {}
    for rel_root in SCAN_ROOTS:
        base = root / rel_root
        if not base.is_dir():
            continue
        for kt in base.rglob("*.kt"):
            if not kt.is_file():
                continue
            parent_rel = kt.parent.relative_to(root).as_posix()
            if parent_rel == rel_root:
                package = ""
            else:
                package = parent_rel[len(rel_root) + 1:].replace("/", ".")
            actual[parent_rel] = package
    return actual


def _derive_package_from_path(path: str) -> str | None:
    for marker in ("/kotlin/", "/java/"):
        if marker in path:
            return path.split(marker, 1)[1].replace("/", ".")
    return None


def _test_symbols(root: Path) -> tuple[set[str], set[str]]:
    kotlin_tests: set[str] = set()
    for rel_root in ("engine/src", "androidApp/src"):
        base = root / rel_root
        if not base.is_dir():
            continue
        for path in base.rglob("*.kt"):
            if path.is_file() and path.stem.endswith("Test"):
                kotlin_tests.add(path.stem)
    py_tests: set[str] = set()
    scripts = root / ".github" / "scripts"
    if scripts.is_dir():
        py_tests = {path.name for path in scripts.glob("*.py") if path.is_file()}
    return kotlin_tests, py_tests


# ---------------------------------------------------------------------------
# Source ID extraction
# ---------------------------------------------------------------------------


def extract_component_ids(root: Path) -> list[str]:
    const_values: dict[str, str] = {}
    engine_root = root / "engine/src/commonMain/kotlin"
    if engine_root.is_dir():
        const_pattern = re.compile(r'const val ([A-Za-z_]\w*)\s*=\s*"([^"]+)"')
        for kt in engine_root.rglob("*.kt"):
            if kt.is_file():
                for name, value in const_pattern.findall(_read_text(kt)):
                    const_values.setdefault(name, value)
    ids: list[str] = []
    pattern = re.compile(
        r'ComponentMeta\(\s*(?:"([^"]+)"|(?:[A-Za-z_]\w*\.)?([A-Za-z_]\w*))'
    )
    for rel in BUILTIN_COMPONENT_FILES:
        text = _read_text(root / rel)
        for literal, symbol in pattern.findall(text):
            if literal:
                ids.append(literal)
            else:
                ids.append(const_values.get(symbol, f"<unresolved:{symbol}>"))
    return ids


def _hook_labels_in(text: str) -> list[str]:
    return re.findall(r'HookSpec\(\s*label\s*=\s*"([^"]+)"', text)


def extract_hook_labels(root: Path, process: str) -> list[str]:
    labels: list[str] = []
    for rel in HOOK_SOURCE_FILES[process]:
        text = _read_text(root / rel)
        bootstrap_labels: set[str] = set()
        bootstrap_idx = text.find("val bootstrap")
        if bootstrap_idx != -1:
            call_idx = text.find("listOf(", bootstrap_idx)
            if call_idx != -1:
                open_idx = text.find("(", call_idx)
                depth = 0
                end_idx = None
                for index in range(open_idx, len(text)):
                    char = text[index]
                    if char == "(":
                        depth += 1
                    elif char == ")":
                        depth -= 1
                        if depth == 0:
                            end_idx = index
                            break
                if end_idx is not None:
                    bootstrap_labels = set(_hook_labels_in(text[open_idx:end_idx + 1]))
        labels.extend(label for label in _hook_labels_in(text) if label not in bootstrap_labels)
    return labels


def extract_permission_keys(root: Path) -> list[str]:
    text = _read_text(root / PERMS_FILE)
    return re.findall(r'PermItem\(\s*"([^"]+)"', text)


def extract_ui_style_ids(root: Path) -> list[str]:
    text = _read_text(root / UISTYLE_FILE)
    match = re.search(r"enum class UiStyle\b[^{]*\{", text)
    if not match:
        return []
    body = text[match.end():]
    semicolon = body.find(";")
    if semicolon != -1:
        body = body[:semicolon]
    return re.findall(r"^\s*([A-Z][A-Z0-9_]*)\s*\(", body, flags=re.MULTILINE)


def extract_settings_constants(root: Path) -> dict[str, int]:
    text = _read_text(root / SETTINGS_FILE)
    match = re.search(r"object SettingsPage\s*\{", text)
    if not match:
        return {}
    body = text[match.end():]
    end = body.find("\n    fun title")
    if end != -1:
        body = body[:end]
    return {
        name: int(value)
        for name, value in re.findall(r"const val (\w+)\s*=\s*(\d+)", body)
    }


# ---------------------------------------------------------------------------
# Rendering
# ---------------------------------------------------------------------------


def _cell(value) -> str:
    if value is None:
        return "—"
    return str(value).replace("|", "\\|").replace("\n", " ")


def _code(value) -> str:
    return f"`{_cell(value)}`"


def _code_join(values, empty: str = "—") -> str:
    values = [str(value) for value in (values or [])]
    if not values:
        return empty
    return "<br>".join(_code(value) for value in values)


def _yes_no(value) -> str:
    return "是" if bool(value) else "否"


def _component_group(component: dict) -> str:
    kind = component.get("kind")
    if kind == "TRIGGER":
        return "TRIGGER"
    if kind == "CONDITION":
        return "CONDITION"
    if kind == "ACTION" and component.get("block") is not None:
        return "BLOCK"
    return "ACTION"


def render_index(manifest: dict) -> str:
    modules = manifest.get("modules", [])
    packages = manifest.get("packages", [])
    registries = manifest.get("registries", [])
    semantic = manifest.get("semantic", {})
    themes = semantic.get("themes", [])
    components = semantic.get("components", [])
    hooks = semantic.get("hooks", [])
    permissions = semantic.get("permissions", [])
    routes = semantic.get("settingsRoutes", [])

    grouped = {key: [] for key, _ in COMPONENT_GROUPS}
    for component in components:
        grouped[_component_group(component)].append(component)

    hook_process_counts: dict[str, int] = {}
    for hook in hooks:
        process = hook.get("process", "")
        hook_process_counts[process] = hook_process_counts.get(process, 0) + 1

    lines: list[str] = [
        "<!-- 本文件由 .github/scripts/architecture_manifest.py --render 自动生成，禁止手改。 -->",
        "",
        "# Flowglass 架构清单与关联索引",
        "",
        "> **自动生成，禁止手改。** 本文件由 `.github/scripts/architecture_manifest.py --render` "
        "从 `.github/architecture-manifest.json` 确定性渲染；机器可读单一真源是清单 JSON，"
        "人工维护的模块/包职责在 `.github/architecture-packages.json`。源码注册表变化后依次运行 "
        "`ArchitectureManifestSyncTest`（`FLOWGLASS_ARCH_MANIFEST_UPDATE=1`）与 "
        "`architecture_manifest.py --sync`。",
        "",
        f"> **统计**：Gradle 模块 {len(modules)} · 源码包 {len(packages)} · 映射表/注册表 {len(registries)} · "
        f"内置组件 {len(components)}（触发器 {len(grouped['TRIGGER'])} / 条件 {len(grouped['CONDITION'])} / "
        f"动作 {len(grouped['ACTION'])} / 流程块 {len(grouped['BLOCK'])}） · Hook {len(hooks)} · "
        f"权限 {len(permissions)} · 设置路由 {len(routes)} · 主题 {len(themes)}",
        "",
        "## 1. Gradle 模块清单",
        "",
        "| 模块 | 层次 | 只读 | 依赖 | 职责 |",
        "| --- | --- | --- | --- | --- |",
    ]
    for module in modules:
        depends = ", ".join(module.get("dependsOn", [])) or "—"
        lines.append(
            f"| {_code(module.get('gradlePath', ''))} | {_cell(module.get('layer'))} | "
            f"{_yes_no(module.get('readOnly'))} | {_code(depends) if depends != '—' else depends} | "
            f"{_cell(module.get('summary'))} |"
        )

    lines.extend([
        "",
        "## 2. 源码包索引表",
        "",
        "| 模块 | 包路径 | 源码目录 | 层次 | 职责 | 核心入口文件 |",
        "| --- | --- | --- | --- | --- | --- |",
    ])
    for package in packages:
        entries = package.get("entryPoints", [])
        entries_cell = "<br>".join(_code(entry) for entry in entries) if entries else "—"
        lines.append(
            f"| {_code(package.get('module', ''))} | {_code(package.get('package', ''))} | "
            f"{_code(package.get('path', ''))} | {_cell(package.get('layer'))} | "
            f"{_cell(package.get('summary'))} | {entries_cell} |"
        )

    lines.extend([
        "",
        "## 3. 全仓映射表 / 注册表总目录",
        "",
        "| 名称 | 类别 | 编码形态 | 源码 | 防漂移门禁 |",
        "| --- | --- | --- | --- | --- |",
    ])
    for registry in registries:
        encoding = registry.get("encoding", "")
        encoding_label = ENCODING_LABELS.get(encoding, encoding)
        encoding_cell = f"{_code(encoding)}（{_cell(encoding_label)}）"
        sources = [registry.get("source", "")] + list(registry.get("extraSources", []) or [])
        source_cell = _code_join([source for source in sources if source])
        guards = [part.strip() for part in str(registry.get("guard", "")).split("/") if part.strip()]
        guard_cell = "<br>".join(_code(guard) for guard in guards) if guards else "—"
        lines.append(
            f"| {_cell(registry.get('name'))} | {_cell(registry.get('category'))} | {encoding_cell} | "
            f"{source_cell} | {guard_cell} |"
        )

    lines.extend(["", "## 4. 内置组件跨层关联总表", ""])
    for group_key, group_label in COMPONENT_GROUPS:
        group = grouped[group_key]
        lines.extend([
            f"### {group_label}（{len(group)}）",
            "",
            "| typeId | 名称 | 分类 | 执行层 | 权限 | 触发源 | Hook Family | system_server 白名单 | 输出数 |",
            "| --- | --- | --- | --- | --- | --- | --- | --- | --- |",
        ])
        for component in group:
            layers_cell = _code_join(component.get("layers", []))
            perms_cell = _code_join(component.get("permissions", []))
            lines.append(
                f"| {_code(component.get('typeId', ''))} | {_cell(component.get('name'))} | "
                f"{_cell(component.get('category'))} | {layers_cell} | {perms_cell} | "
                f"{_cell(component.get('triggerSource'))} | {_cell(component.get('hookFamily'))} | "
                f"{_yes_no(component.get('systemSideSupported'))} | {component.get('outputCount', 0)} |"
            )
        lines.append("")

    process_summary = " / ".join(
        f"{_code(process)} {count}" for process, count in sorted(hook_process_counts.items())
    )
    lines.extend([
        "## 5. LSPosed 与 SystemUI Hook 清单",
        "",
        f"共 {len(hooks)} 个 Hook（{process_summary or '—'}）；`intent` 区分只读观察与可拦截写入。",
        "",
        "| 进程 | Family | Label | 目标类 # 方法 | 意图 | 拦截白名单 |",
        "| --- | --- | --- | --- | --- | --- |",
    ])
    for hook in hooks:
        intent = hook.get("intent", "")
        intent_cell = HOOK_INTENT_LABELS.get(intent, _cell(intent))
        lines.append(
            f"| {_code(hook.get('process', ''))} | {_cell(hook.get('family'))} | "
            f"{_code(hook.get('label', ''))} | {_code(str(hook.get('className', '')) + '#' + str(hook.get('methodName', '')))} | "
            f"{_cell(intent_cell)} | {_yes_no(hook.get('interceptAllowed'))} |"
        )

    lines.extend([
        "",
        "## 6. 权限目录与组件反向关联表",
        "",
        "| 权限 key | 名称 | 必需 | 引用组件 typeId |",
        "| --- | --- | --- | --- |",
    ])
    for perm in permissions:
        lines.append(
            f"| {_code(perm.get('key', ''))} | {_cell(perm.get('name'))} | "
            f"{_yes_no(perm.get('required'))} | {_code_join(perm.get('usedBy', []))} |"
        )

    route_names = {route.get("id"): route.get("name") for route in routes}
    lines.extend([
        "",
        "## 7. 设置子页路由映射表与主题 UX 分册索引",
        "",
        "### 7.1 设置子页路由",
        "",
        "| ID | 常量名 | 顶栏标题 | 父页面 | 层级 | 进程重建可恢复 |",
        "| --- | --- | --- | --- | --- | --- |",
    ])
    for route in routes:
        parent = route.get("parent")
        if route.get("depth", 0) == 0 or parent == route.get("id"):
            parent_cell = "—（根页）"
        else:
            parent_name = route_names.get(parent)
            parent_cell = f"{parent}（{parent_name}）" if parent_name else _cell(parent)
        lines.append(
            f"| {route.get('id')} | {_code(route.get('name', ''))} | {_cell(route.get('title'))} | "
            f"{_cell(parent_cell)} | {route.get('depth')} | {_yes_no(route.get('restorable'))} |"
        )

    lines.extend([
        "",
        "### 7.2 主题 UX 分册",
        "",
        "| 主题 ID | 名称 | 规范文档 |",
        "| --- | --- | --- |",
    ])
    for theme in themes:
        lines.append(
            f"| {_code(theme.get('id', ''))} | {_cell(theme.get('label'))} | "
            f"{_code(theme.get('specDoc', ''))} |"
        )

    lines.extend([
        "",
        "---",
        "",
        "_本文件无时间戳，输出仅取决于 `.github/architecture-manifest.json`；修改源码后请重新同步，不要手改。_",
        "",
    ])
    return "\n".join(lines)


# ---------------------------------------------------------------------------
# Validators (each returns a list of human-readable errors)
# ---------------------------------------------------------------------------


def _load_config_manifest(root: Path, errors: list[str]) -> tuple[dict | None, dict | None]:
    config = None
    manifest = None
    config_path = root / CONFIG_REL
    manifest_path = root / MANIFEST_REL
    if not config_path.is_file():
        errors.append(f"缺少 {CONFIG_REL}")
    else:
        try:
            config = _read_json(config_path)
        except (OSError, ValueError) as exc:
            errors.append(f"{CONFIG_REL} 无法解析: {exc}")
    if not manifest_path.is_file():
        errors.append(f"缺少 {MANIFEST_REL}")
    else:
        try:
            manifest = _read_json(manifest_path)
        except (OSError, ValueError) as exc:
            errors.append(f"{MANIFEST_REL} 无法解析: {exc}")
    return config, manifest


def validate_packages(root: Path = ROOT) -> list[str]:
    errors: list[str] = []
    config, manifest = _load_config_manifest(root, errors)
    if config is None:
        return errors
    modules = config.get("modules", [])
    module_paths = [module.get("gradlePath") for module in modules]
    if len(set(module_paths)) != len(module_paths):
        errors.append("architecture-packages.json 存在重复的 Gradle 模块")
    for module in modules:
        gradle_path = str(module.get("gradlePath", ""))
        module_dir = root / gradle_path.lstrip(":")
        if not gradle_path.startswith(":") or not (module_dir / "build.gradle.kts").is_file():
            errors.append(f"模块 {gradle_path!r} 缺少目录或 build.gradle.kts")
        if not module.get("summary"):
            errors.append(f"模块 {gradle_path!r} 缺少 summary")
        if not isinstance(module.get("dependsOn"), list):
            errors.append(f"模块 {gradle_path!r} 的 dependsOn 应为数组")

    packages = config.get("packages", [])
    config_paths = [package.get("path") for package in packages]
    if len(set(config_paths)) != len(config_paths):
        errors.append("architecture-packages.json 存在重复的包路径")
    for package in packages:
        path = str(package.get("path", ""))
        package_dir = root / path
        module = package.get("module")
        if module not in module_paths:
            errors.append(f"包 {package.get('package')} 引用了未登记模块 {module!r}")
        if not package_dir.is_dir():
            errors.append(f"登记的包目录不存在: {path}")
        derived = _derive_package_from_path(path)
        if derived is not None and derived != package.get("package"):
            errors.append(f"包 {package.get('package')} 与源码目录推导值 {derived} 不一致: {path}")
        entries = package.get("entryPoints") or []
        if not entries:
            errors.append(f"包 {package.get('package')} 未登记任何核心入口文件")
        for entry in entries:
            if not (package_dir / entry).is_file():
                errors.append(f"包 {package.get('package')} 的核心入口文件不存在: {path}/{entry}")

    actual = scan_package_dirs(root)
    for rel_dir in sorted(set(actual) - set(config_paths)):
        errors.append(f"源码包目录未登记到 architecture-packages.json: {rel_dir}")
    scanned_config_paths = {
        path for path in config_paths
        if any(path == scan_root or path.startswith(scan_root + "/") for scan_root in SCAN_ROOTS)
    }
    for rel_dir in sorted(scanned_config_paths - set(actual)):
        errors.append(f"architecture-packages.json 登记的包目录在扫描范围内不存在: {rel_dir}")

    if manifest is not None:
        expected = compute_structure(root, config)
        for key in ("modules", "packages"):
            if manifest.get(key) != expected[key]:
                errors.append(
                    f"architecture-manifest.json 的 {key} 段与当前配置/源码不一致，请运行 --sync 刷新"
                )
    return errors


def validate_docs(root: Path = ROOT) -> list[str]:
    errors: list[str] = []
    config, manifest = _load_config_manifest(root, errors)
    docs_dir = root / "docs"
    if not docs_dir.is_dir():
        errors.append("缺少 docs/ 目录")
        return errors
    doc_files = sorted(
        path.relative_to(root).as_posix() for path in docs_dir.rglob("*.md") if path.is_file()
    )
    readme_path = root / README_REL
    if not readme_path.is_file():
        errors.append(f"缺少 {README_REL}")
        return errors
    readme = _read_text(readme_path)
    linked: set[str] = set()
    for raw in re.findall(r"\[[^\]]*\]\(([^)]+)\)", readme):
        target = raw.strip()
        if target.startswith("<") and target.endswith(">"):
            target = target[1:-1]
        target = target.split("#", 1)[0].strip()
        if not target or "://" in target or target.startswith(("mailto:", "tel:")):
            continue
        resolved = (docs_dir / target).resolve()
        try:
            rel = resolved.relative_to(root.resolve()).as_posix()
        except ValueError:
            continue
        linked.add(rel)
        if target.endswith(".md") and not resolved.is_file():
            errors.append(f"docs/README.md 存在失效链接: {raw}")
    non_readme = [doc for doc in doc_files if doc != README_REL]
    for doc in non_readme:
        if doc not in linked:
            errors.append(f"docs/README.md 未索引文档: {doc}")
    counts = re.findall(r"共\s*(\d+)\s*篇", readme)
    if not counts:
        errors.append("docs/README.md 未声明文档总数（“共 N 篇”）")
    elif int(counts[0]) != len(non_readme):
        errors.append(
            f"docs/README.md 声明共 {counts[0]} 篇，但 docs/ 实际索引文档数为 {len(non_readme)}"
        )
    if manifest is not None and config is not None:
        expected = compute_structure(root, config)
        if manifest.get("docs") != expected["docs"]:
            errors.append("architecture-manifest.json 的 docs 段与 docs/ 现状不一致，请运行 --sync 刷新")
    return errors


def validate_source_ids(root: Path = ROOT) -> list[str]:
    errors: list[str] = []
    _config, manifest = _load_config_manifest(root, errors)
    if manifest is None:
        return errors
    semantic = manifest.get("semantic")
    if not isinstance(semantic, dict):
        errors.append("architecture-manifest.json 缺少 semantic 对象")
        return errors

    source_components = extract_component_ids(root)
    manifest_components = [item.get("typeId") for item in semantic.get("components", [])]
    if len(manifest_components) != len(set(manifest_components)):
        errors.append("semantic.components 存在重复 typeId")
    for type_id in sorted(set(source_components) - set(manifest_components)):
        errors.append(f"组件源码中有但清单遗漏的 typeId: {type_id}")
    for type_id in sorted(set(manifest_components) - set(source_components)):
        errors.append(f"清单中有但组件源码中不存在的 typeId: {type_id}")

    for process in sorted(set(HOOK_SOURCE_FILES) | {item.get("process") for item in semantic.get("hooks", [])}):
        source_labels = set(extract_hook_labels(root, process)) if process in HOOK_SOURCE_FILES else set()
        manifest_labels = {
            item.get("label") for item in semantic.get("hooks", []) if item.get("process") == process
        }
        for label in sorted(source_labels - manifest_labels):
            errors.append(f"Hook 源码中有但清单遗漏的 {process} Hook: {label}")
        for label in sorted(manifest_labels - source_labels):
            errors.append(f"清单中有但源码中不存在的 {process} Hook: {label}")

    source_perms = set(extract_permission_keys(root))
    manifest_perms = [item.get("key") for item in semantic.get("permissions", [])]
    if len(manifest_perms) != len(set(manifest_perms)):
        errors.append("semantic.permissions 存在重复 key")
    for key in sorted(source_perms - set(manifest_perms)):
        errors.append(f"Perms.kt 中有但清单遗漏的权限 key: {key}")
    for key in sorted(set(manifest_perms) - source_perms):
        errors.append(f"清单中有但 Perms.kt 中不存在的权限 key: {key}")

    source_themes = extract_ui_style_ids(root)
    manifest_themes = [item.get("id") for item in semantic.get("themes", [])]
    if len(manifest_themes) != len(set(manifest_themes)):
        errors.append("semantic.themes 存在重复主题 id")
    for theme_id in sorted(set(source_themes) - set(manifest_themes)):
        errors.append(f"UiStyle 中有但清单遗漏的主题: {theme_id}")
    for theme_id in sorted(set(manifest_themes) - set(source_themes)):
        errors.append(f"清单中有但 UiStyle 中不存在的主题: {theme_id}")
    for theme in semantic.get("themes", []):
        spec_doc = str(theme.get("specDoc", ""))
        if not spec_doc or not (root / spec_doc).is_file():
            errors.append(f"主题 {theme.get('id')} 的规范文档不存在: {spec_doc}")

    source_routes = extract_settings_constants(root)
    if not source_routes:
        errors.append(f"无法从 {SETTINGS_FILE} 提取 SettingsPage 常量")
    manifest_routes = {item.get("name"): item.get("id") for item in semantic.get("settingsRoutes", [])}
    for name, value in sorted(source_routes.items()):
        if name not in manifest_routes:
            errors.append(f"SettingsPage 路由清单遗漏: {name} = {value}")
        elif manifest_routes[name] != value:
            errors.append(f"SettingsPage 路由 {name} 的 ID 不一致: 源码 {value}, 清单 {manifest_routes[name]}")
    for name in sorted(set(manifest_routes) - set(source_routes)):
        errors.append(f"设置路由清单中有但源码中不存在的常量: {name}")
    manifest_route_ids = [item.get("id") for item in semantic.get("settingsRoutes", [])]
    if len(manifest_route_ids) != len(set(manifest_route_ids)):
        errors.append("semantic.settingsRoutes 存在重复 ID")
    return errors


def validate_registries(root: Path = ROOT) -> list[str]:
    errors: list[str] = []
    config, manifest = _load_config_manifest(root, errors)
    if config is None:
        return errors
    kotlin_tests, py_tests = _test_symbols(root)
    registries = config.get("registries", [])
    names = [registry.get("name") for registry in registries]
    if len(names) != len(set(names)):
        errors.append("architecture-packages.json 存在重复的映射表注册项")
    for registry in registries:
        name = registry.get("name", "<未命名>")
        encoding = registry.get("encoding", "")
        if encoding not in ENCODING_LABELS:
            errors.append(f"注册表 {name} 使用了未知编码形态: {encoding!r}")
        source = str(registry.get("source", ""))
        if not source or not (root / source).exists():
            errors.append(f"注册表 {name} 的源码路径不存在: {source}")
        for extra in registry.get("extraSources", []) or []:
            if not (root / extra).exists():
                errors.append(f"注册表 {name} 的补充源码路径不存在: {extra}")
        guard = str(registry.get("guard", ""))
        guard_parts = [part.strip() for part in guard.split("/") if part.strip()]
        if not guard_parts:
            errors.append(f"注册表 {name} 未登记防漂移门禁")
        for part in guard_parts:
            if part.endswith(".py"):
                if part not in py_tests:
                    errors.append(f"注册表 {name} 的 Python 门禁不存在: {part}")
            elif part not in kotlin_tests:
                errors.append(f"注册表 {name} 的 Kotlin 测试门禁不存在: {part}")
    if manifest is not None:
        expected = compute_structure(root, config)
        if manifest.get("registries") != expected["registries"]:
            errors.append("architecture-manifest.json 的 registries 段与配置不一致，请运行 --sync 刷新")
    return errors


def validate_rendered_index(root: Path = ROOT) -> list[str]:
    errors: list[str] = []
    _config, manifest = _load_config_manifest(root, errors)
    if manifest is None:
        return errors
    path = root / INDEX_REL
    if not path.is_file():
        errors.append(f"缺少自动生成的 {INDEX_REL}")
        return errors
    expected = render_index(manifest)
    actual = _read_text(path)
    if actual != expected:
        expected_lines = expected.splitlines()
        actual_lines = actual.splitlines()
        first = None
        for index in range(max(len(expected_lines), len(actual_lines))):
            left = expected_lines[index] if index < len(expected_lines) else "<EOF>"
            right = actual_lines[index] if index < len(actual_lines) else "<EOF>"
            if left != right:
                first = index + 1
                break
        errors.append(
            f"{INDEX_REL} 与自动渲染结果不一致（禁止手改；首个差异在第 {first} 行），"
            "请运行 python3 .github/scripts/architecture_manifest.py --render"
        )
    return errors


def collect_errors(root: Path = ROOT) -> list[str]:
    errors: list[str] = []
    for validator in (
        validate_packages,
        validate_docs,
        validate_source_ids,
        validate_registries,
        validate_rendered_index,
    ):
        errors.extend(validator(root))
    return errors


# ---------------------------------------------------------------------------
# Commands
# ---------------------------------------------------------------------------


def sync(root: Path = ROOT) -> None:
    config = _read_json(root / CONFIG_REL)
    manifest_path = root / MANIFEST_REL
    existing = _read_json(manifest_path) if manifest_path.is_file() else {}
    semantic = existing.get("semantic")
    if not isinstance(semantic, dict):
        semantic = {
            "themes": [],
            "components": [],
            "hooks": [],
            "permissions": [],
            "settingsRoutes": [],
        }
    structure = compute_structure(root, config)
    manifest = {
        "schemaVersion": 1,
        "comment": MANIFEST_COMMENT,
        "modules": structure["modules"],
        "packages": structure["packages"],
        "registries": structure["registries"],
        "docs": structure["docs"],
        "semantic": semantic,
    }
    _write_text_atomic(manifest_path, _dump_json(manifest))
    _write_text_atomic(root / INDEX_REL, render_index(manifest))


def render_only(root: Path = ROOT) -> None:
    manifest = _read_json(root / MANIFEST_REL)
    _write_text_atomic(root / INDEX_REL, render_index(manifest))


def check(root: Path = ROOT) -> list[str]:
    return collect_errors(root)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument("--check", action="store_true", help="只读校验全部架构清单门禁")
    group.add_argument("--sync", action="store_true", help="刷新结构段并重渲染 docs/architecture-index.md")
    group.add_argument("--render", action="store_true", help="仅根据现有清单重渲染索引文档")
    args = parser.parse_args(argv)

    if args.sync:
        sync()
        print(f"已同步 {MANIFEST_REL} 结构段并重渲染 {INDEX_REL}")
        return 0
    if args.render:
        render_only()
        print(f"已重渲染 {INDEX_REL}")
        return 0
    errors = check()
    if errors:
        print(f"架构清单校验失败（{len(errors)} 项）：")
        for error in errors:
            print(f"- {error}")
        return 1
    print("架构清单校验通过：包/入口/文档索引/组件 Hook 权限 主题 路由 ID/渲染一致性均无漂移")
    return 0


if __name__ == "__main__":
    sys.exit(main())
