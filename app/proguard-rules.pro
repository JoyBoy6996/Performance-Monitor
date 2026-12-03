# Keep Shizuku APIs and service implementation
-keep class rikka.shizuku.** { *; }
-dontwarn rikka.shizuku.**

# AIDL / Shizuku UserService
-keep class com.framescope.monitor.shell.IShizukuService { *; }
-keep class com.framescope.monitor.shell.IShizukuService$* { *; }
-keep class com.framescope.monitor.shell.ShizukuUserService { *; }
-keep class com.framescope.monitor.shell.ShizukuUserService$* { *; }

# Daemon entry points (launched by class name via app_process)
-keep class com.qstats.fpsmonitor.daemon.** { *; }
-keep class com.framescope.monitor.daemon.QstatsDaemonMain { *; }
-keep class com.framescope.monitor.daemon.QstatsDaemonMain$* { *; }

# Conscrypt 2.5.3 wraps socket factories with these platform adapters only on
# API <19 and API 19–21. FrameScope supports API 26+, where neither wrapper
# is reachable. Keep all other missing-class diagnostics enabled.
-dontwarn com.android.org.conscrypt.SSLParametersImpl
-dontwarn org.apache.harmony.xnet.provider.jsse.SSLParametersImpl
