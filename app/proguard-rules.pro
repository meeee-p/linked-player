# Extra shrinker rules for Linked Player.
# The libraries the app uses (Media3, Compose, Guava) ship their own rules, so none are needed yet.
# If a release build crashes but a debug build doesn't, a "-keep" rule may be missing here.

# jaudiotagger (writes tags into music files). It looks up some classes by name, so keep it whole,
# and it refers to desktop-Java image classes that Android doesn't have and the app never uses.
-keep class org.jaudiotagger.** { *; }
-dontwarn org.jaudiotagger.**
-dontwarn java.awt.**
-dontwarn javax.imageio.**
-dontwarn javax.swing.**
