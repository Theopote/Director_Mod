# Phase 2.8-UX.4 — Actor Animation Authoring & Asset Workflow Consolidation

**性质：** CONTROLLED PRODUCT IMPLEMENTATION  
**基线：** `b3418ff50c5b077caaea50cb1b96cbef971c1d94`  
**真机验收：** 暂缓（本报告仅代码验收交付）

---

## 1. 基线

| 项 | 值 |
|---|---|
| Baseline | `b3418ff5`（含 UX.3 + 面包屑 + Drag/Slider + 右键重置） |
| 前置阅读 | UX.3 / UX.2-R1 报告、`docs/actor_UI与属性面板审查_2026_12_23.md` |
| 禁止 | Schema v2、Archive v2、C.2、动画数学、UX.5 |

---

## 2. UX.3 前置回归结果

| ID | 结论 | 说明 |
|---|---|---|
| PRE-01 数值重置 | **已确认设计合理** | 走 `ActorClipInspectorGesture.observe`；`NumericFieldReset` 增加无 ImGui 上下文保护。真机右键 Undo 记为 **MANUAL_REQUIRED** |
| PRE-02 缩放语义 | **已明确提示** | LiveTransform：单轴→1（锁定则比例）；TransformClip：`applyAll` XYZ→1；提示文案区分 |
| PRE-03 数值范围 | **已核对** | `fadeLimit = max(0.05, source.getLength())` 使用**可见片段时长**（end−start），非源资产时长；面板增加源长度对照提示；打开面板不改写数据 |
| PRE-04 属性仲裁 | **已对齐测试路径** | 新增 `ActorPropertyPanelArbitration` 镜像 `PropertiesPanel.renderInspector` 顺序；与 `ActorEditTargetResolver`（语义分类）分离 |
| PRE-05 最新构建 | 见 §14 | 不以 UX.3 的 3318 作为本提交结果 |

名单行点击已使用 `ActorListInteraction.selectRow`（工具激活时不清身份外的工具页）——审查 U1 在最新代码中已处理。

---

## 3. 动画功能清单（摘要）

素材库、姿态工具、预设、局部姿态、骨骼/根关键帧、出场动画、独立动画片段、内嵌区间、动作笔刷、路径、混合、Make Unique——均保留；本阶段整理入口与职责，不删唯一能力。

---

## 4. 动画创作入口矩阵

| 能力 | 主入口 | 快捷 | 命令所有者 |
|---|---|---|---|
| 浏览/搜索/导入/复制素材 | Actors 面板「动画」标签 | 姿态工具「打开动画素材库」 | `ActorAnimationAssetPanel` / `ActorAnimationAssetEditing` |
| 应用素材到轨 | 素材库 Attach | — | `attach` |
| Make Unique | Spawn 独立按钮；骨骼页共享提示按钮 | 素材库「复制」 | `makeIndependent` / `makePresetIndependent` |
| 姿态预设 | 姿态工具首屏 `ActorPoseGallery` | — | 既有 gallery |
| 骨骼关键帧 | 姿态工具 Dope + Bone 属性 | 时间线骨骼行 | `ActorAnimationKeyframeEditing` |
| 根关键帧 | 时间线根行 | — | `ActorRootKeyframeEditing` |
| 出场内嵌动作/姿态/状态/Look | 轨道 Performance/Interaction | — | `ActorTrackClipAuthoringService` |
| 独立 LookAt / Animation 轨片段 | 时间线右键菜单 | — | `AddEntityClipCommand`（语义不同，保留） |

---

## 5. 素材库职责

- **唯一完整库：** `ActorsPanel` → Animation tab（`renderInTab`）。  
- **姿态工具：** 不再嵌入完整 `ActorAnimationAssetPanel`；改为跳转同一标签。  
- 搜索/筛选/兼容性仍在主库内。

---

## 6. 共享及独立动画语义

| 状态 | UI | 命令 |
|---|---|---|
| 共享（refs>1） | 骨骼页警告 +「制作独立副本」 | `makeIndependent` |
| Spawn 预设共享 | `renderIndependentAction` | `makePresetIndependent` |
| 独立后 | 新 UUID 资产，仅当前片段重绑 | Undo/Redo 经 `ActorAnimationAssetCommand` |

未改世界库/归档持久化架构。

---

## 7. 姿态工具布局

1. 当前演员状态 / 不可用原因（已有 i18n + `beginDisabled`）  
2. 风格（树）  
3. **姿态预设画廊**（从「更多」提到首屏）  
4. 关键帧卡：目标、自动打帧、Gizmo、插值、打开素材库、骨骼属性、Dope  
5. 「更多」：姿态作者选项、局部姿态  

