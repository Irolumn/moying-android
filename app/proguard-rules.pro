# 保留崩溃堆栈文件名与行号便于定位线上问题
-keepattributes SourceFile,LineNumberTable

# 保留应用内全部枚举名称：外观与玻璃偏好通过 enum.name / valueOf 持久化，确保升级兼容
-keep enum com.moying.app.** { *; }

# IjkPlayerController 为可选反射探测回退，默认不打包 libijk
-dontwarn tv.danmaku.ijk.**
