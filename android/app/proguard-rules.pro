# The Google Mobile Ads SDK pulls in WorkManager, whose Room database is created
# by reflection (Class.forName("...WorkDatabase_Impl").newInstance()). Without
# these rules R8 strips the generated class or its constructor and the app
# crashes at start-up in androidx.startup.InitializationProvider.
-keep class * extends androidx.room.RoomDatabase { <init>(); }
-keep class androidx.work.impl.WorkDatabase_Impl { *; }

# Google's QR scanner (ML Kit) looks parts of itself up by reflection; full-mode R8 breaks that.
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.internal.mlkit_code_scanner.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_barcode.** { *; }
