# JNI methods are looked up by their original class and method names.
-keep class app.annex.core.NativeNoise { *; }
# The optional Samsung provider is constructed by class name.
-keep class app.annex.samsung.SamsungSensorProvider { public <init>(android.content.Context,java.lang.String); }
-keepattributes SourceFile,LineNumberTable
