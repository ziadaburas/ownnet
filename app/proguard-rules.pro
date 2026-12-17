# Keep core Android entry points & Quick Settings Tiles referenced by class name
-keep class com.owntek.ownnet.MainActivity { *; }
-keep class com.owntek.ownnet.vpn.NetVpnService { *; }
-keep class com.owntek.ownnet.speed.SpeedNotificationService { *; }
-keep class com.owntek.ownnet.tile.** { *; }

# Keep ViewModels instantiated by reflection via viewModel()
-keep class * extends androidx.lifecycle.ViewModel {
    <init>(...);
}
-keep class * extends androidx.lifecycle.AndroidViewModel {
    <init>(...);
}

# Keep enum names serialized to SharedPreferences / DataStore via valueOf()
-keepclassmembers enum com.owntek.ownnet.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Keep Room database & entities
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class *

# Remove verbose/debug logging calls in release builds
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}
