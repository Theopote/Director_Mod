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

| Dependency | Version |
|------------|---------|
| Minecraft | 1.21.10 |
| Fabric Loader | ≥ 0.18.4 |
| Fabric API | 0.138.4+1.21.10 |

> Check [fabricmc.net/develop](https://fabricmc.net/develop) for the latest compatible versions.

## Installation

1. Install [Fabric Loader](https://fabricmc.net/use/installer/) for Minecraft 1.21.10.
2. Download [Fabric API](https://modrinth.com/mod/fabric-api) and place it in your `mods/` folder.
3. Place the Director `.jar` file in your `mods/` folder.
4. Launch Minecraft with the Fabric profile.

## Building from Source

**Prerequisites:** JDK 21, Git

```bash
git clone https://github.com/Director/director.git
cd director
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
