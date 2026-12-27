// Offline, one raster per process. No filenames, PDF parser or network client.
import Foundation
import Vision

let raster = FileHandle.standardInput.readDataToEndOfFile()
let request = VNRecognizeTextRequest()
request.recognitionLevel = .accurate
request.recognitionLanguages = ["zh-Hans", "en-US"]
request.usesLanguageCorrection = false
do {
    try VNImageRequestHandler(data: raster, options: [:]).perform([request])
    let lines = (request.results ?? []).compactMap { $0.topCandidates(1).first?.string }
    FileHandle.standardOutput.write(Data(lines.joined(separator: "\n").utf8))
} catch {
    exit(1)
}
