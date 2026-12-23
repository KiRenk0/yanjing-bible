# 盐筋 / YanJing for iOS

Version 1.10: the reader keeps its place inside a chapter, continues into the next book, and offers a long-press menu for selecting verses, coloured highlights, images and reading aloud. New are a passage of the day, home-screen widgets, theme browsing, eleven reading plans, a **Look up in YanJing** action for Shortcuts, and an optional English meaning-search download. Search now uses the same second-stage ranking, fusion rules and testament filtering as Android.

The widgets are a separate extension (`org.yanjing.app.widget`). They need no app group, so free personal signing still works, but signing tools count the extension as an additional App ID. If your tool runs out of App IDs, let it remove the extension; the app itself does not depend on it. Because a widget cannot read the app's settings, there is one widget per tradition instead of a shared setting.

Version 1.9 adds **All Texts** single-encoding search, **Related Passages** (same text or across texts), personal **notes & tags** with filtering, cross-platform offline **JSON backup merge** and **Markdown export**, **parallel translation reading** (with CrossWire Vulgate versification alignment), and inline **Rosary scripture previews**. Version 1.8 added the offline **Devotions** tab with twenty Rosary mysteries, weekday suggestions, an eighty-step guide with Hail Mary counts and per-set progress, plus twelve prayers with copy and system sharing. Devotional text follows the selected English, Simplified Chinese or Traditional Chinese interface. Chinese prayers are project translations, not a claim to reproduce a regional approved liturgical edition; morning/evening prayers and meditations are project authored. Sources and edition notes are available in the tab. Generate shared resources with `node scripts/prepare-devotions.mjs` before `node scripts/prepare-ios.mjs`.

Native Swift and SwiftUI app for iPhone and iPad, iOS 18 or later. NavigationStack, system tabs (including a search tab), searchable lists, forms, sheets, context menus and ShareLink adopt the platform’s appearance, including Liquid Glass on supported systems. The design follows [Apple’s current design resources](https://developer.apple.com/design/resources/) and [Liquid Glass adoption guidance](https://developer.apple.com/documentation/technologyoverviews/adopting-liquid-glass). No compatibility appearance override is used. The CI runner selects its latest installed stable Xcode; the exact version is recorded with each build.

Includes all 16 text versions already present on Android: five Bible texts including Latin, Chinese and Arabic Quran, the Four Books, Heart Sutra, Diamond Sutra, Lotus Sutra, Tao Te Ching and Zhuangzi. Supports reference lookup, original wording, expressions and local Chinese BGE inference, context, edition comparisons, saved passages, sharing and per-corpus reading positions. The iOS ranking is a counterpart of the Android one: `semantic-evidence-fixture.json` and `daily-fixture.json` hold Android's results and the iOS tests must reproduce them. The evaluation reports themselves are still produced on Android only.

## Build on a Mac

Install Xcode 26 or later, its iOS platform, Node.js 22 or later, Python 3 and Homebrew. Xcode 27 is recommended when available for the current Apple SDK and design refinements.

```sh
bash ios/bootstrap.sh
open ios/YanJing.xcodeproj
```

Select the YanJing scheme and an iPhone or iPad simulator. `bootstrap.sh` installs XcodeGen if needed, generates the three language bundles, copies the exact Android resources and generates a regular native Xcode project. Resource preparation never downloads or rewrites original text. The generated `Corpus` folder is intentionally excluded from Git to avoid duplicating approximately 100 MB of existing data.

The local Swift package uses Microsoft’s ONNX Runtime 1.19.2 Objective-C bindings and the checksum-pinned iOS XCFramework from Microsoft’s NuGet package. The model and vector indexes are the same byte-identical files as Android; iOS verifies the model SHA-256 before inference. Android retains its existing runtime. No account, tracking or query upload is used. The only download is the optional English pack, which starts only from Settings and is checked against a fixed size and SHA-256. The privacy manifest declares local UserDefaults use.

## Install the unsigned IPA without a paid developer membership

Download `yanjing-1.10.0-ios-unsigned.ipa` from the [Release](https://github.com/KiRenk0/yanjing-bible/releases/latest). Import it into [AltStore](https://faq.altstore.io/) or a compatible local signing tool such as Sideloadly, and follow that tool’s own instructions to sign it with your personal free Apple ID. A paid Apple Developer membership is not required for this personal signing flow. Never send signing credentials to this repository.

The attached IPA is an unsigned arm64 device build, not an App Store, TestFlight or enterprise-signed package. It cannot be installed by tapping it. Free provisioning has Apple-imposed expiry and device/app limits; refresh using your signing tool. This project supplies no shared certificate or bypass. The simulator ZIP runs only in an iOS simulator on a Mac.

## Languages and accessibility

English, Simplified Chinese and Traditional Chinese follow system preferences, with an immediate in-app override in Settings. Changing the interface leaves source passages and selected editions intact. The bundled model understands Chinese. For English questions, download the English pack in Settings; it covers the Bible only, because the other texts have no bundled English version.

System controls support VoiceOver, native sheets, context menus, dark appearance and system accessibility behavior. Passage typography uses Dynamic Type scaling in addition to the user’s reading-size setting. Arabic original text retains RTL layout and source spelling. Source-specific licenses, including CBETA’s noncommercial share-alike conditions and the CrossWire mapping license, are bundled under Licenses and sources.

## Verification and release

The `iOS native build` GitHub Action runs actual model/tokenizer, corpus/reference/mapping and persistence tests, then launches the three interface languages in a simulator and records screenshots. Only successful tests proceed to device archiving. It produces an unsigned IPA, simulator app, Xcode project, checksums, source commit, Xcode version and test result bundle. Physical-device sideload installation still requires verification using a user-owned device and signing tool.

Translations are maintained in `localization/ios.json`; run `node scripts/generate-localizations.mjs`. Android translations are in `localization/android.json` and `localization/formatting.json`. Validate key and placeholder coverage with `node scripts/validate-localizations.mjs`.
