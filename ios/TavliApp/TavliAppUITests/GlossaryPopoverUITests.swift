import XCTest

/// The screenshot fixture opens the same glossary presentation as a tapped link.
final class GlossaryPopoverUITests: XCTestCase {
    func testDefinitionFitsOnScreenInPortraitDrill() {
        XCUIDevice.shared.orientation = .portrait
        let app = XCUIApplication()
        app.launchArguments = [
            "-screenshotDrill", "-screenshotDrillSolved", "-screenshotScrollToWhy",
            "-screenshotGlossaryTerm", "pin", "-AppleLanguages", "(en)"
        ]
        app.launch()
        let definition = app.descendants(matching: .any)["glossaryDefinition"].firstMatch
        XCTAssertTrue(definition.waitForExistence(timeout: 60), "The drill glossary opens")
        XCTAssertTrue(definition.isHittable, "The definition must be visible")
        let screen = app.frame
        XCTAssertFalse(definition.frame.isEmpty)
        XCTAssertTrue(screen.insetBy(dx: -1, dy: -1).contains(definition.frame),
                      "The complete definition must fit inside the screen: \(definition.frame) vs \(screen)")
    }
}