---

## 8. 草稿生命周期

沿用 `ActorAnimationEditingLifecycle` / bone draft / clip gesture。切换演员行点击在工具激活时 `releaseActorInspection`；`edit` 才打开身份卡并清理关键帧检查。未新建第二套全局状态管理器。

---

## 9. 关键帧工作流

- 骨骼关键帧：局部姿态；根关键帧：整体 TRS。  
- 本阶段未改插值/混合/求解数学。  
- 选择清理：删除/离开检查仍走既有路径。

---

## 10. 独立片段与内嵌区间矩阵

见 `ActorClipCreationSemantics.matrix()`：

- **独立轨片段：** Spawn、Animation、Transform、Route、Relation、轨级 LookAt  
- **出场内嵌区间：** Action、Pose、State、Spawn LookAt、骨层/预设  

两者均保留；禁止未证明删除。右键菜单轨级对象与轨道页区间语义不同——报告中明确区分。

---

## 11. 功能保护清单

| 原入口 | 新入口 | 能力 |
|---|---|---|
| 姿态工具内嵌完整素材库 | 跳转 Actors→动画 | 浏览/应用仍可用 |
| 「更多」内姿态画廊 | 姿态工具首屏 | 保留 |
| Make Unique 仅 Spawn 预设 | + 骨骼共享按钮 | 保留并加强发现性 |
| 面包屑/右键重置/Drag | 保留 UX.3 | 保留 |

---

## 12. 性能检查

| 项 | 结论 |
|---|---|
| 姿态工具每帧完整素材库列表 | **已去掉**（减重复扫描绘制） |
| 主库 Catalog Cache | 保留既有 `ActorAnimationCatalog.Cache` |
| 底层采样 | 未改；记入后续 G |

---

## 13. 修改文件清单（主要）

- `NumericFieldReset.java` — 无 ImGui 保护  
- `ActorLiveTransformPropertyUI` / `EntityTransformClipPropertyAdapter` — 缩放重置提示  
- `ActorAnimationBlendPropertyUI` — 片段时长 vs 源长度提示  
- `EditorToolPropertyAdapter` — 素材库跳转；画廊前置  
- `ActorsPanel` — `requestAnimationTab`  
- `ActorBonePropertiesPanel` — Make Unique 按钮 + i18n  
- `ActorPropertyPanelPage` / `ActorPropertyPanelArbitration`  
- `ActorRootKeyPropertyUI.isInspecting`  
- `ActorClipCreationSemantics`  
- `Phase28UX4ActorAnimationAssetTest`  
- `zh_cn.json` / `en_us.json`  
- 本报告  

---

## 14. 自动化测试结果

专项：`Phase28UX4ActorAnimationAssetTest`（T01–T24 覆盖面，含 PARTIAL_CONTRACT / MANUAL_REQUIRED）。

```
.\gradlew.bat test build --rerun-tasks
BUILD SUCCESSFUL
tests = 3342
failures = 0
skipped = 3
```

分类摘要：

- T04/T05/T14–T20/T23–T24：**BEHAVIOR_VERIFIED**  
- T01–T03/T06–T13/T21–T22：**PARTIAL_CONTRACT** 或 **MANUAL_REQUIRED**（ImGui 右键、导出预览）

---

## 15. 冻结边界确认

未修改 Runtime 所有权、Journal、Chunk barrier、NBT、COMMITTED、Schema/Archive v2、Sodium/Iris、容器、相机/音频核心、混合/IK/LookAt/路径数学、导出快照。未进 C.2 / UX.5。

---

## 16. 真机验收清单（暂缓）

1. 右键重置：一次 Undo；已是默认无历史；播放/锁定不可改；不穿透到世界工具。  
2. 缩放：变换工具单轴 vs 片段检查器整体 XYZ 提示与行为一致。  
3. 姿态工具「打开动画素材库」跳到演员面板动画标签，无第二套完整库。  
4. 共享资产骨骼页「制作独立副本」后仅当前片段独立。  
5. 淡入滑块上限随裁剪后片段时长变化，打开属性不改写旧淡入值。  

---

## 17. 未解决问题及 UX.5 建议

| 项 | 建议 |
|---|---|
| 时间线右键轨级 LookAt vs 出场内嵌 LookAt 文案 | UX.5 菜单文案分离 |
| 属性页签化（演员/出场/动画/路径） | UX.5 轻量整理 |
| 右键重置全面板专项真机 | UX.R |
| 动画引擎/采样性能 | G 阶段 |

**停止点：** 等待代码审查。不得宣称演员系统已完成全部验收。
