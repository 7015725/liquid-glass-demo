# 发布版本基线门禁

`check_release_version.py` 把候选 release APK 的 AGP `output-metadata.json` 与仓库内的可信发布基线 `.github/release-baseline.json` 比较，用于阻断 `versionCode` 回退、`versionName` 复用和 APK 文件名复用。检查不联网、不构建、不签名。

```sh
# 在仓库根目录运行；默认读取 .github/release-baseline.json
python3 .github/scripts/check_release_version.py androidApp/build/outputs/apk/release/output-metadata.json

# 显式指定基线（测试或审计时）
python3 .github/scripts/check_release_version.py --baseline .github/release-baseline.json \
  androidApp/build/outputs/apk/release/output-metadata.json
```

## 基线

`.github/release-baseline.json` 只记录**上一正式发布**（不是测试包、临时签名包或 CI 中间产物）：

```json
{
  "applicationId": "com.flowglass.demo",
  "versionCode": 239,
  "versionName": "0.8.0-alpha201",
  "apk": "flowglass-0.8.0-alpha201.apk"
}
```

当前基线为 `0.8.0-alpha201 / 239`。字段必须齐全，`versionCode` 必须是正 32 位整数，`applicationId`、`versionName`、`apk` 必须是非空文本，`apk` 必须是单个 APK 文件名。

## 判定

候选元数据必须是同一 `applicationId` 的单一 `release` APK，且：

- `versionCode` 严格大于基线；
- `versionName` 与基线不同；
- `outputFile` 与基线不同（忽略大小写）。

退出码 `0` 为通过，`1` 为版本标识复用或回退，`2` 为输入不可用或不可比较（包括基线/候选缺字段、非法值、`applicationId` 不一致、文件缺失）。

## 严格 JSON

基线和候选都按严格 JSON 解析：

- 重复键（例如同一对象写两次 `versionCode`）直接判为不可用，错误信息包含文件和重复键名；
- `NaN`、`Infinity`、`-Infinity` 等非标准常量直接判为不可用；
- `undefined` 等非法字面量按 JSON 语法错误拒绝。

以上情况均返回退出码 `2`，不会被当作通过。

## CI 接线

`.github/workflows/build.yml` 的 `build` job 在 `:androidApp:assembleRelease` 之后、上传 `release-signing-input` 之前运行：

```sh
python3 .github/scripts/check_release_version.py \
  --baseline .github/release-baseline.json \
  androidApp/build/outputs/apk/release/output-metadata.json
```

该步骤只在 `main` push 的正式签名路径运行；非零退出会阻止上传签名输入，从而阻止 `sign`/`publish`。签名后的 APK 与同一份 `output-metadata.json` 一起进入签名产物，`publish` 在上传 `latest` 前断言 APK 文件名与元数据的 `outputFile`/`versionName` 一致。`latest` 是固定发布标签，不使用版本号 tag。

## 基线维护规则

基线只记录**已经正式发布**的版本，不记录测试包或待发布候选。当前基线为 `0.8.0-alpha201 / 239`。

- 每次正式发布后，把 `.github/release-baseline.json` 更新为刚发布的版本；该更新与下一次修改应用版本（`versionCode` / `versionName`）放在**同一个 PR** 中，版本号与基线一起审查合并。
- 更新基线的 PR 必须同时把候选版本提升到刚发布版本之后（例如基线改为 `196` 时，候选至少为 `197`）。不要把基线改成待发布版本自己：`main` push 会在 `assembleRelease` 后立即比较候选与工作树基线，二者相同会被拒绝。
- 每次发布都必须递增 `versionCode`，并更换 `versionName` 与 APK 文件名；不得复用已发布标识。
- 不得把基线指向测试包、临时签名包、CI 中间产物或尚未正式发布的构建；基线变更按普通代码审查合并，不得绕过门禁。

## 边界

检查只覆盖仓库基线与 AGP 元数据，不核验 APK 字节、签名、上传时的重命名或远端发布记录。基线本身的真实性依赖仓库审查和正式发布流程。
