# R8/ProGuard: release-сборка идёт с isMinifyEnabled = true.
# Правила ниже защищают то, что R8 не видит статически: JNI-биндинги gomobile
# и рефлексию, через которую приложение общается с libbox.aar.

# gomobile / sing-box (libbox.aar): JNI-биндинги, PlatformInterface Proxy
# и рефлексия InterfaceUpdateListener.updateDefaultInterface(String, Int)
-keep class go.** { *; }
-dontwarn go.**
-keep class io.nekohasekai.** { *; }
-dontwarn io.nekohasekai.**

# Сохраняем имена файлов и номера строк для читаемых стектрейсов в AppLog
-keepattributes SourceFile,LineNumberTable
