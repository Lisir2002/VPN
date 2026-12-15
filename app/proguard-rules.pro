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
