# Director Phase 2.7.4.1-R2 — Timeline Serialization & Capacity Optimization
## 时间线序列化结构与容量优化交付报告

---

## 1. 实际开发基线

| 项目 | 值 |
| :--- | :--- |
| 仓库 | `Theopote/Director_Mod` |
| 执行模式 | **AUDIT → TARGETED OPTIMIZATION → REGRESSION** |
| 实际开发基线 Commit SHA | `dbe18836da750c9e5723cf09fc0686636c4523d7`（Phase 2.7.4.1-A-R2 验收基线） |
| Timeline Schema 版本 | **保持 v2**（未升级） |
| `.director` 工程包格式 | **保持 Format v2**（未升级） |
| `WorldJsonFile` 安全上限 | **保持 64 MiB**（未提高） |

---

## 2. 当前序列化架构

- **优化前**：`TimelineModelPersistence` 与 `DirectorProjectArchive` 均使用默认 `new GsonBuilder().create()` 序列化 `TimelineDTO`。由于 `AutomationKeyframeDTO` 同时容纳 5 种关键帧类型的字段，每个实例（包括数万条 `AudioEvent` 以及 `PathClipDTO.cameraKeyframes` 中的每条 `CameraKeyframe`）都会将其他 4 种无关类型的 28+ 个 primitive 默认字段全部写入 JSON。
- **优化后**：
  - 保留原有运行时模型与 `AutomationKeyframeDTO` 类结构不变；
  - 在 `TimelineModelPersistence.GSON` 上注册专用 `AutomationKeyframeDtoTypeAdapterFactory`：
    - **序列化（`write`）**：基于 `type` 分派，通过 `JsonWriter` 直接输出公共字段与当前类型专属字段（严格保留 `0`、`0.0f`、`false` 等有效业务值），不写入无关类型的默认字段；未知 `type` 或 `null` 回退至 Gson 默认委托适配器，绝不静默丢弃或转换。
    - **反序列化（`read`）**：直接委托 Gson 默认适配器，100% 兼容旧格式化 JSON、历史完整字段紧凑 JSON 与新版类型感知紧凑 JSON。
  - 暴露 `TimelineModelPersistence.toCompactJson(TimelineDTO)` / `fromJson(String)`，并接入 `DirectorProjectArchive`（`saveArchive` / `prepareAndValidate` / `prepareStandaloneTimelineJson`），确保世界存档与 `.director` 工程包享受同等容量优化；**不使用全局 `ExclusionStrategy`，零影响其他持久化域**。

---

## 3. 各类型字段归属表（Task B）

| 归属类别 | `AutomationKeyframeDTO` 字段 | 备注 / 语义 |
| :--- | :--- | :--- |
| **公共字段（全部 5 类）** | `type`, `id`, `name`, `time` | `id` 为稳定 UUID（旧档可选）；`time=0.0f` 必须保留 |
| **`AudioEvent`** | `audioLabel`, `audioSoundId`, `audioVolume`, `audioPitch`, `audioEnabled` | `audioVolume=0.0f`、`audioEnabled=false` 必须显式保留 |
| **`CameraKeyframe`**（含 `PathClipDTO.cameraKeyframes`） | `position`, `rotation`, `fov`, `nearPlane`, `farPlane`, `cameraKeyType`, `cameraSegmentType`, `cameraRotationInterpolation`, `bezierInHandle`, `bezierOutHandle`, `cameraHandleMode`, `dofEnabled`, `focusDistance`, `aperture` | `PathClipDTO.cameraKeyframes` 复用 `AutomationKeyframeDTO`（通过 `toCameraKeyframeDTO`），自动受益 |
| **`TimeKeyframe`** | `worldTimeTicks`, `useNaturalTime`, `sunElevation`, `sunAzimuth`, `timePathInterpolation`, `timeAngleInterpolation` | `worldTimeTicks=0`、`useNaturalTime=false`、`sunElevation/Azimuth=0.0f` 必须保留 |
| **`WeatherKeyframe`** | `weatherType`, `weatherInterpolation`, `rainStrength`, `snowStrength`, `rainType`, `rainParticleDensity`, `puddleLevel`, `thunderStrength`, `lightningFrequency`, `visualOnlyThunder`, `windStrength`, `windDirectionDegrees`, `stormDarkness`, `cloudDensity`, `cloudSpeed`, `cloudBrightness`, `fogDensity`, `fogColor`, `tempBias`, `humidityBias`, `specialWeatherType`, `specialWeatherIntensity` | `fogDensity`/`fogColor` 为兼容性保留字段；所有强度/风向/布尔值均显式保留 |
| **`SeasonKeyframe`** | `seasonType`, `seasonHumidity`, `seasonHumiditySet`, `snowlineHeight`, `snowAmount`, `snowThickness`, `freezeStrength`, `grassTint`, `foliageTint`, `skyTint`, `fogTint`, `lightTint`, `seasonInterpolation` | `seasonHumiditySet` 显式区分是否手动设置湿度；`snowThickness=0` 等均保留 |
| **未知 `type` / `null`** | 完整委托 Gson 默认适配器 | 保留原样，不静默转换，由 `loadFromFile` / `decodeToStagingStrict` 按既有保护规则处理 |

