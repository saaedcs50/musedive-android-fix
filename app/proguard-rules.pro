# Rules are added with the code that needs them (DESIGN.md "Dependencies").

# Shizuku loads the user service by class name in its own process.
-keep class gg.neighbor.musedive.shizuku.ShizukuSetupService { *; }
-keep class gg.neighbor.musedive.shizuku.IShizukuSetupService { *; }
-keep class gg.neighbor.musedive.shizuku.IShizukuSetupService$Stub { *; }
