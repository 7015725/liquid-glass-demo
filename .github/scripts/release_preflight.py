#!/usr/bin/env python3
"""一条命令完成发布前门禁：版本基线、APK 文件名、证书、包名版本、对齐。

fail-closed：输入无法解析、命令输出为空或异常、工具缺失都会非零退出，绝不跳过。
"""
import argparse
from dataclasses import dataclass
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys


sys.path.insert(0, str(Path(__file__).resolve().parent))
import check_release_version as crv  # noqa: E402


EXIT_OK = 0
EXIT_CHECK_FAILED = 1
EXIT_USAGE = 2
TOOL_NAMES = ("apksigner", "aapt2", "zipalign")
COMMAND_TIMEOUT_SECONDS = 120

_DIGEST_LINE = re.compile(
    # build-tools 37.0.0 prints `V3.0 Signer: certificate SHA-256 digest: ...`; older tools print
    # `Signer #1 certificate SHA-256 digest: ...`. Both prefixes must be accepted, or every real
    # production APK fails the certificate check.
    r"^(?:V\d+(?:\.\d+)?\s+Signer:\s*|Signer\s+#\d+\s+)?certificate\s+SHA-256\s+digest:\s*(\S+)\s*$",
    re.MULTILINE | re.IGNORECASE,
)
_PACKAGE_LINE = re.compile(r"^package:\s+name=(['\"])(?P<package>.*?)\1(?:\s|$)")
_ATTRIBUTE = re.compile(r"(?P<key>[A-Za-z][A-Za-z0-9]*)=(?P<quote>['\"])(?P<value>.*?)(?P=quote)")


class ToolNotFoundError(RuntimeError):
    """必需的 Android 构建工具既不在 SDK 也不在 PATH 中。"""


@dataclass(frozen=True)
class Badging:
    package: str
    version_code: int
    version_name: str


@dataclass
class CheckOutcome:
    name: str
    ok: bool
    detail: str


@dataclass
class PreflightResult:
    exit_code: int
    checks: list
    identity: object = None
    error: str = None


def normalize_cert_digest(value):
    """归一化 SHA-256 指纹：去空白/冒号并转小写；格式不对直接报错。"""
    if not isinstance(value, str):
        raise ValueError("证书指纹必须是文本")
    normalized = re.sub(r"[\s:]+", "", value).lower()
    if len(normalized) != 64 or any(character not in "0123456789abcdef" for character in normalized):
        raise ValueError(f"证书 SHA-256 指纹格式无效：{value!r}")
    return normalized


def parse_apksigner_digests(output):
    """解析 `apksigner verify --print-certs` 的 SHA-256 指纹；空输出不当作通过。"""
    if not isinstance(output, str) or not output.strip():
        raise ValueError("apksigner 输出为空，无法确认签名证书")
    digests = [normalize_cert_digest(match.group(1)) for match in _DIGEST_LINE.finditer(output)]
    if not digests:
        raise ValueError("apksigner 输出中没有 certificate SHA-256 digest")
    return digests


def parse_badging(output):
    """解析 `aapt2 dump badging` 的 package/versionCode/versionName；缺一即报错。"""
    if not isinstance(output, str) or not output.strip():
        raise ValueError("aapt2 badging 输出为空")
    first_line = next((line for line in output.splitlines() if line.strip()), "")
    match = _PACKAGE_LINE.match(first_line.strip())
    if match is None:
        raise ValueError("aapt2 badging 输出缺少 package 行")
    package = match.group("package").strip()
    if not package or not package.isprintable():
        raise ValueError("aapt2 badging 的 package 为空或不可打印")

    attributes = {}
    for item in _ATTRIBUTE.finditer(first_line):
        attributes[item.group("key")] = item.group("value")

    code_text = attributes.get("versionCode")
    name = attributes.get("versionName")
    if code_text is None:
        raise ValueError("aapt2 badging 缺少 versionCode")
    if not re.fullmatch(r"\d+", code_text):
        raise ValueError(f"aapt2 badging 的 versionCode 不是整数：{code_text!r}")
    code = int(code_text)
    if not 1 <= code <= 2_147_483_647:
        raise ValueError(f"aapt2 badging 的 versionCode 超出 32 位正整数范围：{code}")
    if name is None:
        raise ValueError("aapt2 badging 缺少 versionName")
    if not crv.nonempty_text(name):
        raise ValueError("aapt2 badging 的 versionName 为空或不可打印")
    return Badging(package, code, name)


def _version_key(name):
    return tuple(int(part) for part in re.findall(r"\d+", name))


def _is_executable(path):
    return path.is_file() and os.access(path, os.X_OK)


