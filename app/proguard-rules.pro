# GoRP release 的 R8 规则。库自带的规则（OkHttp、Coil、Room、kotlinx、androidx）不在这里重复。

# 崩溃堆栈能对回源码行号：保留行号，文件名统一成 SourceFile；mapping.txt 由 CI 随 release 包上传。
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# 卡页面 WebView 的 JS 桥（ui/chat/CardFrame.kt）：页面脚本按方法名字面调用，改名或裁掉整个桥就失效。
-keepattributes JavascriptInterface
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# kotlinx.serialization：官方推荐规则。库内置规则已覆盖大部分，这里兜住 R8 full mode 下 Companion / serializer() 被裁的情况。
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> {
    static <1>$Companion Companion;
}
-if @kotlinx.serialization.Serializable class ** {
    static **$* *;
}
-keepclassmembers class <2>$<3> {
    kotlinx.serialization.KSerializer serializer(...);
}
-if @kotlinx.serialization.Serializable class ** {
    public static ** INSTANCE;
}
-keepclassmembers class <1> {
    public static <1> INSTANCE;
    kotlinx.serialization.KSerializer serializer(...);
}

# data/memory/TableSql.kt 用反射找 JVM 单测里的 JDBC 驱动，App 里本来就没有，找不到时走 Android SQLite。
-dontwarn dev.gorp.app.data.memory.JdbcSqlDriver
