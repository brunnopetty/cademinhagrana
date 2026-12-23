# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile

# Mantém as linhas nos registros da Central de Diagnóstico.
-keepattributes SourceFile,LineNumberTable

# Nomes legíveis das classes do app nos registros; o restante é otimizado normalmente.
-keepnames class com.example.**

# Workers são criados pelo nome da classe gravado no WorkManager.
-keep class * extends androidx.work.ListenableWorker { <init>(...); }

# Provedores TLS opcionais do OkHttp; o Android usa o próprio.
-dontwarn org.bouncycastle.jsse.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
