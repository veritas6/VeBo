<p align="center"><img src="docs/images/vebo.png" width="116" height="116" alt="VeBo 夜读鸮"></p>
<h1 align="center">VeBo</h1>
<p align="center"><strong>从上次读到的那条微博，接着往下看。</strong></p>
<p align="center">Android 13+ · Kotlin · Jetpack Compose · <a href="LICENSE">GPL-3.0-only</a></p>

VeBo 是一款非官方的 Android 微博客户端。想补读一天的动态时，可以从上次停下的位置开始，按发布时间从旧到新读。想先看看最近发生了什么，也能切回最新优先，或只看某个好友分组。

## 界面预览

| 关注流 | 微博详情 | 个人主页 | 深色模式 |
|:---:|:---:|:---:|:---:|
| ![关注流](docs/images/feed.png) | ![微博详情](docs/images/detail.png) | ![个人主页](docs/images/profile.png) | ![深色模式](docs/images/dark.png) |

截图来自 Android 15 模拟器，使用本地合成数据。图中的账号、文字和媒体均为演示样本。

## 日常使用

- **接着读**　记录阅读位置。两段时间线没有接上时，可以从缺口处尝试补读。能补回多少取决于微博返回的内容。
- **筛选内容**　切换好友分组，过滤信息流中的广告，按关键词或用户屏蔽内容。
- **查看原文**　展开长文、查看转发与楼中楼评论，选择并复制需要的文字。
- **图片与视频**　查看大图、播放视频，将喜欢的媒体保存到本机。
- **参与讨论**　发布图文微博，评论、转发、点赞或收藏。

## 登录与隐私

请在应用内的微博官方网页完成登录和验证。VeBo 使用 Android Keystore 管理密钥，通过 AES-GCM 加密保存应用的登录会话。阅读位置和本机已读标记保存在设备上，换机后不会自动同步。

微博网页接口可能发生变化，部分功能也会受账号权限或风控影响。遇到登录失效或验证提示时，请回到官方网页完成验证。反馈问题时请移除账号信息、私信、登录凭据及原始网络请求。

## 安装与构建

从 [GitHub Releases](https://github.com/veritas6/VeBo/releases/latest) 下载通用 APK。已安装带更新功能的 0.1.0 体验版时，可在「设置 → 关于与帮助 → 检查更新」中下载，再由 Android 确认安装。首次更新可能需要允许 VeBo 安装应用。

支持 Android 13 及以上的 `arm64-v8a` 和 `x86_64` 设备。应用 ID 为 `com.weiboreopen.app`，覆盖安装需要签名一致。0.1.9 使用经过压缩优化的 Release 构建，沿用 0.1.0 体验版的调试签名。自行构建的 APK 通常使用不同的签名。遇到签名冲突时请先保留原应用，卸载会清除本地数据。

准备 JDK 21、Android SDK Platform 36、Build Tools 35.0.0 和 Python 3.11 或更高版本。将 `ANDROID_HOME` 指向 SDK 目录，确保 `python` 可用。首次构建需要联网下载依赖。

```sh
git clone https://github.com/veritas6/VeBo.git
cd VeBo
./gradlew :app:assembleDebug
```

Windows PowerShell 下将 `./gradlew` 换成 `./gradlew.bat`。调试包位于 `app/build/outputs/apk/debug/app-debug.apk`，仅供本地开发测试。

运行 `./gradlew verifyGate` 检查代码风格、静态规则、单元测试和 Debug 构建。设备端测试另行运行，仅使用隔离的本地样本环境。

## 致谢与许可

感谢 Share 对分组阅读、时间线与阅读位置设计的启发。VeBo 使用 AndroidX、Kotlin、OkHttp、Coil 和 Media3 等开源项目。

VeBo 的自有代码按 [GNU GPL 第 3 版](LICENSE)（`GPL-3.0-only`）提供。分发受该许可覆盖的修改版本时，请保留许可和版权声明，标明修改，并按 GPL 第 3 版提供对应源码。第三方组件保留各自的许可，详见[依赖与素材说明](NOTICE.md)。

本项目与新浪微博及其运营方无隶属或合作关系。软件按现状提供，在适用法律允许的范围内不提供担保。发布衍生版本时，请清楚标明来源，避免让用户误以为由 VeBo 原项目发布或背书。
