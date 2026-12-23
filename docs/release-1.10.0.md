# 盐筋 v1.10.0 · 白话释义、阅读增强与每日经文

- **八部经典的白话释义**：大学、中庸、孟子、心经、金刚经、道德经、庄子、法华经共 1,944 段，其中 1,667 段配有现代汉语检索释义（此前 53 段），其余是问答过渡、偈颂引导句和咒语。释义由本项目编写，起草使用了 AI 辅助，未经宗教或学术机构审定，只用于辅助查找。
- **检索改进**：「全部经典」与 iOS 改用和 Android 单经典搜索相同的二次排序；iOS 的新旧约筛选改在取候选之前进行，不再漏结果。
- **修复 iOS**：八部经典的「日常表达」词组从 1.7.0 起一直没有进入 iOS 版，本版补齐。
- **阅读页**：记住章内位置；读完一卷可接着读下一卷；长按可选择经文，复制、收藏、分享或标四色划线。划线随 JSON 备份导出，旧版本仍能读取这种备份中的收藏。
- **经文图片**：纸色、深色、竖排三种版式，附出处、版本与来源。装不下时提示少选几节，不截断经文。
- **每日经文、桌面小组件与读经计划**：每天一节，可只看某一传统；十一个计划，漏读的日子会留在下一步。
- **朗读**：用设备自带语音逐节朗读，祷词也可朗读。阿拉伯文、拉丁文取决于设备是否装有对应语音。
- **从其他应用查找**：Android 选中或分享文字，选「在盐筋中查找」；iOS 使用「快捷指令」中的同名操作。
- **主题浏览**：二十个主题并列各传统的选段。并列只表示话题相近，不表示教义相同。
- **英文句意搜索（可选下载，约 52 MB）**：在设置中主动下载，之后离线使用，只覆盖英文圣经（KJV）。

除更新检查和用户主动选择的下载外，应用不联网；没有账号、遥测或查询上传。

## 下载

| 附件 | 适用设备 |
| --- | --- |
| `yanjing-1.10.0-arm64-v8a.apk` | Android ARM64 手机，Android 8.0 及以上 |
| `yanjing-1.10.0.apk` | Android 通用包，含四种架构 |
| `yanjing-1.10.0-ios-unsigned.ipa` | iPhone / iPad，iOS 18 及以上，需在本机签名侧载 |
| `yanjing-1.10.0-ios-simulator.zip` | Mac 上的 iOS 模拟器 |
| `yanjing-1.10.0-source.zip` | 两端源码、原始经典、释义与许可证 |

Android 沿用原包名、图标与签名，可直接覆盖升级。iOS IPA 未签名，需用 AltStore Classic / Sideloadly 等工具以自己的 Apple ID 签名后安装。小组件会多占用一个 App ID；免费签名名额不足时，可让签名工具移除扩展，主应用不受影响。说明见 [iOS README](https://github.com/KiRenk0/yanjing-bible/blob/v1.10.0/ios/README.md)。

## 验证与已知限制

- 检索评估的方法和数字见 [检索评估](https://github.com/KiRenk0/yanjing-bible/blob/v1.10.0/docs/semantic-search-evaluation.md)。查询和释义出自同一作者，不是盲测，提升幅度会偏乐观。
- 个别无关问题会多返回结果，例如问天气时会找到讲下雨的段落。
- 朗读、小组件显示、快捷指令和英文包下载没有在物理 Android 或 iPhone 设备上测试过。
- 附件含两端验证报告、源码提交、SHA-256 与 R8 映射。

**English:** Adds modern-Chinese search glosses for eight classics, better all-texts ranking, a reader that keeps your place, continues across books and supports verse selection and coloured highlights, share images, a passage of the day with home-screen widgets, eleven reading plans, reading aloud, look-up from other apps, theme browsing, and optional English meaning search for the KJV (about 52 MB, downloaded only on request). It also restores everyday-expression groups for the eight classics that had been missing on iOS since 1.7.0. The glosses were drafted with AI assistance and have not been reviewed by a religious or academic body. Android keeps its signing certificate; the iOS IPA is unsigned and needs local signing. Not tested on physical devices.
