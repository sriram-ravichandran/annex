import Foundation
@main struct Phone {
 static func read() throws -> (UInt16,Data) {
  var reassembler = Reassembler()
  while let frame = readLine() {
   if let result = try reassembler.push(Data(base64Encoded:frame)!,now:ProcessInfo.processInfo.systemUptime) { return result }
  }
  throw AnnexError.failure("Unexpected EOF")
 }
 static func send(_ number: UInt16,_ body: Data) throws {
  for f in try Framing.split(number:number,body:body,attBytes:20) {
   try FileHandle.standardOutput.write(contentsOf:Data((f.base64EncodedString()+"\n").utf8))
  }
 }
 static func main() async throws {
  let repo = try MeasurementRepository(directory: FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString))
  let ingestor = HealthIngestor(repository:repo)
  let material = try PairingMaterial.parse(readLine()!)
  for session in 0...1 {
   let auth = try PeerAuthenticator(initiator:true, material:material)
   try send(0,auth.call(0))
   _ = try auth.call(1,input:read().1)
   let hello = try JSONSerialization.data(withJSONObject: [
    "type": "SESSION_READY", "payload": ["deviceId":"synthetic-phone", "accessoryServices":session == 0] as [String:Any]
   ])
   try send(0,auth.call(2,input:hello))
   func receive(_ type:String) throws -> [String:Any] {
    let (n,b) = try read()
    let envelope = try JSONSerialization.jsonObject(with:auth.call(3,input:Data([UInt8(truncatingIfNeeded:n),UInt8(n >> 8)])+b)) as! [String:Any]
    precondition(envelope["type"] as? String == type)
    return envelope["payload"] as! [String:Any]
   }
   let ready = try receive("SESSION_READY")
   try send(1,auth.call(2,input:Data(#"{"type":"RESUME_QUERY","payload":{}}"#.utf8)))
   let records = try receive("HEALTH_BATCH")
   let acks = try await ingestor.ingest(JSONSerialization.data(withJSONObject:records,options:[.sortedKeys]),expectedDevice:ready["deviceId"] as! String)
   let history = try await repo.history()
   precondition(history.count == 1 && history[0].value == 72 && acks[0].status == (session == 0 ? "stored" : "already_stored"))
   if session == 0 { continue } // Lose the receipt, then reconnect.
   let items = try JSONSerialization.jsonObject(with:JSONEncoder().encode(acks))
   let reply = try JSONSerialization.data(withJSONObject:["type":"DURABLE_ACK","payload":["items":items]])
   try send(2,auth.call(2,input:reply))
  }
 }
}
