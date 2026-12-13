# JSch (com.github.mwiede:jsch) loads cipher / KEX / MAC / signature implementations by class name
# from its config strings via reflection, so R8 must not rename or remove them.
-keep class com.jcraft.jsch.** { *; }
-dontwarn com.jcraft.jsch.**
# JSch can optionally use BouncyCastle / jzlib if present; ignore if they are not on the classpath.
-dontwarn org.bouncycastle.**
-dontwarn com.jcraft.jzlib.**
-dontwarn org.ietf.jgss.**
