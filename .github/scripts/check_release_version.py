"""Compare a local AGP release APK metadata file with the trusted release baseline."""
import argparse
from dataclasses import dataclass
import json
from pathlib import Path
import sys


DEFAULT_BASELINE = Path(__file__).resolve().parents[1] / "release-baseline.json"


class DuplicateKeyError(ValueError):
    def __init__(self, key):
        super().__init__(f"重复的 JSON 键 {key!r}")
        self.key = key


def reject_duplicate_keys(pairs):
    seen = set()
    for key, value in pairs:
        if key in seen:
            raise DuplicateKeyError(key)
        seen.add(key)
    return dict(pairs)


def reject_nonstandard_constant(value):
    raise ValueError(f"非标准 JSON 常量 {value}（只接受严格 JSON）")


def read_json(path):
    """Parse strict JSON so malformed/ambiguous metadata cannot become a pass."""
    try:
        text = path.read_text(encoding="utf-8")
    except UnicodeDecodeError as error:
        raise ValueError("不是 UTF-8 文本") from error
    try:
        return json.loads(
            text,
            object_pairs_hook=reject_duplicate_keys,
            parse_constant=reject_nonstandard_constant,
        )
    except DuplicateKeyError as error:
        raise ValueError(str(error)) from error
    except json.JSONDecodeError as error:
        raise ValueError(f"JSON 语法错误：{error}") from error
    except ValueError as error:
        raise ValueError(str(error)) from error


@dataclass(frozen=True)
class ReleaseIdentity:
    application_id: str
    code: int
    name: str
    apk: str


def nonempty_text(value):
    return isinstance(value, str) and bool(value) and value == value.strip() and value.isprintable()


def valid_apk_name(value):
    return (
        nonempty_text(value)
        and len(value) > 4
        and value.lower().endswith(".apk")
        and not any(character in value for character in "/\\:")
    )


def load_identity(path):
    data = read_json(path)
    if not isinstance(data, dict):
        raise ValueError("预期为 AGP APK 元数据对象")
    artifact = data.get("artifactType")
    if data.get("variantName") != "release" or not isinstance(artifact, dict) or artifact.get("type") != "APK":
        raise ValueError("必须是 release APK 元数据")
    package = data.get("applicationId")
    elements = data.get("elements")
    if not nonempty_text(package) or not isinstance(elements, list) or len(elements) != 1:
        raise ValueError("缺少应用标识或不是单一 APK 输出")
    output = elements[0]
    if not isinstance(output, dict):
        raise ValueError("APK 输出格式错误")
    code, name, apk = (output.get(key) for key in ("versionCode", "versionName", "outputFile"))
    if type(code) is not int or not 1 <= code <= 2_147_483_647:
        raise ValueError("versionCode 必须是正 32 位整数")
    if not nonempty_text(name):
        raise ValueError("缺少有效的 versionName")
    if not valid_apk_name(apk):
        raise ValueError("outputFile 必须是单个 APK 文件名，不能是路径")
    return ReleaseIdentity(package, code, name, apk)


def load_baseline(path):
    data = read_json(path)
    if not isinstance(data, dict):
        raise ValueError("预期为发布基线对象")
    missing = [key for key in ("applicationId", "versionCode", "versionName", "apk") if key not in data]
    if missing:
        raise ValueError(f"缺少字段：{', '.join(missing)}")
    package, code, name, apk = (data[key] for key in ("applicationId", "versionCode", "versionName", "apk"))
    if not nonempty_text(package):
        raise ValueError("applicationId 必须是非空文本")
    if type(code) is not int or not 1 <= code <= 2_147_483_647:
        raise ValueError("versionCode 必须是正 32 位整数")
    if not nonempty_text(name):
        raise ValueError("versionName 必须是非空文本")
    if not valid_apk_name(apk):
        raise ValueError("apk 必须是单个 APK 文件名，不能是路径")
    return ReleaseIdentity(package, code, name, apk)


def compare(baseline, candidate):
    problems = []
    if candidate.code <= baseline.code:
        problems.append("候选包 versionCode 必须大于发布基线")
    if candidate.name == baseline.name:
        problems.append("候选包 versionName 与发布基线重复")
    if candidate.apk.casefold() == baseline.apk.casefold():
        problems.append("候选包 outputFile 与发布基线重复")
    return problems


def report_load_error(label, path, error):
    if isinstance(error, OSError):
        # OSError already names the path it failed to read.
        print(f"{label}无效：{error}", file=sys.stderr)
    else:
        print(f"{label}无效（{path}）：{error}", file=sys.stderr)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("candidate", type=Path, help="candidate release output-metadata.json")
    parser.add_argument(
        "--baseline",
        type=Path,
        default=DEFAULT_BASELINE,
        help="trusted release baseline (default: .github/release-baseline.json)",
    )
    args = parser.parse_args(argv)

    try:
        baseline = load_baseline(args.baseline)
    except (OSError, ValueError) as error:
        report_load_error("发布基线", args.baseline, error)
        return 2
    try:
        candidate = load_identity(args.candidate)
    except (OSError, ValueError) as error:
        report_load_error("候选包元数据", args.candidate, error)
        return 2

    if baseline.application_id != candidate.application_id:
        print(
            f"候选包元数据无效：applicationId 与发布基线不同"
            f"（{candidate.application_id} != {baseline.application_id}）",
            file=sys.stderr,
        )
        return 2
    problems = compare(baseline, candidate)
    if problems:
        for problem in problems:
            print(problem, file=sys.stderr)
        return 1
    print(f"发布基线检查通过：{candidate.code} / {candidate.name}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