def resolve_tool(name, override=None, android_home=None, search_path=None):
    """按 显式覆盖 → $ANDROID_HOME/build-tools/<最高版本> → PATH 的顺序找工具。"""
    if override:
        candidate = Path(override)
        if _is_executable(candidate):
            return candidate
        raise ToolNotFoundError(f"指定的 {name} 路径不可执行：{override}")

    if android_home:
        build_tools = Path(android_home) / "build-tools"
        if build_tools.is_dir():
            versions = sorted(
                (entry for entry in build_tools.iterdir() if entry.is_dir()),
                key=lambda entry: (_version_key(entry.name), entry.name),
                reverse=True,
            )
            for version_dir in versions:
                candidate = version_dir / name
                if _is_executable(candidate):
                    return candidate

    if search_path:
        found = shutil.which(name, path=search_path)
        if found:
            return Path(found)
    raise ToolNotFoundError(f"{name}：$ANDROID_HOME/build-tools/<version>/ 与 PATH 中均未找到")


def _command_text(process):
    parts = []
    if process.stdout and process.stdout.strip():
        parts.append(process.stdout.strip())
    if process.stderr and process.stderr.strip():
        parts.append(process.stderr.strip())
    return " | ".join(parts)[:2000] or "（无输出）"


def _run_command(runner, argv):
    try:
        return runner(
            argv,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=COMMAND_TIMEOUT_SECONDS,
        ), None
    except subprocess.TimeoutExpired:
        return None, f"命令超时（{COMMAND_TIMEOUT_SECONDS}s）：{' '.join(argv)}"
    except OSError as error:
        return None, f"无法执行 {' '.join(argv)}：{error}"


def _load_error(label, path, error):
    if isinstance(error, OSError):
        return f"{label}无效：{error}"
    return f"{label}无效（{path}）：{error}"


def run_preflight(*, apk, metadata, baseline, expected_cert, allow_input_key=False,
                  tool_paths=None, env=None, runner=None, out=None, err=None):
    """执行全部预检，返回带已执行检查项列表的结果；调用方负责按 exit_code 退出。"""
    out = sys.stdout if out is None else out
    err = sys.stderr if err is None else err
    env = os.environ if env is None else env
    runner = subprocess.run if runner is None else runner
    tool_paths = {} if tool_paths is None else tool_paths

    expected_digest = None
    if not allow_input_key:
        try:
            expected_digest = normalize_cert_digest(expected_cert)
        except ValueError as error:
            print(f"--expected-cert 无效：{error}", file=err)
            return PreflightResult(EXIT_USAGE, [], error=str(error))

    resolved = {}
    missing = []
    for name in TOOL_NAMES:
        try:
            resolved[name] = resolve_tool(
                name,
                override=tool_paths.get(name),
                android_home=env.get("ANDROID_HOME") or env.get("ANDROID_SDK_ROOT"),
                search_path=env.get("PATH", ""),
            )
        except ToolNotFoundError as error:
            missing.append((name, str(error)))
    if missing:
        print("缺少必需工具，发布预检无法进行（不会跳过）：", file=err)
        for name, message in missing:
            print(f"  - {name}：{message}", file=err)
        print(
            "修复：安装 Android SDK build-tools（例如 sdkmanager \"build-tools;37.0.0\"），"
            "确认 ANDROID_HOME 指向 SDK，或用 --apksigner/--aapt2/--zipalign 显式指定可执行文件路径。",
            file=err,
        )
        return PreflightResult(EXIT_USAGE, [], error="缺少必需工具")

    try:
        baseline_identity = crv.load_baseline(Path(baseline))
    except (OSError, ValueError) as error:
        print(_load_error("发布基线", Path(baseline), error), file=err)
        return PreflightResult(EXIT_USAGE, [], error=str(error))
    try:
        candidate = crv.load_identity(Path(metadata))
    except (OSError, ValueError) as error:
        print(_load_error("候选包元数据", Path(metadata), error), file=err)
        return PreflightResult(EXIT_USAGE, [], error=str(error))

    if baseline_identity.application_id != candidate.application_id:
        print(
            "候选包元数据无效：applicationId 与发布基线不同"
            f"（{candidate.application_id} != {baseline_identity.application_id}）",
            file=err,
        )
        return PreflightResult(EXIT_USAGE, [], error="applicationId 不一致")

    if allow_input_key:
        for line in (
            "!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!",
            "!!! NOT FOR DISTRIBUTION：使用了 --allow-input-key !!!",
            "!!! 仅校验 APK 已签名且只有一个签名者；不比对发布证书指纹。",
            "!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!",
        ):
            print(line, file=out)

    checks = []

    def record(name, ok, detail):
        checks.append(CheckOutcome(name, ok, detail))
        print(f"[{'OK' if ok else 'FAIL'}] {name}：{detail}", file=out if ok else err)

    problems = crv.compare(baseline_identity, candidate)
    if problems:
        record("版本基线", False, "；".join(problems))
    else:
        record("版本基线", True, f"{candidate.code} / {candidate.name}")

    apk_path = Path(apk)
    if apk_path.name != candidate.apk:
        record(
            "APK 文件名",
            False,
            f"{apk_path.name!r} 与 metadata outputFile {candidate.apk!r} 不一致",
        )
    elif not apk_path.is_file():
        record("APK 文件名", False, f"APK 不存在：{apk_path}")
    else:
        record("APK 文件名", True, apk_path.name)

    process, exec_error = _run_command(
        runner, [str(resolved["apksigner"]), "verify", "--print-certs", str(apk_path)]
    )
    if exec_error:
        record("签名证书", False, exec_error)
    elif process.returncode != 0:
        record("签名证书", False, f"apksigner verify 退出码 {process.returncode}：{_command_text(process)}")
    else:
        try:
            digests = parse_apksigner_digests(process.stdout)
        except ValueError as error:
            record("签名证书", False, str(error))
        else:
            if len(digests) != 1:
                record("签名证书", False, f"期望只有一个签名者，实际解析到 {len(digests)} 个签名证书")
            elif allow_input_key:
                record("签名证书", True, "已签名且只有一个签名者（输入密钥，未比对发布指纹）")
            elif digests[0] == expected_digest:
                record("签名证书", True, f"SHA-256 {digests[0]}")
            else:
                record("签名证书", False, f"证书 SHA-256 {digests[0]} 不等于期望 {expected_digest}")

    process, exec_error = _run_command(
        runner, [str(resolved["aapt2"]), "dump", "badging", str(apk_path)]
    )
    if exec_error:
        record("包名与版本", False, exec_error)
    elif process.returncode != 0:
        record("包名与版本", False, f"aapt2 dump badging 退出码 {process.returncode}：{_command_text(process)}")
    else:
        try:
            badging = parse_badging(process.stdout)
        except ValueError as error:
            record("包名与版本", False, str(error))
        else:
            mismatches = []
            if badging.package != candidate.application_id:
                mismatches.append(
                    f"package {badging.package!r} != applicationId {candidate.application_id!r}"
                )
            if badging.version_code != candidate.code:
                mismatches.append(f"versionCode {badging.version_code} != metadata {candidate.code}")
            if badging.version_name != candidate.name:
                mismatches.append(
                    f"versionName {badging.version_name!r} != metadata {candidate.name!r}"
                )
            if mismatches:
                record("包名与版本", False, "；".join(mismatches))
            else:
                record(
                    "包名与版本",
                    True,
                    f"{badging.package} {badging.version_code} / {badging.version_name}",
                )

    # zipalign 成功时静默且退出码为 0，因此以退出码作为唯一成功信号。
    process, exec_error = _run_command(
        runner, [str(resolved["zipalign"]), "-c", "-P", "16", "4", str(apk_path)]
    )
    if exec_error:
        record("对齐", False, exec_error)
    elif process.returncode != 0:
        record(
            "对齐",
            False,
            f"zipalign -c -P 16 4 退出码 {process.returncode}：{_command_text(process)}",
        )
    else:
        record("对齐", True, "zipalign -c -P 16 4 通过")

    if not checks:
        print("发布预检失败：没有执行任何检查项", file=err)
        return PreflightResult(EXIT_USAGE, checks, candidate, "没有执行任何检查项")
    failed = [check for check in checks if not check.ok]
    if failed:
        print(f"发布预检失败：{len(failed)} 项未通过", file=err)
        return PreflightResult(EXIT_CHECK_FAILED, checks, candidate)
    print(f"发布预检通过：{candidate.code} / {candidate.name}", file=out)
    return PreflightResult(EXIT_OK, checks, candidate)


