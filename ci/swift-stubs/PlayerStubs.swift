// Stand-ins for the types iosApp/Player/MPVPlayerBridge.swift, AudioSyncNativeBridge.swift and
// FFmpegSeekPreviewGenerator.swift export to the rest of the app. Those three files import the libmpv and
// FFmpeg xcframeworks and are left out of the preflight; this file replaces what other files use from them.
import UIKit

final class NuvioPlayerRegistration { static func register() {} }
final class AudioSyncNativeRegistration { static func register() {} }
class MPVPlayerViewController: UIViewController {
    func setParkedInPictureInPicture(_ parked: Bool) {}
}
