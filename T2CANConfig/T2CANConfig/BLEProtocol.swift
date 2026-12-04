import Foundation

enum BLEProtocolError: LocalizedError {
    case notReady
    case invalidResponse
    case busy
    case timeout
    case http(Int, String)

    var errorDescription: String? {
        switch self {
        case .notReady: return "蓝牙尚未连接"
        case .invalidResponse: return "模块响应格式错误"
        case .busy: return "上一条请求尚未完成"
        case .timeout: return "模块响应超时"
        case let .http(status, body): return "模块返回 HTTP \(status)：\(body)"
        }
    }
}

enum T2CANBLEProtocol {
    static let service = CBUUID(string: "7D2EA001-4F58-4F84-A2D7-13A9B5A33050")
    static let request = CBUUID(string: "7D2EA002-4F58-4F84-A2D7-13A9B5A33050")
    static let response = CBUUID(string: "7D2EA003-4F58-4F84-A2D7-13A9B5A33050")
    static let requestMagic: UInt8 = 0xA5
    static let responseMagic: UInt8 = 0x5A
    static let version: UInt8 = 1
    static let begin: UInt8 = 0x01
    static let end: UInt8 = 0x02
    static let error: UInt8 = 0x04
    static let requestHeader = 8
    static let responseHeader = 10

    static func validFirmwareImage(_ image: Data) -> Bool {
        guard image.count >= 64 * 1024, image.count <= 3 * 1024 * 1024 else { return false }
        return image[0] == 0xE9 && image[13] == 0 &&
            (image[12] == 0x12 || image[12] == 0x0D)
    }

    static func requestFrames(id: UInt32, method: String, path: String,
                              body: Data, maximumWrite: Int) -> [Data] {
        var payload = Data(path.utf8)
        payload.append(0x0A)
        payload.append(body)
        let chunkSize = max(1, maximumWrite - requestHeader)
        let methodByte: UInt8 = method.uppercased() == "GET" ? 0 : 1
        var frames: [Data] = []
        var offset = 0
        repeat {
            let count = min(chunkSize, payload.count - offset)
            var frame = Data([
                requestMagic, version, 0, methodByte,
                UInt8(truncatingIfNeeded: id), UInt8(truncatingIfNeeded: id >> 8),
                UInt8(truncatingIfNeeded: id >> 16), UInt8(truncatingIfNeeded: id >> 24)
            ])
            var flags: UInt8 = offset == 0 ? begin : 0
            if offset + count >= payload.count { flags |= end }
            frame[2] = flags
            if count > 0 { frame.append(payload[offset..<(offset + count)]) }
            frames.append(frame)
            offset += count
        } while offset < payload.count
        return frames
    }

    static func parseResponse(_ data: Data) ->
        (id: UInt32, status: Int, flags: UInt8, payload: Data)? {
        guard data.count >= responseHeader,
              data[0] == responseMagic, data[1] == version else { return nil }
        let id = UInt32(data[4]) | UInt32(data[5]) << 8 |
            UInt32(data[6]) << 16 | UInt32(data[7]) << 24
        let status = Int(data[8]) | Int(data[9]) << 8
        return (id, status, data[2], data.dropFirst(responseHeader))
    }
}

// BLEProtocol.swift imports CoreBluetooth through BLETransport's app target.
@preconcurrency import CoreBluetooth

