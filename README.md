# LiXin-ElectricityQuery

上海立信会计金融学院新苑学生公寓寝室剩余电量查询工具，支持 Windows 和 Android。
作者：顾佳俊 23级金融科技 联系微信：AL-0729-zK

## 功能

- 支持新苑 1 至 6 号楼，通过楼号和房间号查询寝室剩余电量。
- Windows 和 Android 使用同一份房间映射，运行时不需要读取 CSV 文件。
- 每次收到响应后等待 3 秒，再串行发出下一次请求。
- 剩余电量小于零、等于零和大于零时分别显示为红色、黄色和绿色。
- 请求或响应发生异常时，按单行格式输出错误信息、原始请求和原始响应。
- Android 切换查询目标或进入后台时会停止原轮询，返回前台后继续查询。

## 运行效果

### Android APK

<img src="screenshots/android-apk-runtime.jpg" alt="Android APK 运行效果" width="360">

### Windows EXE

![Windows EXE 运行效果](screenshots/windows-exe-runtime.png)

## 使用方法

### Windows

1. 运行编译生成的 `LiXin-ElectricityQuery.exe`。
2. 输入新苑楼号 `1` 至 `6`。
3. 输入不带楼号前缀的房间号，例如 `518`。
4. 程序会持续输出该寝室的剩余电量，按 `Ctrl+C` 结束运行。

### Android

1. 安装编译生成的 `LiXin-ElectricityQuery.apk`。
2. 输入新苑楼号和房间号。
3. 点击“开始查询”。

Android 支持 `arm64-v8a` 和 `armeabi-v7a`，最低系统版本为 Android 8.0（API 26）。

## 编译环境

- Visual Studio Community 2026
- 使用 C++ 的桌面开发工作负荷
- 使用 C++ 进行移动开发工作负荷
- MSVC v145、Windows SDK 10、C++20
- Android SDK 36、Build Tools 36、Android NDK r27c
- JDK 17
- VS Code C/C++ 扩展

Android 构建脚本会下载并校验 Gradle 9.4.1，文件保存在项目的 `.gradle` 目录中。

## 编译配置

VS Code 的 C/C++ 配置中提供以下 8 种组合：

| 平台 | 配置 | 目标 | 用途 |
| --- | --- | --- | --- |
| Windows | FastBuild | Build | 开发环境增量编译 |
| Windows | FastBuild | Rebuild | 开发环境全量重新编译 |
| Windows | Production | Build | 发布环境增量编译 |
| Windows | Production | Rebuild | 发布环境全量重新编译 |
| Android | FastBuild | Build | 开发环境增量编译 |
| Android | FastBuild | Rebuild | 开发环境全量重新编译 |
| Android | Production | Build | 发布环境增量编译 |
| Android | Production | Rebuild | 发布环境全量重新编译 |

`FastBuild` 保留调试信息并侧重编译速度；`Production` 启用编译器优化、链接优化以及 Android 代码和资源压缩。

在 VS Code 中选择对应的 C/C++ 配置后，执行默认生成任务即可编译。Windows 配置可以使用 F5 启动外部终端；Android 配置只生成 APK，不通过 F5 启动。

编译产物位于：

| 平台与配置 | 输出路径 |
| --- | --- |
| Windows FastBuild | `dist/fastbuild-version/LiXin-ElectricityQuery.exe` |
| Windows Production | `dist/production-version/LiXin-ElectricityQuery.exe` |
| Android FastBuild | `dist/android-fastbuild-version/LiXin-ElectricityQuery.apk` |
| Android Production | `dist/android-production-version/LiXin-ElectricityQuery.apk` |

Android Production 当前沿用调试签名，只用于本地安装。如需正式分发，应在 `android/app/build.gradle` 中配置独立的发布签名。

## 本地路径配置

`.vscode` 中的部分配置暂时使用了当前开发环境的固定路径，换用其他电脑或安装目录后需要修改：

- `.vscode/build_active_configuration.ps1` 中的 `$msBuild` 固定为 `E:\Microsoft Visual Studio\18\Community\MSBuild\Current\Bin\amd64\MSBuild.exe`，需要改为本机的 `MSBuild.exe` 路径。
- `.vscode/c_cpp_properties.json` 中四个 Android 配置的 `compilerPath` 固定为 `D:/Microsoft Visual Studio/Shared/Android/AndroidNDK/android-ndk-r27c/toolchains/llvm/prebuilt/windows-x86_64/bin/clang++.exe`，需要改为本机 NDK 的 `clang++.exe` 路径。
- Android 构建脚本默认从 `HKCU:\Software\Xamarin\VisualStudio` 读取 SDK 和 JDK 路径，并按 `AndroidNDK\android-ndk-r27c` 的目录布局查找 NDK。如果本机安装方式不同，需要同步调整 `$androidRegistryRoot` 和 `$androidNdkPath`。

其余 VS Code 输出目录和工程路径均使用 `${workspaceFolder}` 或项目目录计算，无需随项目位置修改。

## 主要文件

- `main.cpp`：Windows 控制台程序入口与 WinHTTP 查询实现。
- `main-android.cpp`：Android JNI 接口与响应解析实现。
- `room_mapping.h`：六栋楼的编译期房间映射与请求路径构造。
- `config/room_data`：生成房间映射所依据的原始 CSV 数据。
- `android`：Android 应用、Gradle 和 NDK 构建配置。
- `.vscode`：8 种编译组合、启动任务和构建脚本。

## 开源协议

本项目采用 [MIT License](LICENSE)。
