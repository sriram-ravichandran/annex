import app.annex.core.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import kotlinx.serialization.json.*;
public class Watch {
 static BufferedReader in;
 static PrintWriter out;
 static Json json=ModelsKt.getWireJson();
 static byte[] receive(int expected) throws Exception {
   var r = new Reassembler();
   for(;;) {
     var p = r.push(Base64.getDecoder().decode(in.readLine()),System.nanoTime()/1000000);
     if(p != null){ if(p.getFirst()!=expected) throw new AssertionError(); return p.getSecond(); }
   }
 }
 static void send(int n,byte[] msg){
   for(var frame: Framing.INSTANCE.split(n,msg,20)) out.println(Base64.getEncoder().encodeToString(frame));
 }
 static JsonObject read(PeerAuthenticator peer,int number,String type) throws Exception {
   var obj = (JsonObject)json.parseToJsonElement(new String(peer.open(number,receive(number))));
   if(!obj.get("type").toString().equals("\""+type+"\"")) throw new AssertionError();
   return (JsonObject)obj.get("payload");
 }
 public static void main(String[] args) throws Exception {
   var child = new ProcessBuilder(args[0]).redirectError(ProcessBuilder.Redirect.INHERIT).start();
   in = child.inputReader(); out = new PrintWriter(child.getOutputStream(),true);
   var id = "0123456789abcdef0123456789abcdef";
   var secret = new byte[32]; Arrays.fill(secret,(byte)7);
   out.println("annex://pair?v=1&id="+id+"&secret="+Base64.getUrlEncoder().withoutPadding().encodeToString(secret));
   var row = json.decodeFromString(Measurement.Companion.serializer(),Files.readString(Path.of("tests/fixtures/measurement.json")));
   row.validate();
   var records = (JsonArray)json.parseToJsonElement("["+row.encoded()+"]");
   var batch = new PendingBatch(records);
   for(int i=0;i<2;i++)try(var watch=new PeerAuthenticator(false,secret,id)){
    watch.readHandshake(receive(0)); send(0,watch.writeHandshake());
    var ready = read(watch,0,"SESSION_READY");
    if (!Boolean.toString(i == 0).equals(ready.get("accessoryServices").toString())) throw new AssertionError("Incorrect accessory mode");
    send(0,watch.seal("{\"type\":\"SESSION_READY\",\"payload\":{\"deviceId\":\"synthetic-watch\"}}".getBytes()));
    send(1,watch.seal(("{\"type\":\"HEALTH_BATCH\",\"payload\":{\"records\":"+records+"}}").getBytes()));
    read(watch,1,"RESUME_QUERY");
    if(i==0)continue;
    var items = (JsonArray)read(watch,2,"DURABLE_ACK").get("items");
    var ack = json.decodeFromString(AckItem.Companion.serializer(),items.get(0).toString());
    if(!batch.matches(List.of(ack))||!"already_stored".equals(ack.getStatus()))throw new AssertionError();
   }
   if(child.waitFor()!=0)throw new AssertionError();
   System.out.println("PASS JVM/Kotlin to Swift over 20-byte frames: QR, two native sessions, SQLite commit, lost receipt, reconnect, deduplication, ACK match.");
 }
}
