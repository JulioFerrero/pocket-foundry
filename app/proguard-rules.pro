# Names stay as written: a crash in a player's Logs reads without a mapping file.
-dontobfuscate

# Termux:X11 is reached by name from its native code (JNI): libXlorie.so registers CmdEntryPoint's methods as it loads.
-keep class com.termux.x11.** { *; }

# commons-compress's zstd codec needs zstd-jni, which the app leaves out: it opens .tar.xz, .tar.gz and .zip.
-dontwarn com.github.luben.zstd.**

# JavaSteam makes Steam's messages, their headers, its handlers, friends cache and services by reflection.
-keepclassmembers class * implements in.dragonbra.javasteam.base.ISteamSerializable { <init>(); }
-keepclassmembers class * extends in.dragonbra.javasteam.steam.handlers.ClientMsgHandler { <init>(); }
-keepclassmembers class * extends in.dragonbra.javasteam.steam.handlers.steamfriends.cache.Account { <init>(); }
-keepclassmembers class * extends in.dragonbra.javasteam.steam.handlers.steamunifiedmessages.UnifiedService { <init>(...); }
-keepclassmembers class * extends com.google.protobuf.GeneratedMessage { public static ** newBuilder(); }
-keepclassmembers enum in.dragonbra.javasteam.enums.** { *** code; public static ** from(...); }
# Only Steam's game downloads use it, and Pocket Foundry makes none.
-dontwarn org.tukaani.xz.**