---

## 4. 优化前后 JSON 样例（单个 `AudioEvent`）

### 优化前（紧凑 JSON，~806 字节/事件）
```json
{"type":"AudioEvent","id":"...","name":"Block 0","time":0.0,"audioLabel":"Block 0","audioSoundId":"minecraft:block.stone.place","audioVolume":0.85,"audioPitch":1.0,"audioEnabled":true,"dofEnabled":false,"worldTimeTicks":0,"useNaturalTime":false,"sunElevation":0.0,"sunAzimuth":0.0,"rainStrength":0.0,"snowStrength":0.0,"rainParticleDensity":0.0,"puddleLevel":0.0,"thunderStrength":0.0,"lightningFrequency":0.0,"visualOnlyThunder":false,"windStrength":0.0,"windDirectionDegrees":0.0,"stormDarkness":0.0,"cloudDensity":0.0,"cloudSpeed":0.0,"cloudBrightness":0.0,"fogDensity":0.0,"tempBias":0.0,"humidityBias":0.0,"specialWeatherIntensity":0.0,"seasonHumidity":0.0,"seasonHumiditySet":false,"snowlineHeight":0.0,"snowAmount":0.0,"snowThickness":0,"freezeStrength":0.0}
```

### 优化后（类型感知紧凑 JSON，~225 字节/事件）
```json
{"type":"AudioEvent","id":"...","name":"Block 0","time":0.0,"audioLabel":"Block 0","audioSoundId":"minecraft:block.stone.place","audioVolume":0.85,"audioPitch":1.0,"audioEnabled":true}
```

---

## 5. 修改文件清单

### 生产代码（仅 2 个持久化边界文件）
- `src/main/java/com/director/timeline/persistence/TimelineModelPersistence.java` — 新增 `AutomationKeyframeDtoTypeAdapterFactory`、`toCompactJson()`、`fromJson()`
- `src/main/java/com/director/persistence/DirectorProjectArchive.java` — 将 `TimelineDTO` 读写接入 `TimelineModelPersistence.toCompactJson()` / `fromJson()`

### 测试代码（新增 2 文件 / 更新 1 文件）
- **新增** `src/test/java/com/director/timeline/persistence/Phase2741R2SerializationCapacityTest.java` — 功能与安全回归测试（`CAP-T01 ~ CAP-T26`）
- **新增** `src/test/java/com/director/timeline/persistence/Phase2741R2CapacityBenchmarkTest.java` — 独立容量与性能基准测量（预热 + 3 轮中位数与波动范围）
- **修改** `src/test/java/com/director/timeline/persistence/Phase2741TimelinePersistenceAuditTest.java` — 更新 `p274T03` 断言以验证新版类型感知紧凑 JSON 严格小于旧版全字段紧凑 JSON

---

## 6. Schema 与工程包兼容性（Task D）

- **Timeline Schema 保持 v2**，JSON 字段名与数据类型 100% 不变。
- **向下兼容（新版本读旧文件）**：实测验证旧格式化 JSON、旧 Schema v0/v1 迁移、旧全字段紧凑 JSON 与现有 Format v2 工程包均可无损加载，且迁移落盘后自动切换为新版类型感知紧凑 JSON（`CAP-T13`, `CAP-T14`）。
- **旧版本读新文件**：由于旧版本使用 Gson 默认反射反序列化 `AutomationKeyframeDTO`，缺失字段会保留 DTO 初始默认值（与原未填字段完全一致），但需注意旧版本若不存在新特性不会主动校验缺失字段，本报告不作未经实测的跨历史版本二进制承诺。

---

## 7. 容量测试原始实测数据（Task A & Task I）

同一测试套件（预热 + 3 轮实测）在优化前后对完全相同数据集的实测对比：