def build_parser():
    parser = argparse.ArgumentParser(
        description=__doc__,
        formatter_class=argparse.RawDescriptionHelpFormatter,
    )
    parser.add_argument("--apk", required=True, type=Path, help="待发布 APK 路径")
    parser.add_argument("--metadata", required=True, type=Path, help="AGP output-metadata.json")
    parser.add_argument("--baseline", required=True, type=Path, help=".github/release-baseline.json")
    parser.add_argument(
        "--expected-cert",
        required=True,
        help="发布证书 SHA-256 指纹（大小写、冒号均可）",
    )
    parser.add_argument(
        "--allow-input-key",
        action="store_true",
        help="接受一次性输入密钥（NOT FOR DISTRIBUTION）：只校验已签名且单一签名者",
    )
    parser.add_argument("--apksigner", type=Path, help="apksigner 可执行文件（默认查 SDK/PATH）")
    parser.add_argument("--aapt2", type=Path, help="aapt2 可执行文件（默认查 SDK/PATH）")
    parser.add_argument("--zipalign", type=Path, help="zipalign 可执行文件（默认查 SDK/PATH）")
    return parser


def main(argv=None):
    args = build_parser().parse_args(argv)
    result = run_preflight(
        apk=args.apk,
        metadata=args.metadata,
        baseline=args.baseline,
        expected_cert=args.expected_cert,
        allow_input_key=args.allow_input_key,
        tool_paths={
            "apksigner": args.apksigner,
            "aapt2": args.aapt2,
            "zipalign": args.zipalign,
        },
    )
    return result.exit_code


if __name__ == "__main__":
    sys.exit(main())
