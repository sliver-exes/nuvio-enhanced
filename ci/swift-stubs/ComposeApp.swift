// Stand-in for the Kotlin/Native ComposeApp framework, used only by scripts/ci-swift-preflight.sh.
// It declares just what the iOS Swift sources call, so the sources can be type-checked against the
// Xcode SDK in a minute instead of after the two-hour Kotlin link. When Kotlin exports change and
// the Swift code follows, update the matching declaration here (the preflight names the symbol).
import UIKit

open class KotlinBoolean { public var boolValue: Bool { false } }
open class KotlinLong { public var int64Value: Int64 { 0 } }
open class KotlinDouble {
    public init(value: Double) {}
    public var doubleValue: Double { 0 }
}

open class AppRoute {
    public var preferredTabName: String? { nil }
    public var navigationIdentity: String { "" }
    public var hidesNavigationBar: Bool { false }
    public var title: String? { nil }
    public var subtitle: String? { nil }
}
open class SettingsDestinationRoute: AppRoute {}
open class PlayerRoute: AppRoute {}
open class DetailRoute: AppRoute {}
open class StreamRoute: AppRoute {}
open class CalendarRoute: AppRoute {}

public enum CalendarViewMode { case month, agenda }
open class CalendarRepository {
    public static let shared = CalendarRepository()
    public func viewMode() -> CalendarViewMode { .month }
    public func toggleViewMode() -> CalendarViewMode { .month }
}
open class NativeToolbarAction {
    public var id: String { "" }
    public var systemImage: String { "" }
    public var label: String { "" }
}
open class NativeToolbarActions {
    public static let shared = NativeToolbarActions()
    public func addListener(listener: @escaping () -> Void) {}
    public func actionsFor(owner: Any) -> [NativeToolbarAction] { [] }
    public func perform(owner: Any, actionId: String) {}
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

open class AppGateController { public init() {} }

// Kotlin PinVerifyResult (profiles/ProfileModels.kt:43), the argument of chooseProfile's completion.
open class PinVerifyResult {
    public var unlocked: Bool { false }
    public var message: String? { nil }
    public var retryAfterSeconds: Int32 { 0 }
}
open class NativeProfileOption {
    public var profileIndex: Int32 { 0 }
    public var name: String { "" }
    public var avatarColorHex: String { "" }
    public var avatarBackgroundColorHex: String? { nil }
    public var avatarImageUrl: String? { nil }
    public var pinEnabled: Bool { false }
    public var active: Bool { false }
}
open class NativeProfileSwitcherState {
    public var profiles: [NativeProfileOption] { [] }
    public var isLoaded: Bool { false }
    public var canAddProfile: Bool { false }
}
open class NativeProfileSwitcherController {
    public init() {}
    public func currentState() -> NativeProfileSwitcherState { NativeProfileSwitcherState() }
    public func observeState(callback: @escaping (NativeProfileSwitcherState) -> Void) {}
    public func stopObserving() {}
    public func requestManageProfiles() {}
    public func chooseProfile(profileIndex: Int32, pin: String?, completion: @escaping (PinVerifyResult) -> Void) {}
}

public enum DownloadsPlatformDownloader_iosKt {
    public static func handleDownloadsBackgroundEvents(identifier: String, completionHandler: @escaping () -> Void) {}
    public static func pauseDownloadsForAppBackground() {}
    public static func resumeDownloadsForAppForeground() {}
}
public enum AppUrlBridgeKt { public static func handleAppUrl(url: String) {} }
public enum LocalizedUiTextKt { public static func localizedPlayerPictureInPicture() -> String { "" } }
public enum AppKt {
    public static func disposeRoute(route: AppRoute) {}
    public static func setPlayerParkedInPictureInPicture(parked: Bool) {}
}
public enum NativeTabBridgeKt {
    public static func nativeTabSelect(tabName: String) {}
    public static func nativeTabVisibilityChanged(tabName: String) {}
    public static func publishProfileTabIconFrame(xDp: Float, yDp: Float, widthDp: Float, heightDp: Float) {}
    public static func observeNativePopToRoot(listener: @escaping (String) -> Void) {}
    public static func observeNativeTabBarVisible(listener: @escaping (KotlinBoolean) -> Void) {}
}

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
    public static func MainViewController() -> UIViewController { UIViewController() }
    public static func MainViewController(
        initialTabName: String,
        useNativeTabBar: Bool,
        useTabletFloatingTabBar: Bool,
        onNavigate: @escaping (AppRoute, KotlinBoolean) -> Void,
        onGoBack: @escaping () -> Void,
        onReplace: @escaping (AppRoute) -> Void,
        onActivate: @escaping (String) -> Void,
        onTabTitles: @escaping (String, String, String, String, String, String) -> Void,
        appGateController: AppGateController,
        verticalBar: VerticalBar
    ) -> UIViewController { UIViewController() }
}

extension MainViewControllerKt {
    public static func AppGateViewController(
        appGateController: AppGateController,
        nativeProfileSwitcherController: NativeProfileSwitcherController,
        onActivate: @escaping (String) -> Void,
        onAppReady: @escaping (KotlinBoolean) -> Void,
        onMainContentMountChanged: @escaping (KotlinBoolean) -> Void,
        onMainContentVisibleChanged: @escaping (KotlinBoolean) -> Void,
        verticalBar: VerticalBar
    ) -> UIViewController { UIViewController() }
    public static func ScreenViewController(
        route: AppRoute,
        onNavigate: @escaping (AppRoute, KotlinBoolean) -> Void,
        onGoBack: @escaping () -> Void,
        onReplace: @escaping (AppRoute) -> Void,
        onActivate: @escaping (String) -> Void,
        appGateController: AppGateController,
        useNativeTabBar: Bool,
        useTabletFloatingTabBar: Bool,
        verticalBar: VerticalBar,
        hinge: Hinge
    ) -> UIViewController { UIViewController() }
}
