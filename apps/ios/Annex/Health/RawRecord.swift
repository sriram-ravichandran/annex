import Foundation
import CryptoKit
import CoreFoundation

enum RawRecord {
    static func hash(_ data: Data) -> String { SHA256.hash(data:data).map { String(format:"%02x",$0) }.joined() }
    static func validate(_ record: Measurement) throws -> Data? {
        guard !record.deleted,record.metric.hasPrefix("raw_") else { return nil }
        guard let d = record.details,let session = d["sessionId"]?.string,UUID(uuidString:session)?.uuidString.lowercased() == session,
              let hash = d["sha256"]?.string,hash.range(of:"^[0-9a-f]{64}$",options:.regularExpression) != nil else { throw AnnexError.failure("Invalid raw session identity or hash") }
        if d["kind"]?.string == "manifest" {
            guard record.recordId == session + ":manifest",let count = d["chunks"]?.number,count.rounded() == count,(1...2048).contains(count),
                  let text = d["totalBytes"]?.string,let bytes = Int(text),(1...1048576).contains(bytes) else { throw AnnexError.failure("Invalid raw manifest") }
            return nil
        }
        guard d["kind"]?.string == "chunk",d["encoding"]?.string == "jsonl-v1",let index = d["index"]?.number,index.rounded() == index,(0...2047).contains(index),
              record.recordId == "\(session):\(Int(index))",let offsetText = d["offset"]?.string,let offset = Int(offsetText),(0...1048576).contains(offset),
              let count = d["byteCount"]?.number,(1...2048).contains(count),count.rounded() == count,
              let encoded = d["base64"]?.string,encoded.utf8.count <= 2732,let data = Data(base64Encoded:encoded),data.count == Int(count),
              offset + data.count <= 1048576,data.last == 10,Self.hash(data) == hash else { throw AnnexError.failure("Invalid raw chunk bounds or checksum") }
        guard let text = String(data:data,encoding:.utf8),let start = WireDate.parse(record.startUtc),let end = WireDate.parse(record.endUtc) else { throw AnnexError.failure("Invalid raw UTF-8 or sample interval") }
        for line in text.dropLast().split(separator:"\n",omittingEmptySubsequences:false) {
            guard let fields = try JSONSerialization.jsonObject(with:Data(line.utf8)) as? [String:Any],(2...16).contains(fields.count),
                  let atText = fields["atUtc"] as? String,atText.hasSuffix("Z"),let at = WireDate.parse(atText),at >= start,at <= end else { throw AnnexError.failure("Invalid raw sample time or structure") }
            for(key,value) in fields where key != "atUtc" {
                guard (1...64).contains(key.count),let number = value as? NSNumber,CFGetTypeID(number) != CFBooleanGetTypeID(),number.doubleValue.isFinite else { throw AnnexError.failure("Raw channel requires a finite numeric value") }
            }
        }
        return data
    }
}
