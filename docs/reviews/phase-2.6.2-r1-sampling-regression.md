# Phase 2.6.2-R1 — 关键帧采样补充修复

## 1. 审查基线

| 项 | 值 |
|----|----|
| 任务书基线 | `d33d611822387e2fe42c6833ca1261a5b5a92302` |
| 本轮范围 | DIR-026-R01…R04；**R05 转入 2.6.3**；不改鼠标输入 / 相机入口种子 |
| 构建 | `.\gradlew.bat test build` → **BUILD SUCCESSFUL** |

## 2. 实际缺陷原因

### DIR-026-R01（P1）
`sampleSmoothPolyline` / `sampleCatmullRomSpline` 对非末段使用 `s < density`（不含 `t=1`），同时后续段 `i>0 && s==0` 跳过 `t=0`，公共控制点被双重丢弃。

### DIR-026-R02（P1）
`denseCatmullLength` 复制了同一拼接错误；`positionAlongPathIsMonotoneInDistance` 未验证弧长参数单调性。

### DIR-026-R03（P2）
排序后仍用 `time <= first` / `time >= last` 提前返回。首端重复时间取 first，半开区间刚过零点却以 last-of-same-time 为左端，造成起始值跳变。

### DIR-026-R04（P2）
仅用 `t=0.5` 弦偏离；S 形曲线中点可落在弦上，密度偏低。

## 3. 修改前失败 / 修改后通过

| 测试 | 修改前 | 修改后 |
|------|--------|--------|
| `smoothThreePointPathPassesThroughMiddleControlPoint` | 缺中间点 | 通过 |
| `catmullRomThreePointPathPassesThroughMiddleControlPoint` | 缺中间点 | 通过 |
| `multiControlPointOrderIsPreserved` | 会失败 | 通过 |
| `smoothRightAngleArcLengthEqualsSegmentSum` | 弧长短于 20 | 通过（=20） |
| `weatherDuplicateStartTimeDoesNotJumpJustAfterZero` | 0→0.8 跳变 | 通过 |
| `sCurveBendUsesQuarterSamplesNotOnlyMidpoint` | mid=0 不加密 | 通过 |

## 4. 路径弧长与位置误差

- SMOOTH 直角路径：弧长 = 各直线段之和（误差 &lt; 1e-3）。
- CATMULL_ROM vs 独立 dense 参考（每段含端点，64 点）：相对弧长误差 &lt; 2%。
- 控制点：起点 / 终点 / 全部中间点按顺序出现在采样曲线中。

## 5. 重复时间关键帧处理规则（连续状态）

1. 工程模型中的用户关键帧**不删除**。
2. 采样视图：`time` 升序 + `id` 稳定排序后，`KeyframeSamplingSupport.collapseSameTimeKeys` **同时间保留最后一个**（last-wins）。
3. 半开区间 `[a,b)` + 首/末边界在折叠后的有效列表上求值 → 精确 0 与 0+ε 一致。
4. 离散事件轨道（音频 / 动作 / 天气事件）**未改**，仍允许多事件同帧。

适用于：Weather / Season / Time 连续采样器。

## 6. 修改文件清单

- `ActorRouteSampler.java` — 区段含 t=0/1；四分点弯曲；弯度加成密度
- `KeyframeSamplingSupport.java` — `collapseSameTimeKeys`
- `WeatherTrackSampler.java` / `SeasonTrackSampler.java` / `TimeTrackSampler.java`
- `ActorRouteSamplingAccuracyTest.java` / `KeyframeBoundaryRegressionTest.java`
- 本报告

## 7. CI / 本地构建

```
.\gradlew.bat test build
BUILD SUCCESSFUL
```

保留 Phase 2.6.1 / 2.6.1-R / 2.6.2 既有回归测试。

## 8. 暂缓

- **DIR-026-R05** 相机 PathClip 冷启动 Seek → Phase 2.6.3

## 9. 最终提交

- 完成提交 SHA：`b74c1f818033257e1ec6588f261ac566f1a9edcd`
- 基线：`d33d611822387e2fe42c6833ca1261a5b5a92302`

**停止于此，等待下一轮独立验收。不进入 Phase 2.6.3。**
