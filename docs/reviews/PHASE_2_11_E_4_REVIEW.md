# Phase 2.11-E.4 — 发布前兼容性、独立构建、安装环境与发布准备专项审查报告

> **工作原则**：Audit First、Fix Only Confirmed Issues（不重构核心功能，不擅自升级 Minecraft/Fabric/Gradle/Loom 版本，不擅自修改 `mod_version`/许可证/创建 Git Tag 或 GitHub Release，不接管并行开发中的群演模块，不自行进入 Phase 2.11-E.R）
> **前置状态**：
> - Phase 2.11-E.3（大型工程性能、资源占用与长期运行稳定性）：**CONDITIONAL PASS / FROZEN**（用户粗略真机验收基本通过，已更新 `docs/reviews/PHASE_2_11_E_3_REVIEW.md`；不虚构具体通过项目数，保留全部未测极限/30 分钟长时观察项）
> - 跨阶段保留事项：E.3/2.11-B 百万方块/64 演员/4K+BSL 显存/30 分钟长时稳定、D.3 选择边界测试、删除演员后灯光解绑及 Undo 真机补测、以及并行群演系统独立专项

---

## 1. 实际审查基准 SHA 与并行开发工作区状态

- **实际审查基准 HEAD**：`f5b1c32234914d25a995ca6b0dfb4f8a1e0d7245`（`Phase 2.11-E.3: pre-release performance audit, bounded diagnostics dedup, tiered stress benchmarks, and review report`）
- **并行开发工作区状态（全程严格保护，零修改、零回退、零暂存、零提交）**：
  - `M src/main/java/com/director/actor/animation/ActorPerformance.java`
  - `M src/main/java/com/director/ui/actor/pose/CrowdTraffic.java`
  - `M src/main/java/com/director/ui/actor/pose/EnsembleAvoidance.java`
  - `M src/main/java/com/director/ui/actor/pose/EnsemblePreview.java`
  - `M src/main/java/com/director/ui/actor/pose/SequenceRoutes.java`
  - `M src/main/java/com/director/ui/actor/pose/SequenceTerrain.java`
  - `?? src/main/java/com/director/ui/actor/pose/SequenceDetour.java`
- **发布条件声明**：由于上述并行群演系统尚未合并完成，**现阶段不宣称整个项目已达到最终正式发布条件**；本报告提供的是当前基线（`f5b1c322`）的发布候选就绪评估。

---

## 2. Minecraft、Fabric 与 Java 实际支持矩阵

核查 `build.gradle`、`gradle.properties`、`fabric.mod.json`、`director.client.mixins.json` 及实际编译字节码：

| 项目 | 实际配置 / 实测值 | 说明 |
|---|---|---|
| **Minecraft 版本** | `1.21.10`（`fabric.mod.json`: `~1.21.10`） | 仅限 1.21.10，不宣称跨版本支持 |
| **Yarn 映射** | `1.21.10+build.3` | — |
| **Fabric Loader** | `>=0.18.4` | 必选依赖 |
| **Fabric API** | `>=0.138.4`（构建基线 `0.138.4+1.21.10`） | 必选依赖 |
| **Gradle / Loom** | Gradle `9.9.4` / Fabric Loom `1.14.10`（`1.14-SNAPSHOT`） | — |
| **构建 JDK** | 本机 `OpenJDK 25.0.4.1 LTS` | 通过 `options.release = 21` 强制面向 Java 21 API 与字节码编译 |
| **实际运行所需 Java** | **Java 21（`>=21`）** | 实测干净 JAR 中全部 `com/director/**/*.class` 的 class file major version 均为 **`65`（Java 21）**，无需用户安装 JDK 25 |
| **运行环境声明** | `environment: "client"` | 明确为单人 / 本地集成服务端创作模组，不宣称支持独立多人专用服务器 |
| **当前版本与命名** | `mod_version = 1.0.0`，产物 `director-1.0.0.jar` | 保持原值未擅自改动；`fabric.mod.json` 由 `processResources` 自动替换 `${version}` |

---

## 3. 必选与可选依赖及渲染兼容性

