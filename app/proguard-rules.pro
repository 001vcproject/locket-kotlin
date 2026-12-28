# Locket ProGuard / R8 release rules

# SQLCipher native library & JNI bindings
-keep class net.zetetic.** { *; }
-keep class net.sqlcipher.** { *; }
-dontwarn net.zetetic.**
-dontwarn net.sqlcipher.**

# Room entities, DAOs, and generated implementations
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class *
-keepclassmembers @androidx.room.Entity class * { *; }
-dontwarn androidx.room.paging.**

# Moshi reflection / generated adapters
-keepattributes Signature, RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations, AnnotationDefault
-keepclassmembers class * {
    @com.squareup.moshi.FromJson *;
    @com.squareup.moshi.ToJson *;
}
-keep class com.squareup.moshi.** { *; }
-dontwarn com.squareup.moshi.**

# Keep core sync & model classes serialized via Moshi/JSON
-keep class com.example.core.data.** { *; }
-keep class com.example.core.account.** { *; }

# Keep stack trace line numbers (obfuscated source file name)
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
