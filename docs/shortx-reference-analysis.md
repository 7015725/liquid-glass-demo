# ShortX 触发器 → 条件 → 动作链路：对 FlowGlass 的参考分析

> 参考材料：`ShortX_触发器到条件到动作全流程.md`（对 `tornaco.apps.shortx` 2.0 的静态分析，未运行）。
> 对照代码：本仓库当前实现（0.8.0-alpha180）。
> 本文只做语义与架构对照；文中 ShortX 结论均来自参考材料，不代表本仓库的逆向结论。
>
> **2026-12-06 实施更新**：P0-1（条件 ALL/ANY/NONE）、P0-2（拒绝 CUSTOM/atLeast/tree）、
> P0-3（未知动作失败 + 导入校验）已落地；P1-1（系统侧 onError）、P1-3（IF 单次求值）、
> P2-2（空动作预筛）也已处理。条件级反转暂以集合级 `NONE` 覆盖；脚本进程隔离和防抖配置化
> 仍留作后续。下文保留原始分析，作为决策记录；对应的“建议”段落已由实现取代。

## 一句话结论

ShortX 值得借鉴的不是 99/57/209 的数量，而是**阶段契约、失败语义和“完成 ≠ 成功”的显式建模**。
FlowGlass 的触发匹配、变量类型和取消安全已经比 ShortX 更严谨；真正需要补的是：

1. `conditionMatch` 是“只校验、不执行”的死字段；
2. 未知动作会被记为 `SKIPPED`，整次运行仍可能显示成功；
3. `CUSTOM/atLeast/tree` 只存在于模型和校验器，运行时并未实现；
4. 系统侧执行器是第二套动作解释器，和 App 侧在 `onError`、嵌套块、超时上不一致。

## 一、阶段映射

| 阶段 | ShortX | FlowGlass 当前实现 |
| --- | --- | --- |
| 事件产生 | 统一 `Fact` + protobuf `Any` | `TriggerEvent` + 类型化 `RuleComponent`，按 source 分发 |
| 触发匹配 | 规则内 Fact 列表按 OR，首个命中 | `ANY` / `ALL` + 窗口；`CUSTOM` 未执行 |
| 实例/冲突 | 实例 ID + 冲突策略，在条件之前 | `RunMode`（DROP/QUEUE/RESTART/PARALLEL），在条件之后 |
| 条件 | 57 个 handler，ALL/ANY/NONE/MVEL，未知条件被过滤 | 9 个固定条件；顶层实际永远 ALL；未知条件 fail-closed |
| 动作 | 196 槽 Actor，类型注册表，三态结果 | 28 个动作 + 7 个块，顺序执行，`OnError` |
| 收尾 | Job 完成回调、上下文清理 | `RunLog`/`Trace`、变量回写、协作取消 |

FlowGlass 没有复制 ShortX 的 `Any`/Actor 注册表，这是合适的：当前组件类型是稳定字符串，
`ComponentRegistry` 已经承担了“按类型找实现”的职责，不需要再引入一层 protobuf 解包。

## 二、FlowGlass 已经更严谨的地方

### 1. 触发器不是简单 OR

ShortX 的规则 Fact 列表是“任一命中”，多个事件不能表达 AND。FlowGlass 的
`Rule.triggerMatch` 支持 `ANY` / `ALL`，`ALL` 还区分状态型与事件型触发器：

- 状态型触发器按命中时刻的当前状态判断；
- 事件型触发器要求窗口内都发生过；
- 窗口从事件发生时刻计算，补投/处理时刻不参与。

见 `docs/trigger-matching-and-repeat.md`、`engine/src/commonMain/kotlin/com/flowglass/engine/trigger/TriggerDispatcher.kt`。

### 2. 未知条件 fail-closed

`Conditions.evaluateDetailed` 的 `else` 分支返回 `false` 和“未知条件”，而不是像 ShortX 那样
过滤掉后让 `ALL` 空集变成 `true`。这避免了“写错一个条件反而更容易触发”。
见 `engine/src/commonMain/kotlin/com/flowglass/engine/Conditions.kt:136`。

