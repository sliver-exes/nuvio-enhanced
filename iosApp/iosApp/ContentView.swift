import AVKit
import Combine
import SwiftUI
import UIKit
import ComposeApp

private let nuvioBackgroundColor = UIColor(
    red: 0.051,
    green: 0.051,
    blue: 0.051,
    alpha: 1.0
)

let nuvioPlayerImmersiveSystemUIVisibilityDidChange = Notification.Name(
    "NuvioPlayerImmersiveSystemUIVisibilityDidChange"
)
let nuvioPlayerImmersiveSystemUIVisibleKey = "isVisible"

private enum NuvioComposeHost {
    static let registerPlayerBridge: Void = {
        NuvioPlayerRegistration.register()
        AudioSyncNativeRegistration.register()
    }()

    static func wrap(
        _ contentController: UIViewController,
        verticalBar: VerticalBar,
        hinge: Hinge
    ) -> RootComposeViewController {
        _ = registerPlayerBridge
        return RootComposeViewController(
            contentController: contentController,
            verticalBar: verticalBar,
            hinge: hinge
        )
    }
}

final class RootComposeViewController: UIViewController {
    private let contentController: UIViewController
    private let hinge: Hinge
    private var immersiveSystemUIObserver: NSObjectProtocol?
    private let verticalBar: VerticalBar
    private var isHalfOpen = false
    private var foldBoundsSize = CGSize.zero

    init(
        contentController: UIViewController,
        verticalBar: VerticalBar,
        hinge: Hinge
    ) {
        self.contentController = contentController
        self.verticalBar = verticalBar
        self.hinge = hinge
        super.init(nibName: nil, bundle: nil)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    override func viewDidLoad() {
        super.viewDidLoad()

        view.backgroundColor = nuvioBackgroundColor
        contentController.view.backgroundColor = nuvioBackgroundColor

        addChild(contentController)
        view.addSubview(contentController.view)
        contentController.view.translatesAutoresizingMaskIntoConstraints = false
        NSLayoutConstraint.activate([
            contentController.view.topAnchor.constraint(equalTo: view.topAnchor),
            contentController.view.bottomAnchor.constraint(equalTo: view.bottomAnchor),
            contentController.view.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            contentController.view.trailingAnchor.constraint(equalTo: view.trailingAnchor),
        ])
        #if compiler(>=6.4)
        if #available(iOS 27.1, *) {
            registerForTraitChanges(UITraitCollection.systemTraitsAffectingVerticalBarEdge) {
                (controller: RootComposeViewController, _: UITraitCollection) in
                controller.updateVerticalBar()
            }
            view.addInteraction(UIHingeInteraction { [weak self] _, update in
                self?.isHalfOpen = update.hinge?.status == .partiallyOpen
                self?.updateFold()
            })
        }
        #endif
        contentController.didMove(toParent: self)

        immersiveSystemUIObserver = NotificationCenter.default.addObserver(
            forName: nuvioPlayerImmersiveSystemUIVisibilityDidChange,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            self?.refreshImmersiveSystemUI()
        }
    }

    deinit {
        if let immersiveSystemUIObserver {
            NotificationCenter.default.removeObserver(immersiveSystemUIObserver)
        }
    }

