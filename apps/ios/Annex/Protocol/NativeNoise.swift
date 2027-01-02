import Foundation
import AnnexCore

final class PeerAuthenticator {
    private var handle: UInt64
    init(initiator: Bool, material: PairingMaterial) throws {
        let pairing = Data(material.id.utf8)
        handle = material.secret.withUnsafeBytes { secret in pairing.withUnsafeBytes { id in
            annex_create(initiator ? 1 : 0, secret.bindMemory(to: UInt8.self).baseAddress, material.secret.count, id.bindMemory(to: UInt8.self).baseAddress, pairing.count)
        } }
        guard handle != 0 else { throw AnnexError.failure("Could not initialize authenticated channel") }
    }
    deinit { annex_destroy(handle) }
    func call(_ operation: Int32, input: Data = Data()) throws -> Data { try Self.invoke(handle: handle, operation: operation, input: input) }
    static func validate(_ data: Data) throws { _ = try invoke(handle: 0, operation: 5, input: data) }
    private static func invoke(handle: UInt64, operation: Int32, input: Data) throws -> Data {
        var output = [UInt8](repeating: 0, count: 16384)
        let capacity = output.count
        let n = input.withUnsafeBytes { bytes in annex_call(handle, operation, bytes.bindMemory(to: UInt8.self).baseAddress, input.count, &output, capacity) }
        guard n >= 0 else { throw AnnexError.failure("Protocol rejected operation: \(String(decoding: output.prefix(max(0,-n-1)), as: UTF8.self))") }
        return Data(output.prefix(n))
    }
}
