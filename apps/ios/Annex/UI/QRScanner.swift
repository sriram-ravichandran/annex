import SwiftUI
import AVFoundation

struct QRScanner: UIViewControllerRepresentable {
    let scanned: (String) -> Void
    func makeUIViewController(context: Context) -> ScannerController { let controller = ScannerController(); controller.scanned = scanned; return controller }
    func updateUIViewController(_ controller: ScannerController,context: Context) {}
    static func dismantleUIViewController(_ controller: ScannerController,coordinator: ()) { controller.stop() }
}
final class ScannerController: UIViewController, AVCaptureMetadataOutputObjectsDelegate {
    var scanned: ((String) -> Void)?
    private let session = AVCaptureSession()
    private let queue = DispatchQueue(label:"app.annex.camera")
    private var preview: AVCaptureVideoPreviewLayer?
    private var delivered = false
    override func viewDidLoad() {
        super.viewDidLoad(); view.backgroundColor = .black
        let label = UILabel(); label.text = "Scan the private QR on your watch"; label.textColor = .white; label.textAlignment = .center; label.frame = CGRect(x:20,y:60,width:view.bounds.width-40,height:60); label.autoresizingMask = [.flexibleWidth]; view.addSubview(label)
        AVCaptureDevice.requestAccess(for:.video) { [weak self] allowed in
            guard let self else { return }
            if allowed { self.queue.async { self.configure() } }
            else { DispatchQueue.main.async { label.text = "Enable Camera in Settings to scan your watch" } }
        }
    }
    private func configure() {
        guard let camera = AVCaptureDevice.default(for:.video),let input = try? AVCaptureDeviceInput(device:camera),session.canAddInput(input) else { return }
        session.beginConfiguration(); session.addInput(input)
        let output = AVCaptureMetadataOutput()
        guard session.canAddOutput(output) else { session.commitConfiguration(); return }; session.addOutput(output)
        output.setMetadataObjectsDelegate(self,queue:.main); output.metadataObjectTypes = [.qr]; session.commitConfiguration()
        DispatchQueue.main.async {
            let layer = AVCaptureVideoPreviewLayer(session:self.session); layer.videoGravity = .resizeAspectFill; layer.frame = self.view.bounds; self.view.layer.insertSublayer(layer,at:0); self.preview = layer
        }; session.startRunning()
    }
    override func viewDidLayoutSubviews() { super.viewDidLayoutSubviews(); preview?.frame = view.bounds }
    func metadataOutput(_ output: AVCaptureMetadataOutput,didOutput metadataObjects: [AVMetadataObject],from connection: AVCaptureConnection) {
        guard !delivered,let text = (metadataObjects.first as? AVMetadataMachineReadableCodeObject)?.stringValue,text.hasPrefix("annex://pair?") else { return }
        delivered = true; stop(); scanned?(text)
    }
    func stop() { queue.async { [session] in if session.isRunning { session.stopRunning() } } }
}