| 类别 | 依赖 / 模组 | 分发与隔离机制 |
|---|---|---|
| **必选外部依赖** | `fabricloader >= 0.18.4`、`fabric-api >= 0.138.4`、`minecraft ~1.21.10`、`java >= 21` | 声明于 `fabric.mod.json#depends` |
| **内置 Jar-in-Jar 依赖** | `imgui-java-binding:1.86.12`、`imgui-java-lwjgl3:1.86.12`（排除 `org.lwjgl` 避免与 MC 冲突）、`imgui-java-natives-{windows,linux,macos}:1.86.12` | 通过 Gradle `include(...)` 自动打入 `META-INF/jars/`，普通用户仅放主 JAR 即可运行 |
| **冲突声明** | `optifabric: "*"` | 声明于 `fabric.mod.json#breaks` |
| **可选渲染模组：Sodium** | 可选；`DirectorMixinPlugin.shouldApplyMixin()` 严格检查 `FabricLoader.getInstance().isModLoaded("sodium")` | 未安装 Sodium 时所有 `com.director.mixin.sodium.*` Mixin 不加载，Vanilla 客户端零依赖崩溃 |
| **可选渲染模组：Iris** | 可选；`IrisDepthOfFieldCompat` 与 `IrisTerrainCompat` 均通过 `Class.forName(...)` 延迟反射探测 | 已实机验证 Vanilla、Sodium、Iris 1.9.7 + BSL；其他未验证光影包自动安全回退 |

---

## 4. ImGui 原生库与操作系统支持范围

实测检查干净 JAR 内 `META-INF/jars/imgui-java-natives-*.jar`：
- `imgui-java-natives-windows-1.86.12.jar` → `io/imgui/java/native-bin/imgui-java64.dll`（**Windows x64 — 已实机验证**）
- `imgui-java-natives-linux-1.86.12.jar` → `io/imgui/java/native-bin/libimgui-java64.so`（已打包，**尚未在 Linux 实机运行验证**）
- `imgui-java-natives-macos-1.86.12.jar` → `io/imgui/java/native-bin/libimgui-java64.dylib`（已打包，**尚未在 macOS / Apple Silicon ARM64 实机运行验证**）
- 字体资源 `assets/director/fonts/NotoSansSC-Regular.ttf` 与 `director.ttf` 随 JAR 内置，不依赖操作系统绝对字体路径。
- **诚实声明**：当前仅确认 **Windows x64** 完整支持，不宣称 Linux 或 macOS 已通过实机验证。

---

## 5. FFmpeg 发现机制、首次启动与路径可移植性

- **FFmpeg 分发策略**：**不随 Mod JAR 分发**，无自动网络下载器；未安装 FFmpeg 完全不影响 Director 编辑、预览与 PNG 序列导出。
- **发现顺序**（`FFmpegLocator`）：
  1. JVM 属性 `-Ddirector.ffmpeg=<完整路径>`
  2. 游戏根目录相对子路径（`ffmpeg.exe` / `ffmpeg/ffmpeg.exe` / `ffmpeg/bin/ffmpeg.exe` / `bin/` / `tools/` / `director/` / `native/` 及非 Windows 对应 `ffmpeg`）
  3. 系统 `PATH`
- **首次启动与配置恢复**（`DirectorConfig`）：无历史配置时自动创建 `config/` 与 `config/director.json`；配置为空或损坏时捕获异常并安全回退 `new ConfigData()`，绝不触碰或删除用户工程文件。
- **音频缺失提示语义（复查 E.2）**：缺失/损坏 `soundId` 会按 ID 去重输出 `WARN` 日志并在混音结束后输出汇总警告；当前设计允许跳过缺失音效继续完成导出（以静音代替），不崩溃不阻断其余音轨，用户可在 `logs/latest.log` 定位具体缺失 ID。

---

## 6. 干净 Git 快照独立构建 vs 当前工作区构建

严格区分两套构建结果，不混淆：

