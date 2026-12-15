# The default Android optimize configuration enables R8 full-mode optimization.
# AndroidViewModelFactory looks up this application constructor reflectively.
-keepclassmembers class com.weiboreopen.app.WeiboAppViewModel {
    public <init>(android.app.Application);
}

# The resolved dependencies supply consumer rules for these runtime entry points:
# - kotlinx.serialization annotations, Companion lookup and $$serializer descriptors
# - RoomDatabase and its generated implementation constructor. DAO and entity adapters are called directly.
# - OkHttp's PublicSuffixDatabase resource lookup and optional JVM providers. Okio is called directly.
# - Media3's reflective ExoPlayer renderer and media source factories, plus Coil 3's platform type alias.
# - ProfileInstaller's receiver/provider via the manifest, and its initializer via AndroidX Startup