### 3. 变量不是纯字符串上下文

FlowGlass 的变量有类型（整数、布尔、文本、三类列表），有 `global.` / `rule.` / `run.` / `event.`
命名空间，展开是单遍的，未知名字保持字面量；Shell 和 URL 参数还有各自的转义策略。
这比 ShortX 的 `contextData<String,String>` 更安全，也避免了 `{id}` 命中单词内部的子串问题。
见 `Variables.kt`、`ParamTemplate.kt`、`docs/variables.md`。

### 4. 取消不会写半成品变量

`RuleExecutor.run` 在 `CancellationException` 分支直接重新抛出，尚未执行到
`sink.persist(...)`。这与“完成 ≠ 成功”是两件事：取消既不产生成功记录，也不持久化半成品。
见 `engine/src/commonMain/kotlin/com/flowglass/engine/Execution.kt:473-490, 549-552`。

### 5. 冲突判定放在条件之后

FlowGlass 先求值条件，再按 `RunMode` 处理正在运行的实例。新事件即使不满足条件，也不会
取消旧运行。这比 ShortX “实例/冲突在条件之前”的顺序更安全。

## 三、需要修正的真实缺口

### P0-1：`conditionMatch` 只校验，不执行

**现状**

- `Rule.conditionMatch: MatchSpec` 存在（`Rule.kt:77`），`RuleValidator.validate` 会检查它
  （`RuleValidator.kt:23`）。
- 但 `TriggerConditions.evaluate` 无条件执行 `conditions.map { ... }`，最后要求全部通过：
  `failed.isEmpty()`；完全没有读取 `rule.conditionMatch`（`TriggerDispatcher.kt:126-157`）。
- UI 模型 `Cmd` 只有 `triggerMatch`，没有 `conditionMatch`；编辑页也只提供触发器匹配方式
  （`CommandModels.kt:26-28`、`CommandEditor.kt:1853-1870`）。
- 结果是：导入或旧文档里即使写了 `conditionMatch = ANY/NONE/CUSTOM`，运行时仍然按 ALL 处理。

**影响**

- 这是一个“模型承诺了、界面没暴露、运行时也没实现”的三层不一致。
- 以后即使补了 UI，只要引擎不读字段，用户改了也不生效。

**建议**

1. 在 `TriggerConditions` 中实现顶层条件组合：`ALL` / `ANY` / `NONE`；
2. 明确空集语义并与 UI 文案一致（建议沿用当前“无条件 = 通过”）；
3. 给 `Cmd` 增加 `conditionMatch`、会话 setter、编辑页入口和序列化映射；
4. 如果短期不做，至少让保存/导入拒绝非 `ALL`，避免静默降级。

### P0-2：`CUSTOM/atLeast/tree` 是死分支

**现状**

- `MatchSpec` 允许 `mode = CUSTOM`、`atLeast`、`tree`（`Rule.kt:51-63`）。
- `RuleValidator` 甚至允许“atLeast 或 tree 二选一”（`RuleValidator.kt:260-263`）。
- 但 `TriggerDispatcher` 只特判 `ALL`，其他模式一律走 `currentMatch ?: continue`，
  `CUSTOM` 实际等同 ANY（`TriggerDispatcher.kt:316-321`）。
- UI 只提供“任一满足 / 全部满足”，没有自定义树。

**影响**

- 通过导入、脚本或未来接口写入的 `CUSTOM` 规则会静默按 ANY 执行。
- 校验器放行了一个运行时并不存在的契约。

**建议**

- 未实现前，在保存和导入时明确拒绝 `CUSTOM/atLeast/tree`；
- 或者把 `CUSTOM` 实现成真正的表达式/最少命中数，并补对应 UI 与测试。
- 不要保留“校验通过但运行时忽略”的状态。

### P0-3：未知动作被当作 SKIPPED，整次运行可能变绿

**现状**

- `execNode` 找不到组件元数据或不是 ACTION → 记录 `SKIPPED("暂不支持该动作")`
  （`Execution.kt:598-601`）。