| 数据集 | 优化前 UTF-8 字节 | 优化后 UTF-8 字节 | 容量下降 | 优化前 `.director` ZIP | 优化后 `.director` ZIP |
| :--- | ---: | ---: | ---: | ---: | ---: |
| `Audio_1k` | 806,074 B (0.77 MiB) | 225,074 B (0.21 MiB) | **−72.1%** | — | — |
| `Audio_10k` | 8,081,609 B (7.71 MiB) | 2,271,609 B (2.17 MiB) | **−71.9%** | 371,308 B (0.35 MiB) | 335,390 B (0.32 MiB) |
| `Audio_30k` | 24,305,290 B (23.18 MiB) | 6,875,290 B (6.56 MiB) | **−71.7%** | — | — |
| `Audio_50k` | 40,529,520 B (38.65 MiB) | 11,479,520 B (10.95 MiB) | **−71.7%** | 1,846,975 B (1.76 MiB) | 1,668,431 B (1.59 MiB) |
| **`Audio_100k`** | **保存失败（超 64 MiB，约 81.1 MiB）** | **22,987,784 B (21.92 MiB)** | **从超限失败转为 21.92 MiB 成功（~−71.7%）** | — | — |
| `Camera_2k` | 2,216,318 B (2.11 MiB) | 982,318 B (0.94 MiB) | **−55.7%** | — | — |
| `Mixed_10kAudio` | 8,804,399 B (8.40 MiB) | 2,606,259 B (2.49 MiB) | **−70.4%** | 400,561 B (0.38 MiB) | 362,052 B (0.35 MiB) |

> 注：在保持 64 MiB 安全上限不变的前提下，单个工程时间线承载上限从约 **78,000 条音频事件** 提升至约 **280,000+ 条音频事件**。

---

## 8. 保存与加载性能实测对比（中位数 [最小..最大]）

| 数据集 | 优化前 Save (ms) | 优化后 Save (ms) | Save 提升 | 优化前 Load (ms) | 优化后 Load (ms) | Load 提升 |
| :--- | ---: | ---: | ---: | ---: | ---: | ---: |
| `Audio_1k` | 18.25 [15.57..107.04] | 14.37 [5.98..73.28] | −21.3% | 15.38 [6.40..37.53] | 4.88 [3.94..19.42] | **−68.3%** |
| `Audio_10k` | 60.97 [59.84..78.86] | 27.30 [18.55..31.63] | **−55.2%** | 42.02 [39.99..48.51] | 12.80 [11.45..18.91] | **−69.5%** |
| `Audio_30k` | 167.16 [165.99..176.76] | 47.81 [44.42..53.03] | **−71.4%** | 115.18 [112.46..122.96] | 37.93 [30.56..38.67] | **−67.1%** |
| `Audio_50k` | 316.63 [296.90..320.21] | 81.75 [80.65..85.62] | **−74.2%** | 192.46 [170.01..213.13] | 53.34 [50.96..56.18] | **−72.3%** |
| `Audio_100k` | 549.69 (超限失败) | **151.88** [150.71..152.66] | 正常落盘 | N/A | **116.08** [110.71..118.65] | 正常加载 |
| `Camera_2k` | 25.93 [25.12..38.10] | 14.33 [11.94..15.10] | **−44.7%** | 29.05 [21.02..90.56] | 16.32 [15.42..43.19] | **−43.8%** |
| `Mixed_10kAudio` | 68.27 [63.61..68.60] | 28.19 [21.82..30.26] | **−58.7%** | 47.93 [45.04..63.38] | 22.73 [20.89..38.35] | **−52.6%** |

---

## 9. 音频事件完整性（Task E）

- 完整保留 `AudioEvent.id`、`audioSoundId`、`time`（含 `0.0f`）、`audioVolume`（含 `0.0f`）、`audioPitch`（含非默认 `0.5f`）、`audioEnabled`（含 `false`）、`AudioTrack.trackVolume`（含 `0.0f`）、`muted`/`solo`、`AudioTimelineClip.sourceClipId` 与 `boundContainerId`（`CAP-T07`, `CAP-T09 ~ CAP-T11` 实测通过）。
- 用户主动删除生成音频后重新加载不会自动再生（`CAP-T12` 实测通过）。未做任何事件合并、删减或量化。

---

## 10. 其他关键帧完整性（Task F）

- `CameraKeyframe`（含 `PathClipDTO.cameraKeyframes`、Hard Cut `cameraCutTimes`、DOF、Bezier 手柄）、`TimeKeyframe`、`WeatherKeyframe`、`SeasonKeyframe` 均通过 `Save → Load → Save → Load` 语义级字段比对验证（`CAP-T02 ~ CAP-T06`, `CAP-T15`, `CAP-T25` 实测通过）。

