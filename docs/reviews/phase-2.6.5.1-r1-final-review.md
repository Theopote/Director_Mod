# Phase 2.6.5.1-R1 — 导出相机末帧回退与生产入口测试收尾

## 1. 基线

| 项 | 值 |
|----|----|
| 任务书 HEAD | `0080019aa0d767d4a56a11a8207ecbd15d4d1ca5` |
| 核心提交（2.6.5.1） | `c48b2ccf9f768348147619d05e9b179a1bf61d4e` |
| 本轮工作父提交 | `e6ec5cd1` |
| 范围 | DIR-031-01、DIR-031-02；**不**进入 2.6.5.2 |
| 构建 | `.\gradlew.bat test build` → **BUILD SUCCESSFUL** |

## 2. 问题根因

### DIR-031-01

`applySampleForExport` 在采样为空时无条件 `Math.nextDown(timeSeconds)` 回退。半开区间 `[start,end)` 在**时间线终点**需要末帧保持，但内部片段结束、空隙、切镜边界同样会触发，可能错误保留上一镜头。

### DIR-031-02

部分测试自行 `open(EXPORT)` 后手动驱动子系统，无法证明生产入口 `prepareExportFrame` 仍包裹 EXPORT scope。

## 3. 实际修改

| 文件 | 理由 |
|------|------|
| `TimelineCameraController.java` | `holdExportEndpointSample`：仅当 `time == duration`、同轨、且 `clip.endTime == duration` 时用 **snapshot** 取 `nextDown` |
| `TimelinePlaybackSampler.java` | `setBoundPlayheadDriveObserver` 测试接缝，观察生产 bound-drive 的 context/clock |
| `ExportCameraEndpointHoldTest.java` | 终点保持 / 内部结束不回退 / 切镜 / 静音 / 相对 Dolly / 重复采样 |
| `ExportSamplingClockRegressionTest.java` | 全部经 `prepareExportFrame`；含 EXPORT 探针与 1/2/10/60 次全姿态比较 |
| 本报告 | 交付 |

未修改：鼠标/工具栏/五卡片/切镜优先级/插值算法/PNG 续传/场景等待。DIR-027-L01/L02/L03 仍打开。

## 4. 生产调用链

```
prepareExportFrame(requested)
  try (EXPORT)
    effective = bindPlayheadOrThrow(requested)
    applyCamera(effective)
      applySampleForExport(effective)
        sample(effective)
        if empty → holdExportEndpointSample  // 仅 duration 终点 + 同镜
    driveWorldAtBoundPlayhead()             // 同 EXPORT、同 effective
```

## 5. 边界测试结果

| 场景 | 结果 |
|------|------|
| 终点 `clip.end == duration` | 保持末帧（含 roll/FOV） |
| 仅片段结束、`duration` 更长 | 抛出无采样错误（不回退） |
| 连续片段切换 `t == B.start` | 取 B，不 hold A |
| 不连续 B 贴齐 duration | 终点 hold B |
| 静音轨 | 拒绝 |
| 无确定性入口的相对 Dolly | 拒绝 |
| 有锚点的相对 Dolly 终点 | 保持 |
| `prepareExportFrame` EXPORT 探针 | mode=EXPORT；恢复 PREVIEW/外层 scope |
| 同 t ×1/2/10/60 | Position/Yaw/Pitch/Roll/FOV 稳定 |

## 6. 构建结果

`.\gradlew.bat test build` → **BUILD SUCCESSFUL**

## 7. 待游戏验证

- [ ] 导出贴齐时间线终点的末帧观感
- [ ] 多镜头空隙（有后续片段时既有 `sampleGap` 语义）与导出一致性
- [ ] DIR-027-L01/L02/L03

## 8. 最终 commit SHA

| 项 | 值 |
|----|----|
| 最终 commit SHA | `50a96c5dae8aca9b8e1ab49236df2847d61bacd5` |
| 结论 | Phase 2.6.5.1-R1 完成；停止等待独立审查；**不**进入 2.6.5.2 |
