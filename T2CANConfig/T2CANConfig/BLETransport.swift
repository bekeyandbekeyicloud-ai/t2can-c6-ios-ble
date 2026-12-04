@preconcurrency import CoreBluetooth
import Foundation

@MainActor
final class BLETransport: NSObject, ObservableObject {
    @Published private(set) var statusText = "等待蓝牙"
    @Published private(set) var isReady = false
    @Published private(set) var isWorking = false
    @Published private(set) var isP4 = false

    private var central: CBCentralManager!
    private var peripheral: CBPeripheral?
    private var requestCharacteristic: CBCharacteristic?
    private var responseCharacteristic: CBCharacteristic?
    private var nextID: UInt32 = 1
    private var discoveredP4 = false
    private var pending: Pending?
    private var writeContinuation: CheckedContinuation<Void, Error>?

    private struct Pending {
        let id: UInt32
        var status = 0
        var body = Data()
        let continuation: CheckedContinuation<(Int, Data), Error>
        var timeout: Task<Void, Never>?
    }

    override init() {
        super.init()
        central = CBCentralManager(delegate: self, queue: .main)
    }

    func startScanning() {
        guard central.state == .poweredOn else {
            statusText = "请开启蓝牙"
            return
        }
        isWorking = true
        isP4 = false
        statusText = "搜索 CAN 模块…"
        central.stopScan()
        central.scanForPeripherals(withServices: [T2CANBLEProtocol.service],
                                   options: [CBCentralManagerScanOptionAllowDuplicatesKey: false])
    }

    func request(method: String, path: String, body: Data) async throws -> (Int, Data) {
        guard isReady, let peripheral, requestCharacteristic != nil else {
            throw BLEProtocolError.notReady
        }
        guard pending == nil else { throw BLEProtocolError.busy }
        let id = nextID
        nextID &+= 1
        let maximum = min(180, peripheral.maximumWriteValueLength(for: .withResponse))
        let frames = T2CANBLEProtocol.requestFrames(
            id: id, method: method, path: path, body: body, maximumWrite: maximum)
        return try await perform(frames: frames, id: id)
    }

    func uploadFirmware(_ image: Data,
                        progress: @escaping @MainActor (Double) -> Void) async throws {
        guard T2CANBLEProtocol.validFirmwareImage(image),
              let peripheral else { throw BLEProtocolError.invalidResponse }
        let id = nextID
        nextID &+= 1
        let begin = Data([
            T2CANBLEProtocol.requestMagic, T2CANBLEProtocol.version,
            T2CANBLEProtocol.begin, 2,
            UInt8(truncatingIfNeeded: id), UInt8(truncatingIfNeeded: id >> 8),
            UInt8(truncatingIfNeeded: id >> 16), UInt8(truncatingIfNeeded: id >> 24),
            UInt8(truncatingIfNeeded: image.count), UInt8(truncatingIfNeeded: image.count >> 8),
            UInt8(truncatingIfNeeded: image.count >> 16), UInt8(truncatingIfNeeded: image.count >> 24)
        ])
        let accepted = try await perform(frames: [begin], id: id)
        guard accepted.0 == 202 else {
            throw BLEProtocolError.http(accepted.0,
                                        String(decoding: accepted.1, as: UTF8.self))
        }
        let chunkSize = max(1, min(180, peripheral.maximumWriteValueLength(for: .withResponse)) -
                            T2CANBLEProtocol.requestHeader)
        var offset = 0
        while offset < image.count {
            let count = min(chunkSize, image.count - offset)
            let isLast = offset + count == image.count
            var frame = Data([
                T2CANBLEProtocol.requestMagic, T2CANBLEProtocol.version,
                isLast ? T2CANBLEProtocol.end : 0, 2,
                UInt8(truncatingIfNeeded: id), UInt8(truncatingIfNeeded: id >> 8),
                UInt8(truncatingIfNeeded: id >> 16), UInt8(truncatingIfNeeded: id >> 24)
            ])
            frame.append(image[offset..<(offset + count)])
            if isLast {
                let complete = try await perform(frames: [frame], id: id,
                                                 timeoutSeconds: 30)
                guard complete.0 == 200 else {
                    throw BLEProtocolError.http(
                        complete.0, String(decoding: complete.1, as: UTF8.self))
                }
            } else {
                try await write(frame)
            }
            offset += count
            progress(Double(offset) / Double(image.count))
        }
    }

    private func perform(frames: [Data], id: UInt32,
                         timeoutSeconds: Double = 12) async throws -> (Int, Data) {
        guard pending == nil else { throw BLEProtocolError.busy }
        return try await withCheckedThrowingContinuation { continuation in
            pending = Pending(id: id, continuation: continuation)
            refreshTimeout(id: id, seconds: timeoutSeconds)
            Task { [weak self] in
                guard let self else { return }
                do {
                    for frame in frames { try await self.write(frame) }
                } catch {
                    self.failPending(error)
                }
            }
        }
    }

    private func refreshTimeout(id: UInt32, seconds: Double = 12) {
        pending?.timeout?.cancel()
        pending?.timeout = Task { [weak self] in
            try? await Task.sleep(for: .seconds(seconds))
            guard !Task.isCancelled, let self, self.pending?.id == id else { return }
            self.failPending(BLEProtocolError.timeout)
        }
    }