---

## 11. 超限与失败保护（Task H）

- `WorldJsonFile` 64 MiB UTF-8 字节上限保持不变；保存受阻或超限时原有文件字节级不变、`AutoSaveManager` dirty 状态与 `SAVE_GUARD` 均完整保留（`CAP-T20`, `CAP-T21`、`p274T04` 实测通过）。

---

## 12. 工程事务与安全回归结果

- `DirectorProjectArchive` 导出导入、严格 Manifest/ZIP 校验、事务日志 SHA-256 校验与双域写保护回归全部通过（`CAP-T22 ~ CAP-T24`, `CAP-T26` 及 `Phase2741ArchiveTransactionHardeningTest` 10/10、`Phase2741ArchiveSafetyFixTest` 15/15、`Phase2741ArchiveSafetyAuditTest` 25/25 全部通过）。

---

## 13. 完整 Gradle 构建结果

执行命令：`.\gradlew.bat test build --rerun-tasks`

| 指标 | 实测结果 |
| :--- | :--- |
| 构建状态 | **`BUILD SUCCESSFUL`**（耗时 `1m 59s`） |
| 测试套件 (Suites) | **486** |
| 测试总数 (Total) | **2,994** |
| 通过 (Passed) | **2,991** |
| 失败 / 错误 | **0 / 0** |
| 跳过 (Skipped) | **3**（原有 FFmpeg 集成测试） |
| `Phase2741R2SerializationCapacityTest` | 14 / 14 通过（0.343s） |
| `Phase2741R2CapacityBenchmarkTest` | 1 / 1 通过（56.236s，含 100k × 3 轮全量基准） |
| `Phase2741TimelinePersistenceAuditTest` | 11 / 11 通过（1.423s） |
| `Phase2741ArchiveTransactionHardeningTest` | 10 / 10 通过（0.111s） |

---

## 14. 冻结模块保护情况

B.3 渲染管线、Sodium/Iris 兼容、大型容器虚实方块交接、容器动画/唯一性/二维拖拽、音频 A2 自动拆轨与生成播放、相机插值与硬切、环境运行时、UX.1 定位、视频导出核心、A-R2 事务核心与演员系统运行时及演员 DTO 均 **0 修改**。

---

## 15. 剩余容量瓶颈分析（Task G）

- **`ClipDTO` / `TrackDTO` / `PathClipDTO` 审查结论**：
  - 在 `Mixed_10kAudio`（2.49 MiB）中，10,000 条 `AudioEvent` 占 **2.17 MiB（87%）**，500 条 `CameraKeyframe` + 20 条 `PathClip` 关键帧占 **~0.25 MiB（10%）**，其余 7 条 `TrackDTO`、20 条 `ClipDTO`、150 条环境关键帧合计仅 **~0.07 MiB（<3%）**。
  - `ClipDTO` 的跨类型冗余（如 `sequenceParams`）仅在片段数量达到数千个时才有可观占比，当前典型工程片段数在数十至数百量级，总占用 < 100 KiB。
  - 按 Task G 原则（仅在存在明显容量贡献时才实施附加优化），本轮**不对 `ClipDTO` / `TrackDTO` / `PathClipDTO` 做额外修改**，避免无收益风险。

---

## 16. 是否有必要继续进行容量优化

**建议到此为止，暂无需继续深入容量重构**：
- 音频主导工程体积已下降 **71.7% ~ 72.1%**（远超 60% 目标），混合工程下降 **70.4%**，保存/加载耗时均下降 **55% ~ 74%**；
- 64 MiB 安全上限在不放宽的情况下已可稳定承载 **100,000+ 条音频事件（仅 21.92 MiB）**；
- 后续无需引入二进制格式、分文件存储或流式 Gson 重构，可直接按路线进入 **Phase 2.7.4.2（工程加载与世界隔离）**。

---

## 17. 真机验收清单

1. 打开既有旧工程存档，确认时间线、相机、天气、季节、音频事件及音轨音量完整加载无异常；
2. 按 `Ctrl+S` 保存后打开 `saves/<world>/director/timeline_model.json`，确认 `AudioEvent` 不再包含 `rainStrength`、`worldTimeTicks`、`seasonHumidity` 等无关字段；
3. 将包含大量方块音效的工程另存为 `.director` 并重新打开，验证播放与视频导出音量、音效时间点完全一致。
