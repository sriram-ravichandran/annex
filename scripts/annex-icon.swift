// Run with "swift scripts/annex-icon.swift" at the project root on macOS.
// One 100-unit outline for the launcher, notification silhouette and in-app mark.
import Foundation
import CoreGraphics
import ImageIO

let mark = """
M 14 69 L 39 21 C 43.8 11.8 56.2 11.8 61 21 L 86 69
C 92.2 81 74.8 90 68.7 78 L 50 40.4 L 31.3 78 C 25.2 90 7.8 81 14 69 Z
"""
let point = """
M 59.4 73.8 C 59.4 79 55.2 83.2 50 83.2 C 44.8 83.2 40.6 79 40.6 73.8
C 40.6 68.6 44.8 64.4 50 64.4 C 55.2 64.4 59.4 68.6 59.4 73.8 Z
"""
let bg = "101916", lime = "C1FA68", mint = "63E6C0"
let ios = "apps/ios/Annex/Resources/Assets.xcassets"
let res = "apps/wear/app/src/main/res"
func target(_ name: String) throws -> URL {
    let url = URL(fileURLWithPath: name)
    try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
    return url
}
func write(_ file: String, _ data: String) throws {
    try (data+"\n").write(to: target(file), atomically:true, encoding:.utf8)
}
func path(_ d:String) -> CGPath {
    let p = CGMutablePath()
    var it = d.split(whereSeparator: { $0.isWhitespace }).makeIterator()
    func v() -> CGPoint { CGPoint(x:Double(it.next()!)!,y:Double(it.next()!)!) }
    while let op = it.next() {
        switch op {
        case "M": p.move(to:v())
        case "L": p.addLine(to:v())
        case "C":
            let a = v(), b = v(), c = v()
            p.addCurve(to:c,control1:a,control2:b)
        case "Z": p.closeSubpath()
        default: fatalError("Unsupported path command")
        }
    }
    return p
}
let space = CGColorSpace(name:CGColorSpace.sRGB)!
func color(_ hex:String) -> CGColor {
    let value = Int(hex,radix:16)!
    return CGColor(colorSpace:space,components:[CGFloat(value>>16)/255,CGFloat((value>>8)&255)/255,CGFloat(value&255)/255,1])!
}
let stride = 1024
let context = CGContext(data:nil,width:stride,height:stride,bitsPerComponent:8,bytesPerRow:4*stride,space:space,bitmapInfo:CGImageAlphaInfo.noneSkipLast.rawValue)!
context.setFillColor(color(bg))
context.fill(CGRect(x:0,y:0,width:1024,height:1024))
context.translateBy(x:512,y:512)
context.scaleBy(x:8.4,y:-8.4)
context.translateBy(x:-50,y:-50)
context.setFillColor(color(lime)); context.addPath(path(mark)); context.fillPath()
context.setFillColor(color(mint)); context.addPath(path(point)); context.fillPath()
let png = CGImageDestinationCreateWithURL(try target(ios+"/AppIcon.appiconset/AppIcon.png") as CFURL,"public.png" as CFString,1,nil)!
CGImageDestinationAddImage(png,context.makeImage()!,nil)
precondition(CGImageDestinationFinalize(png))
let info = #""info":{"author":"xcode","version":1}"#
try write(ios+"/Contents.json", "{\(info)}")
try write(ios+"/AppIcon.appiconset/Contents.json", """
{"images":[{"filename":"AppIcon.png","idiom":"universal","platform":"ios","size":"1024x1024"}],\(info)}
""")
try write(ios+"/AnnexMark.imageset/Contents.json","""
{"images":[{"filename":"AnnexMark.svg","idiom":"universal"}],"properties":{"preserves-vector-representation":true},\(info)}
""")
let arc = mark.replacingOccurrences(of:"\n",with:" ")
let dot = point.replacingOccurrences(of:"\n",with:" ")
try write(ios+"/AnnexMark.imageset/AnnexMark.svg","""
<svg xmlns="http://www.w3.org/2000/svg" width="80" height="80" viewBox="10 9 80 80">
  <path fill="#\(lime)" d="\(arc)"/>
  <path fill="#\(mint)" d="\(dot)"/>
</svg>
""")
for (name, viewport, offset, first, second) in [
    ("annex_mark",80,-10,lime,mint), ("annex_small",88,-6,"FFFFFF","FFFFFF"),
    ("annex_foreground",168,34,lime,mint)
] {
    let size = name == "annex_foreground" ? 108 : 24
    try write(res+"/drawable/"+name+".xml","""
    <vector xmlns:android="http://schemas.android.com/apk/res/android"
        android:width="\(size)dp" android:height="\(size)dp" android:viewportWidth="\(viewport)" android:viewportHeight="\(viewport)">
        <group android:translateX="\(offset)" android:translateY="\(offset+1)">
            <path android:fillColor="#\(first)" android:pathData="\(arc)"/>
            <path android:fillColor="#\(second)" android:pathData="\(dot)"/>
        </group>
    </vector>
    """)
}
try write(res+"/mipmap-anydpi-v26/ic_launcher.xml","""
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/annex_background"/>
    <foreground android:drawable="@drawable/annex_foreground"/>
    <monochrome android:drawable="@drawable/annex_foreground"/>
</adaptive-icon>
""")
try write(res+"/values/annex_colors.xml","""
<resources>
    <color name="annex_background">#\(bg)</color>
</resources>
""")
