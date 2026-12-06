# 盐筋 v1.9.0 · 跨经典检索、笔记备份与对照阅读

Android 和 iPhone / iPad 带来跨经典统一检索、相近经文、个人笔记与离线备份，以及对照阅读与玫瑰经经文预览，继续保持完全离线与无需登录。

- **全部经典搜索**：只需一次句意编码即可离线检索全部内置经典，优先识别精确出处、尊重各经典的首选译本、按经典分组展示（每组最多 5 条），句意编码不可用时自动回退离线文本匹配。
- **相近经文**：在经文详情中查找**同经典**或**跨经典**的语义相近经文，明确提示离线句意相似度仅供参考，不代表教义等同。
- **个人笔记、标签与离线备份**：为收藏经文编辑个人笔记与标签，按经典、标签或关键词筛选；兼容旧版纯收藏数据；支持导出／导入跨平台 JSON 备份（`schema: 1`，上限 8 MiB），导入前预览新增／合并／跳过统计并逐条核对内置经文（保留较新的非空笔记并合并标签，不删除本地现有收藏）；支持导出 Markdown 学习笔记。
- **对照阅读**：在阅读页选择对照译本并排查看，拉丁文武加大译本通过 CrossWire 分节表对齐，并明确标示无对应经节的条目。
- **玫瑰经经文预览**：二十个奥迹全部附带结构化经节坐标，可在读经页直接离线预览经文并收藏整段。

全部原有经典全文、离线模型、译本与来源条件继续适用，没有任何遥测、账号或查询上传。

## 下载

| 附件 | 适用设备 |
| --- | --- |
| `yanjing-1.9.0-arm64-v8a.apk` | Android ARM64 手机，Android 8.0 及以上 |
| `yanjing-1.9.0.apk` | Android 通用包，含四种架构 |
| `yanjing-1.9.0-ios-unsigned.ipa` | iPhone / iPad，iOS 18 及以上，需在本机签名侧载 |
| `yanjing-1.9.0-ios-simulator.zip` | Mac 上的 iOS 模拟器 |
| `yanjing-1.9.0-source.zip` | 两端源码、祷词数据、原始经典与许可证 |

Android 沿用原包名、图标与签名，可直接覆盖升级。iOS IPA 是未签名 arm64 设备构建，沿用本机签名侧载方式：通过 AltStore Classic / Sideloadly 等工具使用自己的 Apple ID 签名后安装，不能直接点击 IPA 安装。侧载说明见 [iOS README](https://github.com/KiRenk0/yanjing-bible/blob/v1.9.0/ios/README.md)。

## 验证

新增测试覆盖跨经典单次编码检索、出处短路径与降级回退、同经典／跨经典相近经文、旧版收藏升级兼容、Android 与 iOS 互通的 JSON 备份校验与合并策略、Markdown 笔记导出、CrossWire 拉丁文对照分节、全部二十个玫瑰经奥迹经节离线解析，以及两端 UI 流程回归。继续执行原有全部检索、实际 ONNX 推理、读经、语言、启动恢复与更新回归。

Release 附带 Android / iOS 验证报告、源码提交、SHA-256、R8 映射及生成的 Xcode 工程。两端包内的共享资源逐字节核对同一份文件。iOS 在 Mac CI 上测试并归档；未进行物理 iPhone 侧载安装或物理 Android 设备测试。

**English:** Adds single-encoding All Texts offline search, Related Passages (same text or across texts with reference-only disclaimer), personal notes and tags with filtering, cross-platform offline JSON backup merge and Markdown study notes export, parallel translation reading with CrossWire Vulgate versification alignment, and offline Rosary scripture previews on Android and iOS. Android keeps its existing signing certificate. The iOS IPA is unsigned and requires personal local signing before sideloading. See the attached verification reports for actual checks, tests, hashes and source commit.
