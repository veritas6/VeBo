# 依赖与素材说明

VeBo 自有代码以 [GPL-3.0-only](LICENSE) 提供。以下第三方软件保留各自的许可。具体版本见 [Gradle 版本目录](gradle/libs.versions.toml) 和各模块的构建脚本。

| 用途 | 主要组件 | 许可 |
| --- | --- | --- |
| 搜索网页解析 | [jsoup 1.21.2](https://jsoup.org/license) | MIT |
| 应用与数据 | Kotlin、Kotlinx、AndroidX（Compose、Room、Media3 等）、OkHttp、Coil | Apache-2.0 |
| 构建与检查 | Gradle Wrapper、Android Gradle Plugin、KSP、Slack Compose Lints | Apache-2.0 |
| 本地测试 | JUnit 4、Robolectric | EPL-1.0、MIT，分别适用 |

仓库随附 Gradle Wrapper。参见 Gradle 8.13 的 [许可文件](docs/gradle/LICENSE) 和 [声明](docs/gradle/NOTICE)。上表列出直接依赖，重新分发二进制文件时还应核对实际打包的传递依赖及声明。

## 名称、图片与样本

- 夜读鸮图标由生成式图像工具辅助设计。项目许可不授予以 VeBo 名义背书其他发行版的权利。建议衍生项目使用可区分的名称和标识。
- `docs/images` 中的界面截图使用本地测试账号和合成内容。`fixtures/sanitized` 仅供调试和测试，未包含登录会话。
- 在线返回的微博内容、用户头像和表情等资源归相应权利人所有，未通过本仓库重新授权。
