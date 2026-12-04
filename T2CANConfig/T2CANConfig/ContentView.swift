import SwiftUI

struct ContentView: View {
    @EnvironmentObject private var bluetooth: BLETransport
    @State private var showingFirmwarePicker = false
    @State private var otaProgress: Double?
    @State private var otaMessage = ""

    var body: some View {
        NavigationStack {
            DashboardWebView(transport: bluetooth, isP4: bluetooth.isP4)
                .overlay(alignment: .top) {
                    if !bluetooth.isReady {
                        connectionBanner
                    }
                }
                .navigationTitle(bluetooth.isP4 ? "P4-CAN" : "T2CAN")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .topBarTrailing) {
                        Button(bluetooth.isReady ? "已连接" : "连接") {
                            bluetooth.startScanning()
                        }
                        .disabled(bluetooth.isReady)
                    }
                    ToolbarItem(placement: .topBarLeading) {
                        Button("升级固件") { showingFirmwarePicker = true }
                            .disabled(!bluetooth.isReady || otaProgress != nil)
                    }
                }
                .fileImporter(isPresented: $showingFirmwarePicker,
                              allowedContentTypes: [.data]) { result in
                    guard case let .success(url) = result else { return }
                    Task { await upload(url) }
                }
                .alert("固件升级", isPresented: Binding(
                    get: { !otaMessage.isEmpty },
                    set: { if !$0 { otaMessage = "" } })) {
                    Button("确定", role: .cancel) {}
                } message: { Text(otaMessage) }
        }
    }

    @MainActor
    private func upload(_ url: URL) async {
        guard url.startAccessingSecurityScopedResource() else {
            otaMessage = "无法读取所选文件"
            return
        }
        defer { url.stopAccessingSecurityScopedResource() }
        do {
            let image = try Data(contentsOf: url, options: .mappedIfSafe)
            otaProgress = 0
            try await bluetooth.uploadFirmware(image) { otaProgress = $0 }
            otaProgress = nil
            otaMessage = "上传完成，模块将自动重启"
        } catch {
            otaProgress = nil
            otaMessage = error.localizedDescription
        }
    }

    private var connectionBanner: some View {
        HStack(spacing: 10) {
            ProgressView()
                .opacity(bluetooth.isWorking ? 1 : 0)
            Text(bluetooth.statusText)
                .font(.footnote)
            Spacer()
            if !bluetooth.isWorking {
                Button("重试") { bluetooth.startScanning() }
                    .font(.footnote.weight(.semibold))
            }
            if let otaProgress {
                ProgressView(value: otaProgress)
                    .frame(width: 80)
            }
        }
        .padding(10)
        .background(.ultraThinMaterial)
    }
}

