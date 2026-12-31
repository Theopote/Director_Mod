# Director

A professional cinematic toolset mod for Minecraft (Fabric), designed for machinima creators, cinematic filmmakers, and content producers who want fine-grained control over camera movement, actor animation, and scene composition inside Minecraft.

## Scope

**Director is a single-player / local integrated-server tool.** It is intended for solo worlds and offline machinima workflows.

- **No multiplayer sync** — there is no custom client–server packet layer; timeline, containers, actors, and editor state are not replicated to remote players.
- **Not supported on dedicated multiplayer servers** — installing the mod on a server for shared cinematic editing is out of scope.
- **Integrated server is sufficient** — single-player and "Open to LAN" with only the local editor using Director is the expected setup.

If you need collaborative editing across clients, that would require a separate networking design and is not planned for this mod.

## Features

### Camera System
- **Camera Path Editing** — Create and edit smooth camera trajectories using keyframe-based spline paths. Drag keypoints directly in the 3D world with gizmo handles.
- **Safe Frame Overlay** — Displays composition guides (safe areas, rule-of-thirds grid, center cross, letterbox mask) rendered directly on the Minecraft screen in the correct aspect ratio.
- **Camera Preview** — Preview the active camera view with viewport aspect-ratio fitting/filling.
- **External Window Support** — Detach the Director UI into a separate floating window while keeping all overlays on the Minecraft screen.

### Timeline & Keyframing
- **Non-linear Timeline** — A full-featured timeline panel with track lanes, keyframe editing, and playback controls.
- **Snapping & Undo Shortcuts** — Snap keyframes to grid and use Ctrl+Z/Ctrl+Y for timeline edits, container operations, and direct 3D camera-path or actor-gizmo transforms.
- **Container-based Scenes** — Group cameras, actors, and props into named containers/scenes. Persist and reload scene state.
- **Audio Track Support** — Reference audio tracks alongside camera and actor tracks.

### Actor System
- **Actor Tracks** — Attach keyframed animation data to Minecraft entities (actors).
- **Actor Gizmo** — Select and transform actors in the 3D world using move/rotate gizmos.
- **Path Visualization** — Visualise actor movement paths with cubic spline rendering.
- **Entity Clip Sampler** — Play back authored entity motion and action clips.

### Toolset
| Tool | Description |
|------|-------------|
| Camera Path Edit | Edit camera spline control points in 3D space |
| Actor Select | Click an actor in the world to select it |
| Actor Path | Edit actor movement paths |

### UI
- **ImGui-based Interface** — Dockable, resizable panels built on top of imgui-mc.
- **Properties Panel** — Context-sensitive properties for the selected object (camera, actor, container, group).
- **Selection Filter** — Filter what types of objects can be selected in the viewport.
- **Selection History** — Navigate backward and forward through selection history.
- **Render Settings** — Control render resolution, aspect ratio, and export options.
- **Status Bar** — Real-time display of playback position, active tool, and mod state.

## Requirements

| Dependency | Version | Required |
|------------|---------|----------|
| Minecraft | 1.21.10 | Required |
| Java Runtime | Java 21 (≥ 21) | Required |
| Fabric Loader | ≥ 0.18.4 | Required |
| Fabric API | ≥ 0.138.4+1.21.10 | Required |
| FFmpeg | Any recent build with `libx264` + `aac` (`libvpx-vp9` + `libopus` for WebM) | Optional (only needed for MP4/WebM video export) |
| Sodium / Iris | Verified on Windows x64 with Sodium + Iris 1.9.7 + BSL | Optional (Director runs without them; OptiFabric is incompatible) |