    override func viewSafeAreaInsetsDidChange() {
        super.viewSafeAreaInsetsDidChange()
        updateVerticalBar()
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        if #available(iOS 26.0, *) {
            Self.hideEdgeEffects(in: view)
        }
        guard view.bounds.size != foldBoundsSize else { return }
        foldBoundsSize = view.bounds.size
        updateFold()
    }

    private func updateFold() {
        #if compiler(>=6.4)
        if #available(iOS 27.1, *), isHalfOpen,
           let fold = view.reservedRegions(kind: .division).first(where: { $0.frame.width > $0.frame.height }) {
            hinge.update(top: Double(fold.frame.minY), bottom: Double(fold.frame.maxY))
            return
        }
        #endif
        hinge.clear()
    }

    private func updateVerticalBar() {
        let insets = verticalBarInsets
        let safeArea = sideSafeAreaInsets
        verticalBar.update(
            start: Double(insets.leading),
            end: Double(insets.trailing),
            safeStart: Double(safeArea.leading),
            safeEnd: Double(safeArea.trailing)
        )
    }

    private var verticalBarInsets: NSDirectionalEdgeInsets {
        #if compiler(>=6.4)
        guard #available(iOS 27.1, *) else { return .zero }
        let insets = view.safeAreaInsets
        let isRightToLeft = view.effectiveUserInterfaceLayoutDirection == .rightToLeft
        switch traitCollection.verticalBarEdge {
        case .leading:
            return NSDirectionalEdgeInsets(top: 0, leading: isRightToLeft ? insets.right : insets.left, bottom: 0, trailing: 0)
        case .trailing:
            return NSDirectionalEdgeInsets(top: 0, leading: 0, bottom: 0, trailing: isRightToLeft ? insets.left : insets.right)
        default:
            return .zero
        }
        #else
        return .zero
        #endif
    }

    private var sideSafeAreaInsets: NSDirectionalEdgeInsets {
        let insets = view.safeAreaInsets
        let isRightToLeft = view.effectiveUserInterfaceLayoutDirection == .rightToLeft
        return NSDirectionalEdgeInsets(
            top: 0,
            leading: isRightToLeft ? insets.right : insets.left,
            bottom: 0,
            trailing: isRightToLeft ? insets.left : insets.right
        )
    }

    override var childForHomeIndicatorAutoHidden: UIViewController? {
        nil
    }

    override var childForScreenEdgesDeferringSystemGestures: UIViewController? {
        nil
    }

    override var childForStatusBarHidden: UIViewController? {
        nil
    }

    override var prefersHomeIndicatorAutoHidden: Bool {
        SystemUI.shared.activePlayer?.prefersHomeIndicatorAutoHidden
            ?? immersiveController(in: contentController)?.prefersHomeIndicatorAutoHidden
            ?? false
    }

    override var preferredScreenEdgesDeferringSystemGestures: UIRectEdge {
        SystemUI.shared.activePlayer?.preferredScreenEdgesDeferringSystemGestures
            ?? immersiveController(in: contentController)?.preferredScreenEdgesDeferringSystemGestures
            ?? []
    }

    override var prefersStatusBarHidden: Bool {
        SystemUI.shared.activePlayer?.prefersStatusBarHidden
            ?? immersiveController(in: contentController)?.prefersStatusBarHidden
            ?? false
    }

    override var preferredStatusBarStyle: UIStatusBarStyle {
        .lightContent
    }

    override var preferredStatusBarUpdateAnimation: UIStatusBarAnimation {
        .fade
    }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        refreshImmersiveSystemUI()
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        refreshImmersiveSystemUI()
    }

    func refreshImmersiveSystemUI() {
        var controller: UIViewController? = self
        while let current = controller {
            current.setNeedsUpdateOfHomeIndicatorAutoHidden()
            current.setNeedsUpdateOfScreenEdgesDeferringSystemGestures()
            current.setNeedsStatusBarAppearanceUpdate()
            controller = current.parent
        }
        SystemUI.shared.refresh()
    }

    @available(iOS 26.0, *)
    private static func hideEdgeEffects(in view: UIView) {
        if let scrollView = view as? UIScrollView {
            if !scrollView.topEdgeEffect.isHidden {
                scrollView.topEdgeEffect.isHidden = true
            }
            if !scrollView.bottomEdgeEffect.isHidden {
                scrollView.bottomEdgeEffect.isHidden = true
            }
        }
        for subview in view.subviews {
            hideEdgeEffects(in: subview)
        }
    }

    private func immersiveController(in controller: UIViewController?) -> UIViewController? {
        guard let controller else { return nil }

        if controller.prefersHomeIndicatorAutoHidden ||
            !controller.preferredScreenEdgesDeferringSystemGestures.isEmpty ||
            controller.prefersStatusBarHidden {
            return controller
        }

        if let presented = immersiveController(in: controller.presentedViewController) {
            return presented
        }

        for child in controller.children.reversed() {
            if let immersiveChild = immersiveController(in: child) {
                return immersiveChild
            }
        }

        return nil
    }
}

// MARK: - Compose host

struct ComposeView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        let verticalBar = VerticalBar()
        let hinge = Hinge()
        let controller = MainViewControllerKt.MainViewController(verticalBar: verticalBar, hinge: hinge)
        return NuvioComposeHost.wrap(controller, verticalBar: verticalBar, hinge: hinge)
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}

struct ContentView: View {
    @Environment(\.scenePhase) private var scenePhase
    @ObservedObject private var systemUI = SystemUI.shared

    var body: some View {
        Group {
            ComposeView()
                .ignoresSafeArea(.all)
                .accessibilityHidden(systemUI.pictureInPictureMessage != nil)
                .allowsHitTesting(systemUI.pictureInPictureMessage == nil)
        }
        .persistentSystemOverlays(systemUI.isPlayerImmersive ? .hidden : .automatic)
        .statusBarHidden(systemUI.isPlayerImmersive)
        .overlay {
            if let message = systemUI.pictureInPictureMessage {
                Color.black
                    .ignoresSafeArea()
                    .overlay {
                        VStack(spacing: 16) {
                            Image(uiImage: AVPictureInPictureController.pictureInPictureButtonStartImage)
                                .renderingMode(.template)
                                .resizable()
                                .scaledToFit()
                                .frame(width: 96, height: 72)
                                .accessibilityHidden(true)
                            Text(message)
                                .font(.body)
                                .multilineTextAlignment(.center)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                        .foregroundStyle(.gray)
                        .padding(24)
                        .accessibilityElement(children: .combine)
                    }
            }
        }
        .onChange(of: scenePhase) { phase in
            if phase == .active {
                DispatchQueue.main.async {
                    NotificationCenter.default.post(name: playerSceneDidActivateNotification, object: nil)
                }
            }
        }
    }
}
