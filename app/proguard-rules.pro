# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.

# Keep service classes
-keep class com.owntek.ownnet.vpn.NetVpnService { *; }
-keep class com.owntek.ownnet.speed.SpeedNotificationService { *; }

# Keep main activity
-keep class com.owntek.ownnet.MainActivity { *; }
