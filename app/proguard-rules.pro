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
