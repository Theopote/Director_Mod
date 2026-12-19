# Phase 2.6.4-R1 — 多轨道控制权释放与真实回归测试

## 1. 审查基线

| 项 | 值 |
|----|----|
| 任务书基线 HEAD | `1ad8af2b`（Phase 2.6.4 审查记录） |
| 核心 mute 提交 | `a66abd1c` |
| 本轮工作父提交 | `c77c59f6` |
| 本轮范围 | DIR-028-R01…R05；**不**进入 2.6.5；不重写 PlaybackOrchestrator；不改鼠标/工具栏/五卡片 UI |
| 构建 | `.\gradlew.bat test build` → **BUILD SUCCESSFUL** |

## 2. 实际缺陷与代码证据

| ID | 证据 | 处理 |
|----|------|------|
| **R01 时间** | `TimelineWorldController.update` / `update(dt,t)` / `previewAt` 在 mute 时仅 `return`，不调用 `clear()`；`shouldFreezeTime()` 已对 mute 返回 false，但 `freezeTimeActive` / Mixin 缓存 / `savedDoDaylightCycle` 可残留 | 增加 `releaseOverrideIfHeld()` → 条件 `clear()`（含 `resumeMinecraftTime` + `syncClientTimeWithServer`） |
| **R01 季节** | `onTimelineTick` 已在 mute 时 `disabled` + `propagateToWorld`；`previewAt` 静音早退会留下上一帧 enabled sample | `previewAt` mute/disable 路径同步 clear + propagate |
| **R02 容器** | mute 后 `needsClipBlockUpdate` 在 pause 且时间未变时可因 `timelineDrivingPaused` 等条件保持 false，静音门控不参与唤醒 | `blockTrackGateHash(mute/visible/locked)` + 与 `lastBlockTrackGateHash` 比较；`invalidateState` 重置 gate |
| **R03 假顺序测试** | `realtimeSubsystemOrderDocumentsActorsBeforeLights` 手工构造字符串列表 | 删除该假测试；改为 `PlaybackSubsystemTrace` + 真实 `PlaybackOrchestrator.tick` / `driveSubsystemsForTest` |
| **R04 演员假通过** | 空 actor 静音后断言 null 可因无姿态而通过 | `ActorHistoricalTargetTest`：有效姿态 → mute → null → unmute → 同姿态 |

## 3. 已排除的风险及依据

| 风险 | 结论 | 依据 |
|------|------|------|
| 强制统一实时/离线求值顺序 | **不改** | Follow/Orbit/LookAt 用 `sampleHistoricalActorEye`；实时相机在演员前无一帧依赖缺陷证据 |
| 全局清空 `BlockVisualStateManager` 解决 mute | **禁止且未做** | 仅局部跳过 muted 轨 + gate hash 唤醒下一帧差分更新 |
| 删除 `PointLightRuntime` 双入口之一 | **不删** | Orchestrator 驱动播放帧；`DirectorClient.END_CLIENT_TICK` 覆盖 Director 关闭后的灯光维护；`update` 幂等重采样 |
| Pause ≡ Close | **否** | Pause 仍走 `driveSubsystems`；mute 释放覆盖，不 teardown |
| DIR-027-L01 / L02 / L03 | **仍打开** | 本轮无新证据关闭 |

## 4. 修改文件与理由

| 文件 | 理由 |
|------|------|
| `TimelineWorldController.java` | Mute 释放 freeze/缓存，非仅停更 |
| `TimelineSeasonController.java` | Preview mute 清除季节覆盖 |
| `TimelineClipBlockController.java` | Mute/visible/locked 参与 `needsClipBlockUpdate` |
| `PlaybackSubsystemTrace.java` | 零成本 ThreadLocal 调用序探针 |
| `PlaybackOrchestrator.java` | 真实 tick 记录子系统名 |
| `TimelineSamplingPolicy.java` / `TimelinePlaybackSampler.java` | 离线路径记录；`driveSubsystemsForTest` |
| `OwnershipReleaseRegressionTest.java` | R01–R04 生产路径回归 |
| `MultitrackEvaluationOwnershipTest.java` | 去掉假顺序测试，保留 mute 行为 |
| `ActorHistoricalTargetTest.java` | unmute 恢复断言 |
| `SettledBlockSectionsTest.java` | 结算态种子含 gate hash |
| 本报告 | 交付文档 |

