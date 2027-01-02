import Foundation
import Security

struct PairingMaterial: Codable {
    let id: String, secret: Data
    static func parse(_ text: String) throws -> PairingMaterial {
        guard let u = URLComponents(string: text), u.scheme == "annex", u.host == "pair" else { throw AnnexError.failure("This is not an Annex pairing QR") }
        let items = u.queryItems ?? []
        guard items.count == 3, Set(items.map(\.name)) == Set(["v","id","secret"]), items.first(where: { $0.name == "v" })?.value == "1",
              let id = items.first(where: { $0.name == "id" })?.value, id.count == 32, id.allSatisfy({ $0.isHexDigit && !$0.isUppercase }),
              let base = items.first(where: { $0.name == "secret" })?.value, base.count == 43,
              let bytes = Data(base64Encoded: base.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/") + "="), bytes.count == 32 else { throw AnnexError.failure("Invalid pairing material") }
        return PairingMaterial(id: id,secret: bytes)
    }
}
enum PeerStore {
    private static var query: [String: Any] { [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: "app.annex.peer", kSecAttrAccount as String: "watch"] }
    static func load() throws -> PairingMaterial? {
        var q = query; q[kSecReturnData as String] = true
        var result: CFTypeRef?
        let status = SecItemCopyMatching(q as CFDictionary,&result)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess, let data = result as? Data else { throw AnnexError.failure("Pairing key unavailable until first unlock (\(status))") }
        return try JSONDecoder().decode(PairingMaterial.self,from: data)
    }
    static func save(_ material: PairingMaterial) throws {
        let data = try JSONEncoder().encode(material)
        let status = SecItemUpdate(query as CFDictionary,[kSecValueData as String: data] as CFDictionary)
        if status == errSecItemNotFound {
            var q = query; q[kSecValueData as String] = data; q[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            guard SecItemAdd(q as CFDictionary,nil) == errSecSuccess else { throw AnnexError.failure("Could not protect pairing key") }; return
        }
        guard status == errSecSuccess else { throw AnnexError.failure("Could not update pairing key") }
    }
    static func revoke() { SecItemDelete(query as CFDictionary) }
}
