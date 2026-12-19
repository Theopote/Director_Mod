# Phase 2.6.5.3-A — 积雪消融 / 关闭残留修复（DIR-038-01 residual）

## 问题

1. 积雪「有→无」动画结束后，**容器选区内**积雪仍像未消融。
2. 关闭 Director 后积雪留在 Minecraft 中，**可鼠标破坏**（服务端真实方块）。

根因：容器 visibility 从被污染的 `BlockStore`（`Blocks.SNOW`）向 **ServerWorld** 反复写入；LEGACY 季节只改 ClientWorld。消融与关闭清客户端后，服务端雪仍在，并会通过区块同步顶回客户端。

## 修复

| 项 | 行为 |
|----|------|
| `rejectSnowAsContainerBase` | 凡 desired 为 `SNOW` 即拒绝（不依赖 sessionTouched，避免关闭后清空触点再被写回） |
| `restoreBlockEntry` | 不写 SNOW；若当前是雪则清为 AIR；否则采纳当前固体/AIR 并改写 store |
| show / timeline-show / restore | 统一走上述路径（含 sanitize ice） |
| `restoreAll` | 清 snowMap + **sessionTouched** 上残留雪；集成服在 **server thread** 再清一遍 ServerWorld |

## 验证

- `./gradlew test --tests com.director.season.* --tests com.director.timeline.playback.season.*`
- 真机：开雪 → 容器范围内消融到 0 → 关闭 Director → 世界中无雪、不可挖雪块

## 非本轮

- 不删 LEGACY；不切默认 VIRTUAL；不做虚拟结冰；不做 2.6.5.3-B
