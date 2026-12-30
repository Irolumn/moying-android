# Release 深度混淆：不暴露 Kotlin 源文件名与精确行号（崩溃回溯使用本地生成的 mapping.txt）
-repackageclasses 'm'
-allowaccessmodification

# 正式版剥离冗余 Debug/Verbose 日志调用
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}

# 保留应用内全部枚举名称：外观与玻璃偏好通过 enum.name / valueOf 持久化，确保升级兼容
-keep enum com.moying.app.** { *; }
