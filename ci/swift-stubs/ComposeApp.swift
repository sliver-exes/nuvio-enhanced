// Stand-in for the Kotlin/Native ComposeApp framework, used only by scripts/ci-swift-preflight.sh.
// It declares just what the iOS Swift sources call, so the sources can be type-checked against the
// Xcode SDK in a minute instead of after the two-hour Kotlin link. When Kotlin exports change and
// the Swift code follows, update the matching declaration here (the preflight names the symbol).
import UIKit

open class KotlinLong { public var int64Value: Int64 { 0 } }
open class KotlinDouble {
    public init(value: Double) {}
    public var doubleValue: Double { 0 }
}

// object InAppLogBridge (core/logging/InAppLogger.kt:195); the Swift sources call InAppLogBridge.shared.*
open class InAppLogBridge {
    public static let shared = InAppLogBridge()
    public func debug(tag: String, message: String) {}
    public func info(tag: String, message: String) {}
    public func warn(tag: String, message: String) {}
    public func error(tag: String, message: String) {}
    public func mpv(platform: String, prefix: String, level: String, message: String) {}
}

public enum DownloadsPlatformDownloader_iosKt {
    public static func handleDownloadsBackgroundEvents(identifier: String, completionHandler: @escaping () -> Void) {}
    public static func pauseDownloadsForAppBackground() {}
    public static func resumeDownloadsForAppForeground() {}
}
public enum RcloneIndexBackground_iosKt { public static func registerRcloneIndexTask() {} }
public enum ArchiveBackground_iosKt { public static func registerArchiveTask() {} }
public enum AppUrlBridgeKt { public static func handleAppUrl(url: String) {} }
public enum LocalizedUiTextKt { public static func localizedPlayerPictureInPicture() -> String { "" } }
open class Hinge {
    public init() {}
    public func update(top: Double, bottom: Double) {}
    public func clear() {}
}
open class VerticalBar {
    public init() {}
    public func update(start: Double, end: Double, safeStart: Double, safeEnd: Double) {}
}
public enum MainViewControllerKt {
    public static func MainViewController(verticalBar: VerticalBar, hinge: Hinge) -> UIViewController { UIViewController() }
}
