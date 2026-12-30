import ReplayKit

/// iOS starts this when the screen broadcast begins and hands it the screen and the game's sound.
final class SampleHandler: RPBroadcastSampleHandler {
    private let job = SendJob()

    override func broadcastStarted(withSetupInfo setupInfo: [String: NSObject]?) {
        job.start { [weak self] why in
            self?.finishBroadcastWithError(NSError(domain: "SajiloShare", code: 1, userInfo: [NSLocalizedDescriptionKey: why, NSLocalizedFailureReasonErrorKey: why]))
        }
    }

    override func broadcastFinished() { job.stop() }

    override func processSampleBuffer(_ s: CMSampleBuffer, with type: RPSampleBufferType) {
        autoreleasepool {
            switch type {
            case .video: job.sender?.video(s)
            case .audioApp: job.sender?.sound(s)
            default: break   // the microphone stays with the game's voice chat
            }
        }
    }
}
