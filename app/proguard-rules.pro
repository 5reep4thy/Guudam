# The encryption and database libraries call these from native code.
-keep class org.signal.libsignal.** { *; }
-keep class net.zetetic.database.** { *; }
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