- `runPlainStep` 找不到动作实现 → 同样记录 `SKIPPED`（`Execution.kt:643-647`）。
- `RunResult.ok` 的定义是“没有 FAILURE 步骤”（`ExecutionEngine.kt:53`）。
- 因此一条只包含未知动作的规则，日志会是 `ok = true`，详情却是“暂不支持该动作”。

**影响**

- 导入旧版本/新版本组件、手改文档、或插件缺失时，用户会看到“运行成功”，但实际什么都没做。
- 这正是 ShortX 明确避免的：找不到 Actor 直接抛异常，未知类型必须显式失败。

**建议**

1. 区分 `SKIPPED`（因前序失败而未执行）与 `UNSUPPORTED`（类型不存在/未注册）；
2. 至少让“存在 UNSUPPORTED”使整次运行进入失败或“部分成功”状态，不能显示绿色；
3. 在导入和启用前用 `ComponentRegistry` 校验类型、kind、必填参数；
4. `RuleValidator` 已有这些检查，但仓库内目前只有测试引用，需要接入保存/导入入口。

### P1-1：系统侧执行器与 App 侧语义不一致

**现状**

- `SystemRuleSnapshot.SystemComponentEntry` 只有 `typeId/name/itemId/params/outputs`，
  没有 `onError`，也没有 `children/conditions`（`SystemRuleSnapshot.kt:42-49`）。
- `SystemRuleExecutor` 顺序执行 flat actions，遇到第一个 `!ok` 立即停止，
  整体 15 秒上限（`SystemTriggerRuntime.kt:181-197, 207`）。
- App 侧 `RuleExecutor` 支持 `OnError.STOP/CONTINUE/RETRY`、嵌套块、步骤预算。
- 白名单只检查动作类型和全局动作参数，不检查 `onError`
  （`SystemActionWhitelist.kt:61-69`）。

**影响**

- 一个使用 `onError = CONTINUE` 的扁平系统规则，在系统侧会被当成 STOP；
- 系统侧失败只发 `SystemRunReport`，不会产生 App 侧同样详细的步骤日志；
- 如果快照/白名单边界变化，用户会看到“同一规则在不同执行侧行为不同”。

**建议**

- 要么把 `onError` 序列化进快照并在系统侧实现；
- 要么在白名单中把 `onError != STOP` 的规则留在 App 侧；
- 增加 App/System 同规则对照测试，覆盖首步失败、`CONTINUE`、超时和输出。

### P1-2：`RuleValidator` 没有接入生产保存/导入

- `RuleValidator.validate` / `validateDocument` 能检查未知 typeId、kind 不匹配、缺少必填参数、
  调用环和层级。
- 但仓库内调用点只有测试；生产的序列化入口 `RuleJson.encode` 只调用
  `ParameterCodec.validateDocument`，而后者只校验“已经存在的参数值”，不拒绝未知类型或缺参。
- `TaskValidation.kt` 只检查块完整性、调用目标和环，不检查 `typeId` 是否存在。

**建议**

- 导入、保存、启用前统一跑 `RuleValidator`，把 issue 显示到编辑页；
- 对“导入但未知类型”的规则，保留原文但禁止启用，或显式标为“需要新版本”。

### P1-3：IF 条件为 false 时会重复求值

`runIf` 先 `passes(node.conditions)` 求值一次；失败后为了生成失败详情又调用
`results(node.conditions)` 求值第二次（`Execution.kt:788-801`）。
对时间、电量、文件、进程状态这类会变化的查询，第二次结果可能和分支判定时不同。
建议缓存第一次的 `List<ConditionEvaluation>`，分支和详情都用同一份结果。

### P1-4：条件缺少通用反转 / NONE

FlowGlass 没有 ShortX 的 `isInvert`，也没有集合级 `NONE`：

- 时间范围、电量范围、星期、应用进程状态只有正向判断；
- “不在时间范围”“电量不在区间”只能靠用户拆成多个条件或改用变量判断；
- 顶层条件实际永远 ALL，因此也没有 NONE。