> **Platform Status**: ImGui native libraries for Windows/Linux/macOS are bundled in the JAR, but current end-to-end client verification covers **Windows x64** only. Linux and macOS (including Apple Silicon) have not yet been runtime-verified.
> Check [fabricmc.net/develop](https://fabricmc.net/develop) for the latest compatible Fabric versions.

## Installation

1. Install **Java 21** and [Fabric Loader](https://fabricmc.net/use/installer/) (`≥ 0.18.4`) for Minecraft `1.21.10`.
2. Download [Fabric API](https://modrinth.com/mod/fabric-api) (`≥ 0.138.4+1.21.10`) and place it in your `mods/` folder.
3. Place `director-<version>.jar` in your `mods/` folder (ImGui bindings and natives are bundled via Jar-in-Jar).
4. *(Recommended)* Allocate `4G–8G` JVM heap (`-Xmx8G -Xms2G` recommended for large container projects).
5. *(Optional, for MP4/WebM export)* Install **FFmpeg** separately (FFmpeg is **not** bundled in the mod JAR). Place `ffmpeg.exe` / `ffmpeg` in your game directory (e.g. `.minecraft/ffmpeg.exe` or `.minecraft/ffmpeg/bin/ffmpeg.exe`), add it to your system `PATH`, or pass `-Ddirector.ffmpeg=<full-path>`. Editing, previewing, and PNG sequence export work without FFmpeg.
6. Launch Minecraft with the Fabric profile.

## Backup, Troubleshooting & Known Limitations

- **Project & Asset Backups**: Projects and world-scoped assets are stored under your world save's `director/` folder (plus `.director` snapshot archives exported via Save As). Back up your world save and `.director` archives regularly before major edits.
- **Logs & Diagnostics**: Runtime errors, missing audio/asset warnings, and FFmpeg diagnostics are written to Minecraft's `logs/latest.log`.
- **Known Limitations**:
  - Single-player / local integrated server only (`environment: client`); dedicated multiplayer servers are not supported.
  - Video export mixes Director timeline audio tracks and actor animation `PLAY_SOUND` cues offline; vanilla Minecraft ambient/BGM/weather sounds are intentionally excluded.
  - Built-in Depth of Field has been verified on Vanilla, Sodium, and Iris 1.9.7 + BSL; unverified shader packs automatically fall back safely.
  - Extreme-scale projects (hundreds of thousands to 1M blocks, 64+ actors, 4K shaders) depend heavily on host GPU/VRAM and CPU hardware.

## Building from Source

**Prerequisites:** JDK 21, Git

```bash
git clone https://github.com/Theopote/Director_Mod.git
cd Director_Mod
./gradlew build
```

The compiled jar will be in `build/libs/`.

To run a development client:

```bash
./gradlew runClient
```

## Usage

### Opening the Director UI

Use the in-game command or assigned keybind to open the Director panel. The UI can be docked, undocked, or detached into an external floating window.

### Camera Path Workflow

1. Open the **Camera Path Edit** tool from the toolbar.
2. Create a custom path clip on the timeline and add the initial points there. **Double-click** an existing custom path curve in the viewport to insert a point.
3. **Click** an existing point to select it; **drag** to move it with the axis gizmo.
4. **Box-select** by dragging in empty space to select multiple points.
5. Press **Delete** to remove selected points. Confirm when deleting multiple points. Use **Ctrl+Z** to restore them.
6. Press **Play** in the timeline to preview the camera motion.

### Scene Containers

Scenes are organized as *containers*. Each container holds tracks for cameras, actors, and audio. Use the **Container Panel** to create, rename, and switch between containers.

## Project Structure

```
src/main/java/com/director/
├── actor/          Entity actor system (data, registry, clips)
├── client/         Client-side controllers, gizmos, renderers
│   ├── gizmo/      3D gizmo handles (axis, plane, rotation)
│   └── renderer/   HUD overlay renderers (safe frame, path selection)
├── command/        Minecraft commands
├── config/         Mod configuration
├── core/           Core container and scene state management
├── export/         Video export pipeline
├── mixin/          Fabric mixins (HUD injection, etc.)
├── timeline/       Timeline domain model, playback, persistence
├── ui/             ImGui UI system
│   ├── camera/     Camera path edit tool and controller
│   ├── panels/     All editor panel implementations
│   ├── timeline/   Timeline engine (tracks, keyframes, playback)
│   └── tools/      Editor tool registry and implementations
└── world/          World-side persistence and entity helpers
```

## Contributing

Contributions are welcome. Please follow these guidelines:

- Open an issue before starting work on a large feature.
- Keep commits focused and atomic.
- Follow the existing code style (no extra blank lines, concise Javadoc).
- Run `./gradlew check` before submitting a pull request.

## License

This project is licensed under the **Apache License 2.0**. See [LICENSE](LICENSE) for the full text.


## 开发阶段功能边界

- 演员运动当前通过时间线片段和关键帧编排，尚未提供游戏实体运动录制功能。
- 排序由序列的 Flow、Fill、权重等参数控制；旧的 ordering 自由文本不参与播放。
- 导出仅复制时间线引用的项目动画资产。被引用资产无效时点名失败，避免生成缺失动画的成片。
- MP4 磁盘检查按 1080p30 约 50 Mbps 缩放估算，另计音频和余量。这是保守规划值，实际 CRF 文件体积随场景变化，不保证固定码率。
- 视频按帧序号和设定 FPS 采样；实时性能不足只会延长导出时间。此保证针对时间线采样，不代表所有原版或第三方实时效果都已离线确定化。
- 超采样支持关闭、1.5×、2×（宽高倍率），自动使用实验性离屏渲染，再滤波缩小到输出尺寸。2× 约需处理四倍像素；实际渲染宽高限制为 8192，并检查 GPU 纹理尺寸上限。
- “每帧等待场景就绪”默认关闭。开启后保持当前时间，等待相机周围区块、地形、组合交接队列和自定义模型资源重载就绪，并要求连续两次世界渲染通过检查；区块按客户端与服务器较小视距减 2 的圆形范围检查，排除流式加载边界及不会发送的四角。单帧等待默认 60 秒，可设 10–300 秒，支持取消及超时诊断。
- 场景等待检查客户端已接收区块、现有地形构建状态及 Director 自定义模型重载，不会强制服务器发送相机沿途区块，也不保证第三方异步贴图或时域后处理已收敛。远离玩家的镜头可能超时，需要先保证区块已加载或降低渲染距离。
- 玩家相机在首次导出世界渲染时固定实际位置、朝向和 FOV，直至导出结束；等待不会因玩家实体继续移动而改变镜头。离屏投影和裁切沿用输出画幅，避免 1.5× 奇数尺寸取整改变构图。
- 游戏内验收：限帧到 40 FPS 后导出 60 FPS，对比镜头时间点；分别以关闭、1.5×、2× 导出同一构图，检查尺寸、锯齿和窗口恢复；在首帧、切镜、未加载区块处验证等待、取消和超时。GPU 画质与显存表现仍须在实际客户端验收。

## 导出序列与后期通道

- PNG 序列自动按输出尺寸离屏渲染。每帧通过临时文件发布，随后提交 PNG / EXR 的 SHA-256 校验记录；取消或失败保留已经提交的帧。勾选“继续已有 PNG 序列”后，校验项目、资源定义、世界标识、渲染距离、时间范围、尺寸及配置，重渲染缺失或损坏帧。恢复时沿用清单保存的玩家镜头。世界方块、外部贴图和资源包须保持不变；这不是世界快照恢复功能。
- 输出目录包含 `export.json`、`frame_00001.png`、逐帧 `.json` 校验记录，以及可选的同号 `.exr`。不要手动修改清单；新建导出会把同名旧目录归档为 `.previous-UUID`，原结果保留，归档占用的空间需自行管理。
- WebM 使用 VP9，音频使用 Opus；透明背景也可用于 PNG。透明模式是演员／动画容器叠加层，隐藏原版地形、普通实体、方块实体、天空、天气和雾；不包含世界遮挡与接地阴影。颜色读回后转为直通 Alpha，透明留边与超采样保留透明度。播放器和剪辑软件须支持 WebM Alpha；解码验证应指定 `libvpx-vp9`。
- 深度目前与 PNG 序列同时输出：32 位浮点 EXR，`Z` 为相机到不透明表面的直线距离，单位为世界坐标单位；`Y` 是兼容读取用的同值通道。天空和画幅外留边为正无穷，透明表面和粒子不保证具有深度。按实际逆投影重建，采用最近像素采样，不对深度做 sRGB 滤波。通道导出关闭内置景深，在手部渲染清除深度前抓取颜色与深度。
- EXR 当前无压缩，两个 FLOAT32 通道约 8 字节/像素，另计颜色与文件头；磁盘检查包含这部分开销。
- FFmpeg 查找顺序为 `-Ddirector.ffmpeg=完整路径`、游戏根目录及其 `ffmpeg/`、`ffmpeg/bin/`、`bin/`、`tools/`、`director/`、`native/`，最后是系统 PATH。其他解压目录请显式指定路径。
- 回归：`./gradlew test`；真实 VP9 测试设置 `DIRECTOR_TEST_FFMPEG` 为 FFmpeg 路径；实际客户端/GPU 验收使用 `./gradlew runClientGameTest`，在专用测试世界中运行，不使用日常存档。
