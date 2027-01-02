import Foundation

enum Framing {
    static func split(number: UInt16, body: Data, attBytes: Int) throws -> [Data] {
        guard (8...512).contains(attBytes), !body.isEmpty, body.count <= 16384 else { throw AnnexError.failure("Invalid frame size") }
        let size = attBytes - 7, count = (body.count + size - 1) / size
        return (0..<count).map { index in
            var bytes = Data([1, UInt8(truncatingIfNeeded: number), UInt8(truncatingIfNeeded: number >> 8), UInt8(truncatingIfNeeded: index), UInt8(truncatingIfNeeded: index >> 8), UInt8(truncatingIfNeeded: count), UInt8(truncatingIfNeeded: count >> 8)])
            bytes.append(body.subdata(in: index*size..<min((index+1)*size,body.count))); return bytes
        }
    }
}
struct Reassembler {
    private var number: UInt16 = 0, count = 0, next = 0
    private var started: TimeInterval = 0
    private var body = Data()
    mutating func push(_ data: Data, now: TimeInterval) throws -> (UInt16, Data)? {
        do { return try append(data, now: now) } catch { self = Reassembler(); throw error }
    }
    private mutating func append(_ data: Data, now: TimeInterval) throws -> (UInt16, Data)? {
        let b = [UInt8](data)
        guard (8...512).contains(b.count), b[0] == 1 else { throw AnnexError.failure("Invalid fragment") }
        func u16(_ at: Int) -> Int { Int(b[at]) | Int(b[at+1]) << 8 }
        let n = UInt16(u16(1)), index = u16(3), total = u16(5)
        guard (1...16384).contains(total), index < total else { throw AnnexError.failure("Invalid fragment count") }
        if next == 0 { guard index == 0 else { throw AnnexError.failure("Fragment out of order") }; number = n; count = total; started = now }
        guard now - started >= 0, now - started <= 15, number == n, count == total, next == index, body.count + b.count - 7 <= 16384 else { throw AnnexError.failure("Fragment order, size or timeout failure") }
        body.append(contentsOf: b.dropFirst(7)); next += 1
        if next == count { let result = (number, body); self = Reassembler(); return result }
        return nil
    }
}
