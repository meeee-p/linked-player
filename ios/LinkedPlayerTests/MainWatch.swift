import Darwin
import Foundation

/// Notices when the app doesn't react for a while, and prints what its main thread is doing just then:
/// a signal makes that thread itself write down where it is, also when it waits inside Apple's code.
final class MainWatch: @unchecked Sendable {
    static let shared = MainWatch()
    /// A held up app is told about after this long, and again every second.
    private static let patience = 0.7

    private let main: pthread_t
    private let lock = NSLock()
    private var answered = Date()

    /// Made on the main thread, the first time a test asks for it.
    private init() {
        precondition(Thread.isMainThread)
        main = pthread_self()
        frames.initialize(repeating: nil, count: Int(maxFrames))
        answers.initialize(to: 0)
        _ = backtrace(frames, 1) // the first time takes a while
        // (Xcode's debugger lets this signal through.)
        signal(SIGPROF) { _ in
            let count = backtrace(frames, maxFrames)
            backtrace_symbols_fd(frames, count, STDOUT_FILENO)
            answers.pointee += 1
        }
        Thread.detachNewThread { [self] in watch() }
    }

    private func watch() {
        var told = Date.distantPast
        while true {
            DispatchQueue.main.async { self.lock.withLock { self.answered = Date() } }
            usleep(50_000)
            let since = lock.withLock { answered }
            guard Date().timeIntervalSince(since) > Self.patience, Date().timeIntervalSince(told) > 1 else { continue }
            told = Date()
            print("== held up since \(String(format: "%.1f", since.timeIntervalSince1970)), now \(String(format: "%.1f", told.timeIntervalSince1970)):")
            fflush(stdout)
            // Usually it answers at once. While it waits for the system itself (a file that's still on the disk),
            // it only does afterwards, from the same place.
            let before = answers.pointee
            pthread_kill(main, SIGPROF)
            while answers.pointee == before { usleep(20_000) }
            print("Answered after \(String(format: "%.1f", Date().timeIntervalSince(told))) s")
            print("==")
            fflush(stdout)
        }
    }
}

private let maxFrames: Int32 = 120
private let answers = UnsafeMutablePointer<Int>.allocate(capacity: 1)
private let frames = UnsafeMutablePointer<UnsafeMutableRawPointer?>.allocate(capacity: 120)
