// Stand-ins for the types iosApp/Player/MPVPlayerBridge.swift, AudioSyncNativeBridge.swift and
// FFmpegSeekPreviewGenerator.swift export to the rest of the app. Those three files import the libmpv and
// FFmpeg xcframeworks and are left out of the preflight; this file replaces what other files use from them.
import UIKit

final class NuvioPlayerRegistration { static func register() {} }
final class AudioSyncNativeRegistration { static func register() {} }
// Members NowPlayingController, PlayerPictureInPictureController and PlayerPictureInPictureParking use on the
// player, with the signatures of iosApp/Player/MPVPlayerBridge.swift (MPVPlayerViewController, from line 351).
class MPVPlayerViewController: UIViewController {
    var isPlayerLoading: Bool = true
    var isPlayerPlaying: Bool = false
    var durationMs: Int64 = 0
    var positionMs: Int64 = 0
    var currentSpeed: Float = 1.0
    func setParkedInPictureInPicture(_ parked: Bool) {}
    func setPictureInPicturePlaceholderVisible(_ visible: Bool) {}
    func beginBackgroundGracePeriod() {}
    func pauseBackgroundPlayback() {}
    func restoreBackgroundVideo() {}
    func endPictureInPictureSession() {}
    func pausePlayback() {}
    func requestSystemPlaying(_ playing: Bool) {}
    func requestSystemSeekTo(_ positionMs: Int64) {}
    func requestSystemSeekBy(_ offsetMs: Int64, exact: Bool = false) {}
}
