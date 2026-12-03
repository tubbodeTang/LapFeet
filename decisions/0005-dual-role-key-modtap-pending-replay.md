# ADR-0005: 双角色键 Mod-Tap 采用「事件驱动挂起-重放」，仅候选显示时生效

- 状态：accepted（2026-07-21，feature `20260721-macrotap-modtap-chord-conflict`）
- 关联：ADR-0002（浮动候选面）、ADR-0003（修饰键防御）、`specs/20260721-macrotap-modtap-chord-conflict/`

## 背景

底排候选槽位键常同时是和弦修饰键（Sym/Fn/Alt_L/Alt_R/Shift_L/Shift_R）。裸按在
keyDown 立即派发选字，导致候选显示期间 `修饰键+字母` 和弦先误敲一个候选字。
代码库已有三套裁决机制：符号键 tap-hold（挂起-松手补发）、Shift 双击/长按锁大写
（自带 300ms 延迟补发 + 和弦作废）、Alt 双击锁（第一击 fall-through、第二击消费）。
候选选字不在任何仲裁内。

## 决策

1. **事件驱动，无时钟**：挂起由 keyDown 触发，裁决只由「另一 keyDown」或
   「pending 键 keyUp」两个物理事件完成。无超时、无新调参项（AC6：长按任意
   时长再按字母仍是和弦）。
2. **仅候选显示时挂起**：`candidatesView.isShowingCandidates()` 为假时一切键
   即时派发，行为零变化。最小化行为变化面，也把"无候选时修饰键的既有语义"
   （转发引擎、键帽符号等）完全排除在外。
3. **重放 = 抽取的局部派发段**：`dispatchTapReplay` 只含「picker 选择 → 动作
   快捷键 → 候选/符号面 → 转发」，**不重入** latch 状态机 / 长按符号 / IME 唤起，
   防止 Alt 双击计时器被重放二次触发（备选 D 否决）。
4. **挂起状态留在服务层**（`pendingModTap: Pair<Int, KeyEvent>?`）：需要持有
   KeyEvent 且属派发层职责；`HardwareChord` 保持 data/prefs 层纯状态机，其
   `pendingSymbolTapKeyCode` 语义不动，两挂起并存互不干扰（同键双身份时符号键
   判定在前，与现状一致）。
5. **第二键裁决表 = 动作快捷键 ∪ 翻页键**（用户确认：翻页 Sym+O/P 必须共存）；
   未绑定和弦的第二键 → 先重放选字再处理新键（与旧行为同序）。
6. **latch 共存约定**：
   - Alt-latch：第一击 fall-through 后挂起生效；双击第二击/解锁击被状态机消费
     时**同步作废 pending**（防"锁成功还补选字"）。
   - Caps-latch：状态机自带延迟补发 → `capsLockEnabled && isCapsLatchKeyCode`
     时跳过新挂起（零双重延迟）；状态机未启用时走通用挂起路径。
7. **旧 pending 被新 pending 顶替时立即重放旧的**（不许静默丢失）。
8. 总开关 `modTapEnabled`（默认开）直接 `getValue()` 读取，不进 resolver 缓存
   （顺带规避 ADR 待修的 B1 缓存失效缺陷，无额外逻辑）。

## 备选与否决

- 时间阈值（hold N ms 才算修饰）：和弦白等 N ms，手感变肉。
- 逐键开关：默认值应由规则推出，开关泛滥。
- 重放重入整个 `onKeyDown`：副作用不可控（见决策 3）。
- 挂起塞进 `HardwareChord`：层职责错位（见决策 4）。
- 无候选也挂起：行为变化面扩大，无收益（见决策 2）。

## 修订（T5 真机预验证失败后的代码审计）

真机验证发现「开关开着也不生效」。审计结论：**本 ADR 的决策本身正确，实现偏离
了 ADR**。三处偏离已修：

1. **决策 5 未实现**：onKeyDown 仲裁分支对第二键**无条件补发**候选选择 →
   Sym+字母 场景变成「和弦照发 + 候选字也上屏」，与旧行为对用户不可区分。
   修复：第二键经 `resolveAction`/`resolvePaging` 判定，命中 → 作废挂起
   （`discardModTapPending`，不选候选，AC1/AC3）；未命中 → 补发（AC7）。