未修改：鼠标左右键、工具栏分发、物理环境五卡片、相机切镜规则、PlaybackOrchestrator 子系统顺序。

## 5. 真实生产路径测试结果

| 测试 | 覆盖 |
|------|------|
| `OwnershipReleaseRegressionTest.realtimeTickRecordsActorsBeforePointLights` | 真实 `orchestrator.tick` 序：演员 &lt; 点光源 |
| `OwnershipReleaseRegressionTest.offlineDriveSubsystemsRecordsActorsBeforeLights` | `driveSubsystems` + 后续点光源策略标签 |
| `OwnershipReleaseRegressionTest.timeMuteReleasesOverrideAndUnmuteResamples` | Mute 清 override/freeze；Unmute 重采样 |
| `OwnershipReleaseRegressionTest.seasonMuteClearsEnabledSample` | Mute/Unmute 季节 enabled |
| `OwnershipReleaseRegressionTest.containerMuteGateWakesNeedsUpdateWhenPaused` | Pause 下 mute 唤醒 |
| `OwnershipReleaseRegressionTest.cameraBoundLightResolveFailsWhenCameraMuted` | `LightAttachments.resolve` 消费相机快照（非仅 snapshot API） |
| `ActorHistoricalTargetTest.actorTargetUsesRequestedTime…` | 有效眼 → mute → null → unmute → 同值 |
| `MultitrackEvaluationOwnershipTest` | 相机/天气 mute 与重采样稳定 |
| 全量 `.\gradlew.bat test build` | **BUILD SUCCESSFUL**（2432+ tests） |

## 6. DIR-028-R05 灯光双入口审查

| 入口 | 条件 | 职责 |
|------|------|------|
| `PlaybackOrchestrator.driveSubsystems` → `PointLightRuntime.update` | Director 打开且编排 tick | 与演员同帧、演员之后的灯光 |
| `DirectorClient.END_CLIENT_TICK` → `PointLightRuntime.update(resolveModel())` | 客户端每 tick 注册一次 | Director 关闭后仍维护；打开时可能同帧二次 `update` |

`PointLightRuntime.update` 每次按模型重采样请求列表后 flush，属幂等重算而非累加副作用。本轮**证实双入口存在**，**未证实**同帧双调用造成错误结果；按任务书**不删除**任一入口。真机可在播放帧对 `update` 计数做插桩确认，列入后续验收。

## 7. 性能影响

- 时间/季节：mute 时最多一次 `clear` / disabled propagate（非每帧全量）
- 容器：每帧一次 `blockTrackGateHash`（轨数线性、仅 CONTAINER/VOXEL）；无每帧全量重建视觉状态
- Trace：仅测试 `begin()` 后有分配；生产 ThreadLocal 未设置时零成本

## 8. 尚未完成的 Minecraft 真机验收

- [ ] 时间轨 Mute：原版日夜继续；Unmute 按播放头接管（含 Pause）
- [ ] 季节轨 Mute：积雪/结冰等效果清除；Unmute 重建
- [ ] 容器轨 Pause 下 Mute：遮挡/可见立即收敛；多轨同容器无串扰
- [ ] 导出过程遵循 mute；导出结束后控制权恢复
- [ ] 播放帧灯光 `update` 是否双调用及体感影响
- [ ] DIR-027-L01 / L02 / L03 真机项（延续打开）

## 9. 最终 commit SHA 与 CI

| 项 | 值 |
|----|----|
| 本地构建 | `.\gradlew.bat test build` → **BUILD SUCCESSFUL** |
| 最终 commit SHA | `c5c9399faa98554d253ef725c99084f68138881a` |
| GitHub Actions CI | 推送后由独立验收确认（本机已 BUILD SUCCESSFUL） |

## 10. 阶段结论

Phase 2.6.4-R1 完成控制权释放缺口修复与假测试替换。停止在本阶段，等待独立验收；**不**进入 Phase 2.6.5。
