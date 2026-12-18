# 内核绑定类：gomobile 生成的 Java 类通过类名绑定 JNI 符号，不能被混淆或移除
-keep class mobilecore.** { *; }
-keep class go.** { *; }
-dontwarn mobilecore.**
-dontwarn go.**

# 工作目录切换：按类名与方法名绑定 JNI 符号
-keep class com.riolu.vpn.vpn.NativeWorkDir { *; }

# OkHttp 与其可选依赖
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# 公式渲染：jlatexmath 通过类名反射加载字体、符号与解析类，不能被混淆或移除
-keep class org.scilab.forge.jlatexmath.** { *; }
-keep class ru.noties.jlatexmath.** { *; }
-dontwarn org.scilab.forge.jlatexmath.**
-dontwarn ru.noties.jlatexmath.**

# 协程：保留调度器工厂与异常处理器的类名，供运行时按名查找
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}

# 调试日志剥离：release 混淆时移除 android.util.Log.d / Log.v 调用，只留 WARN 及以上
-assumenosideeffects class android.util.Log {
    public static int d(...);
    public static int v(...);
}

# Code Mode 脚本引擎：Rhino 的 Java 互操作辅助类引用了 Android 不提供的 java.beans，
# 沙箱本身已禁用 Java 访问，这里忽略缺失类并保留引擎实现，避免 R8 裁剪掉反射用到的类
-keep class org.mozilla.javascript.** { *; }
-dontwarn java.beans.**
-dontwarn org.mozilla.javascript.**

# PDF 提取：PDFBox 通过反射加载安全处理器、字体与字形类，保留实现与资源绑定
-keep class com.tom_roush.pdfbox.** { *; }
-keep class com.tom_roush.fontbox.** { *; }
-keep,allowobfuscation class * extends com.tom_roush.pdfbox.pdmodel.encryption.SecurityHandler {
    public <init>(...);
}
-dontwarn com.tom_roush.**