    private func write(_ frame: Data) async throws {
        guard let peripheral, let requestCharacteristic else {
            throw BLEProtocolError.notReady
        }
        guard writeContinuation == nil else { throw BLEProtocolError.busy }
        try await withCheckedThrowingContinuation { continuation in
            writeContinuation = continuation
            peripheral.writeValue(frame, for: requestCharacteristic, type: .withResponse)
        }
    }

    private func failPending(_ error: Error) {
        guard let current = pending else { return }
        current.timeout?.cancel()
        pending = nil
        current.continuation.resume(throwing: error)
    }

    private func finishPending(status: Int, body: Data) {
        guard let current = pending else { return }
        current.timeout?.cancel()
        pending = nil
        current.continuation.resume(returning: (status, body))
    }
}

extension BLETransport: @preconcurrency CBCentralManagerDelegate {
    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        if central.state == .poweredOn { startScanning() }
        else {
            isReady = false
            isWorking = false
            statusText = "蓝牙不可用"
        }
    }

    func centralManager(_ central: CBCentralManager, didDiscover peripheral: CBPeripheral,
                        advertisementData: [String: Any], rssi RSSI: NSNumber) {
        central.stopScan()
        self.peripheral = peripheral
        let advertisedName = advertisementData[CBAdvertisementDataLocalNameKey] as? String
        discoveredP4 = (advertisedName ?? peripheral.name)?.hasPrefix("P4-CAN") == true
        peripheral.delegate = self
        statusText = "正在连接…"
        central.connect(peripheral)
    }

    func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        statusText = "读取服务…"
        peripheral.discoverServices([T2CANBLEProtocol.service])
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral,
                        error: Error?) {
        isWorking = false
        statusText = error?.localizedDescription ?? "连接失败"
    }

    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral,
                        timestamp: CFAbsoluteTime, isReconnecting: Bool, error: Error?) {
        isReady = false
        isWorking = false
        requestCharacteristic = nil
        responseCharacteristic = nil
        if let current = pending {
            current.timeout?.cancel()
            pending = nil
            current.continuation.resume(throwing: BLEProtocolError.notReady)
        }
        writeContinuation?.resume(throwing: BLEProtocolError.notReady)
        writeContinuation = nil
        statusText = "连接已断开"
    }
}

extension BLETransport: @preconcurrency CBPeripheralDelegate {
    func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        guard error == nil,
              let service = peripheral.services?.first(where: { $0.uuid == T2CANBLEProtocol.service })
        else {
            statusText = error?.localizedDescription ?? "未找到配置服务"
            isWorking = false
            return
        }
        peripheral.discoverCharacteristics(
            [T2CANBLEProtocol.request, T2CANBLEProtocol.response], for: service)
    }

    func peripheral(_ peripheral: CBPeripheral,
                    didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        guard error == nil else {
            statusText = error!.localizedDescription
            isWorking = false
            return
        }
        requestCharacteristic = service.characteristics?.first {
            $0.uuid == T2CANBLEProtocol.request
        }
        responseCharacteristic = service.characteristics?.first {
            $0.uuid == T2CANBLEProtocol.response
        }
        guard requestCharacteristic != nil, let responseCharacteristic else {
            statusText = "配置特征不完整"
            isWorking = false
            return
        }
        peripheral.setNotifyValue(true, for: responseCharacteristic)
    }

    func peripheral(_ peripheral: CBPeripheral,
                    didUpdateNotificationStateFor characteristic: CBCharacteristic,
                    error: Error?) {
        guard characteristic.uuid == T2CANBLEProtocol.response,
              error == nil, characteristic.isNotifying else {
            statusText = error?.localizedDescription ?? "订阅响应失败"
            isWorking = false
            return
        }
        isReady = true
        isP4 = discoveredP4
        isWorking = false
        statusText = "已连接"
        if !discoveredP4 {
            Task { [weak self] in
                guard let self else { return }
                for attempt in 0..<3 {
                    do {
                        let (status, data) = try await self.request(
                            method: "GET", path: "/api/can/master", body: Data())
                        if status == 200,
                           let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
                           object["txHeld"] is Bool {
                            self.isP4 = true
                        }
                        break
                    } catch BLEProtocolError.busy where attempt < 2 {
                        try? await Task.sleep(for: .milliseconds(300))
                    } catch {
                        break
                    }
                }
            }
        }
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic,
                    error: Error?) {
        guard error == nil, characteristic.uuid == T2CANBLEProtocol.response,
              let data = characteristic.value,
              let frame = T2CANBLEProtocol.parseResponse(data),
              var current = pending, current.id == frame.id else { return }
        current.status = frame.status
        current.body.append(frame.payload)
        guard current.body.count <= 8192 else {
            failPending(BLEProtocolError.invalidResponse)
            return
        }
        pending = current
        if frame.flags & T2CANBLEProtocol.end != 0 {
            finishPending(status: current.status, body: current.body)
        } else {
            refreshTimeout(id: current.id)
        }
    }

    func peripheral(_ peripheral: CBPeripheral, didWriteValueFor characteristic: CBCharacteristic,
                    error: Error?) {
        guard characteristic.uuid == T2CANBLEProtocol.request,
              let continuation = writeContinuation else { return }
        writeContinuation = nil
        if let error { continuation.resume(throwing: error) }
        else { continuation.resume() }
    }
}

