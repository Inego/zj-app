# To enable ProGuard in your project, edit project.properties
# to define the proguard.config property as described in that file.
#
# Add project specific ProGuard rules here.
# By default, the flags in this file are appended to flags specified
# in ${sdk.dir}/tools/proguard/proguard-android.txt
# You can edit the include path and order by changing the ProGuard
# include property in project.properties.
#
# For more details, see
#   https://developer.android.com/guide/developing/tools/proguard.html

# Add any project specific keep options here:

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

-verbose

-dontwarn android.support.**
-dontwarn com.badlogic.gdx.backends.android.AndroidFragmentApplication

# BitmapFont / Color: keep if R8 strips them in release builds.
-keep public class com.badlogic.gdx.graphics.g2d.BitmapFont { *; }
-keep public class com.badlogic.gdx.graphics.Color { *; }

# These two lines are used with mapping files; see https://developer.android.com/build/shrink-code#retracing
-keepattributes LineNumberTable,SourceFile
-renamesourcefileattribute SourceFile

# Credential Manager Play services provider + Google ID token types.
-keep class androidx.credentials.playservices.** { *; }
-keep class com.google.android.libraries.identity.googleid.** { *; }

# Android Keystore refresh-token store.
-keep class inego.zungjunggame.android.AndroidKeystoreAuthStore { *; }

# ONNX Runtime's Java API is a JNI surface: the native libraries construct and
# look up these types by name. The default native-method rule keeps the classes
# that declare native methods, but R8 still strips the value types the native
# code returns (TensorInfo, ValueInfo, OnnxModelMetadata), so the first
# createSession/validation dies with NoClassDefFoundError and the app reports
# the engine as unusable. Keep the whole package.
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**