### A. 干净 Git 快照独立构建（不含 7 个未提交并行文件）
- **方式**：使用独立 detached Git worktree（`d:\development\DC\director_e4_clean_wt`）检出纯净提交 `f5b1c32234914d25a995ca6b0dfb4f8a1e0d7245`，执行 `.\gradlew.bat --no-daemon clean test remapJar`（零修改、零 stash、零复制未提交文件）。
- **构建结果**：**`BUILD SUCCESSFUL in 2m 53s`**
- **自动化测试**：**659** 套件，**4,618** 用例（**4,612** 通过 / **0** 失败 / **0** 错误 / **6** 跳过）
  - 说明：干净 worktree 中不存在本地未追踪的 `run/ffmpeg.exe`，因此 2 项真实 FFmpeg 集成测试按 `Assumptions.assumeTrue` 优雅跳过（4 既有环境跳过 + 2 无本地 FFmpeg 跳过 = 6 跳过），证明干净源码**零依赖**未提交并行文件、本地绝对路径或本地 `run/ffmpeg.exe`。
- **干净快照产物**：`director-1.0.0.jar`
  - 大小：`23,559,994 bytes`（**22.47 MiB**）
  - SHA-256：`77F4A5009773D5FFC5AD134F20805EFB6A5CFF70B2511D495CBF5C9193670ADC`

### B. 当前开发工作区构建（含 E.4 新增测试 + 7 个未提交并行群演文件）
- **命令**：`.\gradlew.bat --no-daemon test remapJar`
- **构建结果**：**`BUILD SUCCESSFUL in 2m 12s`**
- **自动化测试**：**660** 套件，**4,622** 用例（较 E.3 增加 +4 项：**4,618** 通过 / **0** 失败 / **0** 错误 / **4** 既有环境跳过；含本机 `run/ffmpeg.exe` 真实集成测试通过）
- **工作区产物**：`build/libs/director-1.0.0.jar`
  - 大小：`23,568,376 bytes`（**22.48 MiB**）
  - SHA-256：`E93476C7AE4EEBF2C0FC2C657B05751BB14D6198D0168AA622A26D84DC776BF7`

> 注：本轮 E.4 未修改任何生产 Java 源码或打包资源（仅补充 `README.md`、测试与审查文档），因此干净提交快照 `f5b1c322` 的生产字节码与资源内容代表本阶段纯净发布候选包。

---

## 7. 发布 JAR 内容完整性审查（基于干净快照产物）

- **总条目数**：`2,998`
- **字节码版本**：全部 `com/director/**/*.class` 均为 **`major version 65`（Java 21）**
- **核心元数据与资源**：
  - `fabric.mod.json`（`id=director`、`version=1.0.0`、`environment=client`、`license=Apache-2.0`）
  - `director.client.mixins.json`
  - `LICENSE_director`
  - `assets/director/icon.png`（存在）
  - 着色器：`camera_dof.{vsh,fsh}`、`occlusion_surface.{vsh,fsh}`
  - 字体：`NotoSansSC-Regular.ttf`、`director.ttf`
  - 语言文件：`en_us.json`、`zh_cn.json`（对称完整）
  - `META-INF/jars/`：5 个 ImGui 绑定与三平台原生库 JAR 齐全
- **泄漏检查**：**0 项泄漏**（无测试类、无 `.log`、无 `.idea`/`.vscode`、无存档、无凭据/Token；`com/director/` 下 3 个 `*Test.class` 为生产点击命中测试类 `TimelineHitTest` / `TimelineTrackHitTest` / `TimelineRenderHitTest`）。
- **P3 观察项（记录不修改）**：JAR 顶层包含 `logback.xml`（Minecraft 使用 Log4j2，运行时无副作用）。

---

## 8. 第三方依赖与许可证观察项

| 依赖 / 资源 | 分发方式 | 许可证 / 人工确认项 |
|---|---|---|
| Director 主体代码 | `director-1.0.0.jar`（内含 `LICENSE_director`） | `Apache-2.0`（与 `LICENSE` 及 `fabric.mod.json` 一致） |
| `imgui-java-*` (`1.86.12`) | Jar-in-Jar（`META-INF/jars/`） | Apache-2.0 / Dear ImGui MIT（各自内嵌 JAR 元数据） |
| `NotoSansSC-Regular.ttf`、`director.ttf` | 内置资源 | **待人工确认**：正式公开发布前请核实随 JAR 再分发字体对应的 OFL / 图标字体许可证声明文件是否需一并附入 `THIRD_PARTY_NOTICES` |
| `FFmpeg` | **不分发**（用户自行安装） | 无模组内再分发许可证义务 |
| `Fabric Loader` / `Fabric API` / `Gson` | 外部运行环境提供 | Apache-2.0 |

