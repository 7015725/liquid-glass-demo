# 图标系统

## 来源与许可

| 集合 | 版本 | 数量 | 许可 | 主页 |
| --- | --- | --- | --- | --- |
| Tabler Icons | 3.55.0 | 6,898（outline 5,525 + filled 1,373） | MIT | https://tabler.io/icons |
| Lucide | 1.88.0 | 2,181 | ISC | https://lucide.dev |

完整许可证随应用分发在 `androidApp/src/main/assets/icons/licenses/`。
两个集合都允许再分发，但必须保留版权与许可声明；发布时不要移除这些文件。

## 数据格式

```
assets/icons/index.json                 # 元数据：id/set/name/style/category/tags/zh
assets/icons/paths/<set>/<shard>.json   # id -> ["s:<path>", "f:<path>", ...]
assets/icons/licenses/*.txt
```

- `id`：`"tabler:home"`、`"tabler-filled:home"`、`"lucide:cpu"`；
  Tabler 的 outline 与 filled 同名，filled 使用 `tabler-filled:` 前缀避免重复 id；
- `s:` 描边路径，统一 2px 圆头；`f:` 填充路径（Tabler filled 与少量 Lucide 实心节点）；
- `style` 为 `outline` 或 `filled`，选择器默认只显示 outline；
- shard 取图标名首字符（`a-z`/`0-9`，其余 `_`），渲染时只读取需要的 shard，不加载全量路径。

## 持久化

命令图标写入规则文档的 `icon` 字段：

- 内置手绘图标：`"Rocket"`（枚举名）；
- 图标库：`"tabler:rocket"`。

读取时含 `:` 的部分作为 `Cmd.iconId`，否则按 `Ic` 解析。运行记录的 `icon` 字段使用同一规则。
旧版本读到新的图标 ID 会回退到 `Bolt`，不会因为未知字段拒绝导入；导出仍只使用原有的 `icon` 字段。

## 渲染与选择器

- `CommandGlyph(iconId, fallback, color, size)`：优先资产图标，未加载/无 ID 时回退手绘图标；
  命令卡片、列表卡片与运行记录都使用它；
- 选择器支持：全部 / 最近 / 内置 / Tabler / Lucide、分类过滤、名称+标签+中文搜索；
- 默认隐藏 filled；在「全部」或 Tabler 下点「实心」只看填充图标，填充图标右上角有圆点标记；
- 每个图标下方显示中文名或英文名（连字符转为空格，最多两行，超出省略）；
- 最近使用记录在 `icons` SharedPreferences，最多 12 个；
- 中文名覆盖 349 个常用名称（`tools/icons/zh.json`，对应约 710 个条目），其余使用英文名与上游标签搜索；
- 设置 → 开源组件 → Tabler / Lucide 可在应用内查看完整许可证文本。

## 重新生成

```bash
python tools/icons/generate_icons.py
```

脚本会从 npm registry 拉取固定版本、拍平图形、生成索引与分片，并复制许可证。升级图标集时：

1. 修改脚本顶部的版本号；
2. 重新生成并检查 `git diff` 的大小；
3. 在真机上抽查新图标渲染；
4. 更新本文件的版本表。

## 新增/替换图标

- 只新增图标：优先从上游同名图标取，避免风格混用；
- 中文名：在 `tools/icons/zh.json` 中添加 `"name": "中文"`，重新生成；
- 内置手绘图标仍保留在 `Icons.kt`，用于界面与默认命令图标，不参与资产目录。

## 体积与性能

- 索引约 1.7 MB，路径分片合计约 2.2 MB，APK 内压缩后约 1–2 MB；
- 选择器首次打开在 IO 线程解析索引；图标按 shard 懒加载，路径解析在 Default 线程完成，并缓存最近 128 个 `ImageVector`；
- 命令卡片只解析所属 shard，不触发全量索引解析（除非用户打开选择器）。
