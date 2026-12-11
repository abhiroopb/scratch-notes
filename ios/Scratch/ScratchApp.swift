import BackgroundTasks
import ScratchKit
import SwiftUI
import UserNotifications

/// Scratch for iPhone and iPad. Launch arguments: -sampleData shows made-up notes and saves nothing; -screen
/// <scratch|notes|note|upcoming|settings> opens a screen, for the README screenshots.
@main
struct ScratchApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var delegate
    @State private var model: AppModel
    @Environment(\.scenePhase) private var phase

    init() {
        let args = ProcessInfo.processInfo.arguments
        let model = AppModel(sample: args.contains("-sampleData"))
        if let i = args.firstIndex(of: "-screen"), i + 1 < args.count {
            switch args[i + 1] {
            case "upcoming": model.pane = .upcoming
            case "settings": model.pane = .settings
            case "note": model.pane = .note("sample-groceries")
            case "notes": model.pane = nil
            default: model.pane = .scratch
            }
        }
        _model = State(initialValue: model)
        // iOS may wake Scratch about once a day for the daily Drive sync.
        BGTaskScheduler.shared.register(forTaskWithIdentifier: GoogleDrive.backgroundTaskId, using: .main) { task in
            let work = Task { @MainActor in
                await model.dailyDriveSyncIfDue()
                model.drive.scheduleDaily(enabled: model.settings.driveDaily)
                task.setTaskCompleted(success: true)
            }
            task.expirationHandler = { work.cancel() }
        }
        AppDelegate.open = { id in
            Task { @MainActor in
                if model.data.note(id) != nil { model.pane = .note(id) }
            }
        }
    }

    var body: some Scene {
        WindowGroup {
            RootView()
                .environment(model)
        }
        .onChange(of: phase) { _, p in
            if p == .background {
                model.flush()
                model.syncReminders()
                model.drive.scheduleDaily(enabled: model.settings.driveDaily)
            } else if p == .active {
                Task { await model.dailyDriveSyncIfDue() }
            }
        }
    }
}

/// Opens a note when its reminder is tapped, and shows reminders while the app is open.
final class AppDelegate: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate {
    nonisolated(unsafe) static var open: (String) -> Void = { _ in }

    func application(_ app: UIApplication, didFinishLaunchingWithOptions options: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        UNUserNotificationCenter.current().delegate = self
        return true
    }

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse) async {
        if let id = response.notification.request.content.userInfo["note"] as? String { Self.open(id) }
    }

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification) async
        -> UNNotificationPresentationOptions {
        [.banner, .sound]
    }
}