建议在实现 P0-1 的同时补 `NONE`，并给单条件增加可选 `invert`（或为范围类条件增加
“不在此范围”变体）。注意不要把“单条件反转”和“集合级 NONE”混为一层。

### P2-1：脚本没有进程隔离

`ScriptTask` 明确说明 Rhino 运行在应用进程，暴露 app Context 和完整 Java/Android 命名空间，
没有沙箱；`action.java_code` 同样如此（`ScriptTask.kt:24-26, 143-145`）。
现有指令数、栈深、超时限制能防止明显死循环，但不能隔离 OOM、反射或权限提升。
如果后续把脚本开放给更复杂的用户，建议放到独立进程，或至少保持“首次使用警告 + 显式授权”。

### P2-2：空动作规则仍会进入执行器

规则只要求有触发器/条件，没有“必须有动作”的预筛。空动作规则触发后会生成
`SKIPPED` 记录（`Execution.kt:517-519`），既浪费一次运行，也容易让用户以为规则坏了。
可以在 `observableRules` 或 dispatcher 预筛阶段跳过“没有动作且没有停止块”的规则，
并在编辑页提示。

### P2-3：固定 2 秒防抖不可配置

`TriggerDispatcher` 的 `debounceMs` 默认 2000，且没有写入文档或 UI
（`TriggerDispatcher.kt` 构造函数）。对按键、通知、传感器类规则，2 秒可能吞掉合理的连续触发；
建议至少写进文档/编辑器说明，长期再考虑按触发器类型或规则配置。

## 四、不建议照搬的部分

| ShortX 设计 | 为什么不建议照搬 |
| --- | --- |
| protobuf `Any` + 196 槽 Actor 注册表 | FlowGlass 类型化 `ComponentMeta` 已足够；多一层解包只会增加导入/版本成本 |
| Fact 列表 OR、条件 ALL 空集 true | FlowGlass 已有 ANY/ALL，且未知条件 fail-closed；照搬会引入误触发 |
| 冲突在条件之前 | FlowGlass 先条件后冲突更安全，不需要为了“对齐”改回去 |
| MVEL 的 `cN` 按过滤后编号 | 编号随 disabled/未知条件漂移，是易错设计；结构化条件更适合 FlowGlass |
| 一个来源多个 Job 全部按 srcId 取消 | FlowGlass 用 coroutine Job + token，已能逐次取消；不需要复制字符串 srcId 语义 |
| 每个被 hook 进程一份完整引擎 | FlowGlass 的 `SystemRuleSnapshot` + version/hash 更适合单引擎 + 系统侧子集 |
| 完成回调当成功 | FlowGlass 已经区分 `RunLog.status`、`StepResult.status` 和取消；保持 |

## 五、建议的落地顺序

1. **先定契约**：`conditionMatch` 到底做不做。做就补 `Cmd` 字段、UI、运行器和测试；
   不做就从模型/文档中移除，导入时拒绝非 ALL。
2. **再修未知动作**：新增 `UNSUPPORTED` 或等价状态，保证“没执行”不会显示成功；
   同时把 `RuleValidator` 接到导入/保存/启用。
3. **拒绝死分支**：`CUSTOM/atLeast/tree` 未实现前禁止保存和导入。
4. **补 NONE / 条件反转**，并同步编辑页文案和空集语义。
5. **做系统/App 对照测试**：至少覆盖 `onError`、首步失败、15 秒上限。
6. **最后考虑**脚本隔离、空动作预筛、防抖配置化。

## 六、建议新增的回归用例

- 导入 `conditionMatch = ANY` 且一条条件失败：应按 ANY 语义继续（实现后），
  或在导入时明确拒绝（未实现时）。
- 导入 `CUSTOM/atLeast/tree`：保存/导入必须报错，不能静默按 ANY。
- 规则包含未知 `typeId`：整次运行不得为 `ok`，日志必须指出未知类型。
- `onError = CONTINUE` + 首步失败：App 侧继续，系统侧要么继续，要么该规则不被系统接管。
- IF 条件为 false：条件求值次数为 1（用计数环境验证）。
- 顶层无条件、空条件列表：明确记录“无条件即通过”的预期。
