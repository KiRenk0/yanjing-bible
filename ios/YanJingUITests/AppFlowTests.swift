import XCTest

final class AppFlowTests: XCTestCase {
    func testAllTextsNoteAndReaderJump() {
        let app = XCUIApplication()
        app.launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en", "-language", "en", "-version", "kjv"]
        app.launch()
        let scope = app.buttons["All Texts"].firstMatch
        XCTAssertTrue(scope.waitForExistence(timeout: 30))
        scope.tap()
        let example = app.buttons["约 3:16"].firstMatch
        XCTAssertTrue(example.waitForExistence(timeout: 10))
        example.tap()
        let passage = app.buttons["passage.43:3:16"].firstMatch
        XCTAssertTrue(passage.waitForExistence(timeout: 30))
        passage.tap()
        XCTAssertFalse(app.segmentedControls["detail.related.scope"].exists)
        let related = app.buttons["Related Passages"].firstMatch
        if !related.isHittable { app.swipeUp() }
        XCTAssertTrue(related.isHittable)
        related.tap()
        XCTAssertTrue(app.segmentedControls["detail.related.scope"].waitForExistence(timeout: 30))
        if !app.buttons["detail.editNote"].isHittable { app.swipeDown() }
        app.buttons["detail.editNote"].tap()
        let note = app.textViews["note.text"]
        XCTAssertTrue(note.waitForExistence(timeout: 10))
        note.tap()
        note.typeText("offline study")
        let tags = app.textFields["note.tags"]
        tags.tap(); tags.typeText("study, study")
        app.buttons["note.save"].tap()
        if app.alerts.firstMatch.waitForExistence(timeout: 3) { app.alerts.firstMatch.buttons["Done"].tap() }
        let read = app.buttons["detail.readChapter"].firstMatch
        XCTAssertTrue(read.waitForExistence(timeout: 10))
        read.tap()
        XCTAssertTrue(app.buttons["reader.highlight"].waitForExistence(timeout: 20))
        XCTAssertTrue(app.buttons["reader.parallel"].exists)
        selectTab("Saved", app: app)
        XCTAssertTrue(app.staticTexts["offline study"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.buttons["saved.backup"].exists)
        let bookmark = app.buttons["Remove bookmark"].firstMatch
        if bookmark.isHittable { bookmark.tap() }
    }

    func testThreeLanguagesLaunchSearchReadAndSettings() throws {
        for (language, read, settings, name) in [("en", "Read", "Settings", "YanJing"), ("zh-Hans", "阅读", "设置", "盐筋"), ("zh-Hant", "閱讀", "設置", "盐筋")] {
            let app = XCUIApplication()
            app.launchArguments = ["-AppleLanguages", "(\(language))", "-AppleLocale", language, "-language", language]
            app.launch()
            XCTAssertTrue(app.navigationBars[name].waitForExistence(timeout: 30))
            let size = app.screenshot().image.size
            XCTAssertGreaterThan(size.height / size.width, 1.6, "The iPhone app must use the full screen instead of a legacy compatibility viewport")
            XCTAssertTrue(app.buttons["chooseVersion"].exists)
            capture("\(language)-search", app: app)
            if language == "en" {
                let example = app.buttons["John 3:16"].firstMatch
                XCTAssertTrue(example.waitForExistence(timeout: 30))
                example.tap()
                let result = app.buttons["passage.43:3:16"].firstMatch
                XCTAssertTrue(result.waitForExistence(timeout: 30))
                capture("en-search-results", app: app)
                result.tap()
                XCTAssertTrue(app.buttons["Done"].waitForExistence(timeout: 10))
                capture("en-context", app: app)
                let chapter = app.buttons["detail.readChapter"].firstMatch
                XCTAssertTrue(chapter.waitForExistence(timeout: 10))
                chapter.tap()
                XCTAssertTrue(app.buttons["reader.highlight"].waitForExistence(timeout: 20))
            } else {
                selectTab(read, app: app)
            }
            XCTAssertTrue(app.navigationBars[read].waitForExistence(timeout: 10))
            XCTAssertTrue(app.buttons["reader.chooseChapter"].isHittable)
            if language == "en" {
                XCTAssertTrue(app.buttons["reader.next"].isHittable)
                app.buttons["reader.next"].tap()
                let nextChapterVerse = app.buttons.matching(
                    NSPredicate(format: "identifier BEGINSWITH %@", "reader.verse.43:4:")
                ).firstMatch
                XCTAssertTrue(nextChapterVerse.waitForExistence(timeout: 20), "Expected a verse from John 4")
            }
            capture("\(language)-reader", app: app)
            let devotions = language == "en" ? "Devotions" : language == "zh-Hant" ? "讀經" : "读经"
            selectTab(devotions, app: app)
            XCTAssertTrue(app.navigationBars[devotions].waitForExistence(timeout: 10))
            capture("\(language)-devotions", app: app)
            app.buttons["devotions.prayers"].tap()
            app.buttons["prayer.our_father"].tap()
            let prayerText = language == "en" ? "Our Father, who art in heaven" : language == "zh-Hant" ? "我們在天上的父" : "我们在天上的父"
            XCTAssertTrue(app.staticTexts.containing(NSPredicate(format: "label CONTAINS %@", prayerText)).firstMatch.waitForExistence(timeout: 10))
            XCTAssertTrue(app.buttons["devotions.copy"].exists)
            capture("\(language)-prayer", app: app)
            app.navigationBars.buttons.element(boundBy: 0).tap()
            app.navigationBars.buttons.element(boundBy: 0).tap()
            let joyful = app.buttons["rosary.joyful"]
            if !joyful.isHittable { app.swipeUp() }
            joyful.tap()
            XCTAssertFalse(app.buttons["rosary.previous"].isEnabled)
            for _ in 0..<9 { app.buttons["rosary.next"].tap() }
            XCTAssertTrue(app.staticTexts["rosary.repetition"].waitForExistence(timeout: 10))
            capture("\(language)-rosary", app: app)
            if language == "en" {
                let reference = app.buttons["rosary.passage"]
                XCTAssertTrue(reference.waitForExistence(timeout: 10))
                reference.tap()
                let read = app.buttons["rosary.passage.reader"]
                XCTAssertTrue(read.waitForExistence(timeout: 20))
                read.tap()
                XCTAssertTrue(app.buttons["reader.highlight"].waitForExistence(timeout: 20))
                selectTab(devotions, app: app)
                XCTAssertTrue(app.staticTexts["rosary.repetition"].waitForExistence(timeout: 10))
            }
            app.terminate()
            app.launch()
            selectTab(devotions, app: app)
            let restored = app.buttons["rosary.joyful"]
            if !restored.isHittable { app.swipeUp() }
            restored.tap()
            XCTAssertTrue(app.staticTexts["rosary.repetition"].waitForExistence(timeout: 10))
            app.buttons["rosary.previous"].tap()
            XCTAssertFalse(app.staticTexts["rosary.repetition"].exists)
            let restart = app.buttons["rosary.restart"]
            XCTAssertTrue(restart.isHittable)
            restart.tap()
            let resetLabel = language == "en" ? "Start again" : "重新开始"
            let traditionalResetLabel = language == "zh-Hant" ? "重新開始" : resetLabel
            let confirmation = app.alerts.firstMatch
            XCTAssertTrue(confirmation.waitForExistence(timeout: 10))
            capture("\(language)-restart-confirmation", app: app)
            confirmation.buttons[traditionalResetLabel].tap()
            XCTAssertFalse(app.buttons["rosary.previous"].isEnabled)
            app.navigationBars.buttons.element(boundBy: 0).tap()
            selectTab(settings, app: app)
            XCTAssertTrue(app.buttons["appLanguage"].exists || app.otherElements["appLanguage"].exists)
            capture("\(language)-settings", app: app)
            app.terminate()
        }
    }
    func testThemesPlansAndSettingsOffer() {
        let app = XCUIApplication()
        app.launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en", "-language", "en", "-version", "kjv"]
        app.launch()
        let themes = app.buttons["themes"].firstMatch
        XCTAssertTrue(app.buttons["chooseVersion"].waitForExistence(timeout: 30))
        for _ in 0..<4 where !(themes.exists && themes.isHittable) { app.swipeUp() }
        XCTAssertTrue(themes.isHittable)
        capture("en-daily", app: app)
        themes.tap()
        let anxiety = app.buttons["theme.anxiety"].firstMatch
        XCTAssertTrue(anxiety.waitForExistence(timeout: 10))
        anxiety.tap()
        XCTAssertTrue(app.buttons["passage.40:6:34"].firstMatch.waitForExistence(timeout: 30))
        capture("en-theme", app: app)

        selectTab("Devotions", app: app)
        let plans = app.buttons["devotions.plans"].firstMatch
        XCTAssertTrue(plans.waitForExistence(timeout: 10))
        plans.tap()
        let gospels = app.buttons["plan.gospels"].firstMatch
        XCTAssertTrue(gospels.waitForExistence(timeout: 10))
        gospels.tap()
        XCTAssertTrue(app.buttons["plan.done"].waitForExistence(timeout: 10))
        app.buttons["plan.done"].tap()
        capture("en-plan", app: app)
        app.buttons["plan.read"].tap()
        XCTAssertTrue(app.buttons["reader.highlight"].waitForExistence(timeout: 20))
        XCTAssertTrue(app.buttons["reader.speak"].exists)
    }

    private func selectTab(_ label: String, app: XCUIApplication) {
        let bar = app.tabBars.firstMatch
        XCTAssertTrue(bar.waitForExistence(timeout: 10))
        let tab = bar.buttons[label]
        // The system can restore its compact tab bar on relaunch. Tapping the
        // visible selected tab expands it before choosing another destination.
        if !tab.exists { bar.buttons.firstMatch.tap() }
        XCTAssertTrue(tab.waitForExistence(timeout: 10))
        tab.tap()
    }
    private func capture(_ name: String, app: XCUIApplication) {
        let attachment = XCTAttachment(screenshot: app.screenshot()); attachment.name = name; attachment.lifetime = .keepAlways; add(attachment)
    }
}
