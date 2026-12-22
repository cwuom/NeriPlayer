# script_jni.cpp 按名字查找这两个类的成员
-keepclassmembers class moe.ouom.neriplayer.mod.engine.ScriptHost {
    java.lang.String call(java.lang.String, java.lang.String);
    byte[] transform(java.lang.String, java.lang.String, byte[], byte[], byte[]);
}
-keepclassmembers class moe.ouom.neriplayer.mod.engine.ScriptException {
    <init>(int, java.lang.String);
}