---

## 9. 已确认问题、修改文件列表与新增自动化测试

- **已确认 P0 / P1 缺陷**：**0 项**。
- **已确认 P2 文档缺口（已补齐）**：`README.md` 补充了 Java 21 运行要求、FFmpeg 安装与查找路径说明、Windows x64 平台验证范围、Sodium/Iris 兼容范围、工程备份建议、日志位置（`logs/latest.log`）与已知限制（未将并行群演标为已发布功能）。
- **修改文件列表**：
  - `docs/reviews/PHASE_2_11_E_3_REVIEW.md` — 登记 E.3 为 `CONDITIONAL PASS / FROZEN`
  - `README.md` — 补齐普通用户安装、FFmpeg、兼容性、备份与已知限制说明
  - `src/test/java/com/director/config/Phase211E4ReleaseReadinessTest.java` — 新增 4 项发布就绪行为测试（损坏/空配置恢复且不触碰用户工程、缺失 FFmpeg 校验、核心元数据与资源完整性、Sodium 可选 Mixin 严格门控）
  - `docs/reviews/PHASE_2_11_E_4_REVIEW.md` — 本审查报告

---

## 10. 独立客户端安装测试情况与已知限制

- **独立客户端安装测试状态**：**未执行（当前为无头自动化环境，无法启动真实 Minecraft 图形客户端）**，绝不以 Gradle 单元测试冒充独立客户端安装验收。
- **已知限制**：
  1. 仅支持单人 / 本地集成服务端（`environment: client`），不支持独立多人专用服务器；
  2. 仅完成 Windows x64 实机验证，Linux / macOS（含 ARM64）尚未实机验证；
  3. 需用户自行安装 FFmpeg 方可导出 MP4 / WebM；
  4. 并行开发中的 7 个群演/绕行文件尚未收口合并，需在独立专项完成后重新产出最终发布候选包。

---

## 11. 发布前仍需完成的事项与 Phase 2.11-E.4 真机验收清单

### 发布前待办
1. 完成下方独立客户端安装真机验收；
2. 人工确认内置字体（`NotoSansSC-Regular.ttf`、`director.ttf`）的第三方许可证声明要求；
3. 待并行群演系统开发收口并完成独立专项审查后，以最终候选 SHA 重新执行干净快照 `clean test remapJar`；
4. 进入 Phase 2.11-E.R 最终综合创作验收，并在用户确认版本号后再创建 Git Tag / GitHub Release。

### Phase 2.11-E.4 独立客户端真机验收清单
- [未确认] 在**独立空白游戏实例**（非 IDE `runClient`）中安装 Java 21 + Minecraft 1.21.10 + Fabric Loader ≥0.18.4 + Fabric API ≥0.138.4 + 干净构建的 `director-1.0.0.jar`，无历史 `config/director.json` 时正常启动并自动生成默认配置
- [未确认] **不安装 Sodium / Iris（纯 Vanilla + Fabric API）** 启动并打开 Director，创建容器/演员/摄像机/灯光、保存并重开工程无崩溃
- [未确认] **不安装 FFmpeg** 时 Director 全部编辑、预览与 PNG 序列功能正常；点击 MP4 导出时给出明确错误提示且不崩溃
- [未确认] 配置 FFmpeg（放置于游戏目录或系统 PATH）后，无需重装模组即可立即正常导出短视频并可正常播放
- [未确认] **安装 Sodium + Iris 1.9.7 + BSL** 的独立实例中，Director 界面、景深、容器建造与短视频导出均正常
- [未确认] 退出并重启独立客户端，再次加载先前保存的工程，对象、时间线与素材引用完好无损

---

## 12. 阶段收口结论

- Phase 2.11-E.4 兼容性、干净快照独立构建、JAR 字节码与内容完整性审查、安装文档补齐与发布就绪回归测试均已完成。
- 本轮已停止推进，**不自行进入 Phase 2.11-E.R，不创建 Git Tag 或 GitHub Release**，等待用户复核与独立客户端真机验收。
