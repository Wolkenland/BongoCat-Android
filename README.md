# BongoCat 手机版（Android 移植）

> **🤖 AI 项目说明**
> 本仓库是一个 **AI 项目**：代码与文档全部由 AI（大语言模型）在人类提出需求、反复测试反馈的过程中生成和迭代，
> 人工负责需求、真机测试与决策。代码可读、可构建，但请不要默认它经过传统人工工程评审。
> 仓库描述与话题（Topics）同样标注了 `ai-generated`，请据此评估后再使用。

把 PC 桌宠 [BongoCat](https://github.com/vladelaina/BongoCat)（C / SDL3 / OpenGL + Live2D）
移植成**可直接装到安卓手机上的 APK**：桌面透明置顶悬浮窗 + Live2D 渲染 + 模型导入 + 动作/表情面板 + 视线跟随。

- 包名：`com.bongocat.mobile`
- minSdk 24（Android 7.0+）/ targetSdk 33
- 当前版本：1.0.118（versionCode 119）

> 本仓库**只放源码**，不含成品 APK、编译用的二进制 jar、签名 keystore 和第三方 Live2D 渲染库，
> 这些都需要你自备（见下面「构建」）。

---

## 技术路线

不用 Gradle、不用 Android Studio，`tools/build.sh` 走一条手工流水线：

```
aapt2 compile/link  →  javac  →  d8  →  zip 打包  →  zipalign  →  apksigner
```

App 结构：

| 路径 | 作用 |
| --- | --- |
| `app/src/main/java/com/bongocat/mobile/OverlayService.java` | 置顶悬浮窗服务，Live2D 舞台与面板的宿主 |
| `app/src/main/java/com/bongocat/mobile/MainActivity.java` | 主界面：模型库、导入、设置 |
| `app/src/main/java/com/bongocat/mobile/Importer.java` | 模型压缩包解析与导入（挑封面、装进私有目录） |
| `app/src/main/java/com/bongocat/mobile/AssetServer.java` | 本地 http 服务，给 WebView 提供 assets 与模型文件 |
| `app/src/main/java/com/bongocat/mobile/PetWebView.java` / `WebViews.java` | WebView 封装与 JS 桥 |
| `app/src/main/java/com/bongocat/mobile/ModelStore.java` | 已导入模型清单 |
| `app/src/main/java/com/bongocat/mobile/FaceTracker.java` | 摄像头面捕（可选） |
| `app/src/main/java/com/bongocat/mobile/TouchAccessibilityService.java` | 无障碍服务：把点击/按键转成宠物动作 |
| `app/src/main/java/com/bongocat/mobile/ShizukuRawTouch.java` | Shizuku 通道的原始触摸转发 |
| `app/assets/web/` | 桌面端渲染层：Live2D 舞台、动作面板、主题（HTML/CSS/JS） |
| `app/assets/models/` | 模型目录与卡片图标（内置模型已移除，只留索引） |
| `tools/build.sh` | 构建脚本 |

## 构建

依赖：

- JDK 17（`JAVA_HOME` 指向它）
- Android build-tools 29.0.3（提供 `aapt2` / `zipalign` / `apksigner`）
- Python 3（`tools/package.py` 负责把 dex 塞进 APK）
- 需要自备以下文件（**不入库**）：
  - `tools/android29.jar`、`tools/r8.jar` —— 来自 Android SDK / R8 发行包
  - `tools/shizuku/api12.jar`、`provider12.jar`、`shared12.jar` —— [Shizuku](https://github.com/RikkaApps/Shizuku) 的 AIDL 编译产物
  - `app/assets/lib/` 下的三个渲染库（见下）

```bash
export JAVA_HOME=/path/to/jdk-17
bash tools/build.sh          # 产物在 out/
```

签名：

```bash
keytool -genkeypair -keystore tools/bcm.jks -alias bcm -keyalg RSA -keysize 2048 -validity 10000
# 口令自己定，不要提交 keystore；升级覆盖安装必须用同一个签名
```

### 第三方前端库（`app/assets/lib/`，需自备）

| 文件 | 来源 | 许可 |
| --- | --- | --- |
| `pixi.min.js` | [pixi.js](https://github.com/pixijs/pixijs) | MIT |
| `pixi-live2d-display.cubism4.min.js` | [pixi-live2d-display](https://github.com/guansss/pixi-live2d-display) | MIT |
| `live2dcubismcore.min.js` | Live2D Cubism SDK for Web | Live2D 专有许可，**不随本仓库分发** |

把这三个文件放进 `app/assets/lib/` 即可构建。Live2D Cubism Core 的再分发受 Live2D 许可约束，请自行获取并遵守其条款。

## 许可证

本项目以 **AGPL-3.0** 发布（见 [LICENSE](LICENSE)），与上游 [BongoCat](https://github.com/vladelaina/BongoCat) 保持一致。
二次分发（包括以网络服务形式提供）请遵守 AGPL-3.0 的开源义务，并保留对上游项目的署名。

## 致谢

- [vladelaina/BongoCat](https://github.com/vladelaina/BongoCat) —— 桌面版原作与全部设计灵感
- [Shizuku](https://github.com/RikkaApps/Shizuku) —— 原始触摸通道
- Live2D、pixi.js、pixi-live2d-display —— 渲染

完整版本记录见 [CHANGELOG.md](CHANGELOG.md)。