2. **「六个和弦修饰键」只映射了四个**：`ChordFamily.modifierFamilyForKeyCode`
   缺 Sym/Fn 伪家族；`isDualRoleBareKey` 误用「Alt-latch 配置键 ∪ 两个 Shift」
   代替家族判定 → 用户主场景 Sym/Fn 双角色键**永不挂起**。修复：家族表反查
   `HardwareSpecialKeys.chordModifier`（单一数据源）；判定改为「裸候选绑定 ∩ 六家族」。
3. **决策 6 与翻页门槛未实现**：挂起门槛只算动作绑定（只有翻页和弦的家族永不
   挂起）、启用时常驻大写键未跳过。修复：`hasChordBindingForModifier` 计入
   翻页和弦；`modTapShouldArm` 增加 `capsLockEnabled && Shift 家族` 跳过。

另：补发重放补齐决策 3 范围（动作快捷键 → 候选面 → 符号窗口）；consumed 记录
的增删按「up 被吞路径是否提前返回」区分（纯松手移除、第二键路径保留），保证各
路径与旧版逐字节同效。教训：**服务层编排（Android 依赖）不进 JVM 单测，CI 绿
≠ 行为对**——此类改动必须真机验收，且验收前先做逐路径代码审计。

### 修订 2（T5 迭代 2：挂起门槛绑死了物理模式，巨硬用户被整体排除）

迭代 1 修复后真机复测仍「开关开着也立即选字」。本轮审计发现挂起门槛写死
`!isVirtualKeyboard && candidatesView.isShowingCandidates()`，而用户实际使用的
巨硬候选排列在**虚拟候选面（InputView 横向候选条）**上（ADR-0002：巨硬/普通
排列是横向条的布局，悬浮窗恒为序号顺序）——`isVirtualKeyboard=true` 时门槛
永不成立，pending 从不挂起，行为与旧版逐字节相同。这是 spec 非目标「仅物理键盘
模式」的直接后果：写 spec 时默认了用户跑悬浮窗模式，未与用户核对候选面。

修复：挂起门槛与补发重放均改为跟随**活跃候选面**二选一（虚拟=
`InputView.isHardwareCandidateBarShowing` + `handleHardwareCandidateShortcut`
（巨硬感知）；物理=`CandidatesView` 悬浮窗）。第二键裁决（resolveAction ∪
resolvePaging）本身模式无关，不变。另收紧：纯松手补发不再回落符号 tap-hold
（up 已被吞，重新 arm 会留陈旧挂起 → 之后误弹符号面板；三角色键深角例接受
「松手无候选时不切面板」的差异）。

教训（第二次）：**规格里每一条「模式/前置条件」都要问一句「用户实际跑在哪个
模式」**——代码审计只能证明「实现了写下的东西」，证明不了「写下的东西就是
用户的世界」。

## 修订 3（sdd-review 独立审查，AC8）

独立审查发现 AC8（长按双角色键 auto-repeat 不得重复选字）存在缺口：挂起点
`cancelLongPressSymbol` 之后，派发链上游既有的 repeat 吞除守卫
（`isLongPressPending`）对挂起键**恰好失效**；SYM/FN 这类非 meta 修饰键
（KEYCODE_SYM/PICTSYMBOLS/FUNCTION 不在 META 位里）若被 OS 持续发 repeat，
会落入常规派发再选一次候选、松手补发又选一次 → 一次长按选出多个字。
修复：Mod-Tap 仲裁处显式吞掉挂起键的 repeat（`repeatCount>0 && pending 同键`
→ return true），不再依赖上游守卫的间接覆盖。AC8 由此获得结构性保证
（无论 OS 对哪类键发 repeat）；真机抽查仍保留在验收清单。

教训（第三次）：新增状态机接入既有派发链时，**逐条枚举旧守卫对新状态的覆盖**
——「上游有个守卫看起来会拦」不等于「拦得住新状态」，cancel 类操作会把
间接守卫一并拆掉。

## 后果

- 派发链（`FcitxInputMethodService`）复杂度上升：新增 pending 状态 + 裁决分支 +
  重放函数；缓解：T3 先做纯重构抽取（行为不变），T4 再接逻辑，各自独立过 CI。
- 双角色键选字时机从"按下"移到"抬指"（仅候选显示时）：抬指本身需数十 ms，
  补发同帧，体感无感（AC4 真机确认）。
- 依赖 B1（缓存失效）修复前的临时纪律：真机测试改配置后强停应用。
