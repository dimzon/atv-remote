# Gson использует reflection: модели помечены @Keep + @SerializedName.
# androidx.annotation у нас compileOnly — его consumer-rules НЕ применяются к R8,
# поэтому правила @Keep дублируем здесь. Без них R8 full mode сливает модели
# (horizontal class merging) и Gson падает «Abstract classes can't be instantiated»
# (ловили живьём: Polo-сопряжение умирало сразу после configure, до секрета).
-keep,allowobfuscation @interface androidx.annotation.Keep
-keep @androidx.annotation.Keep class *
-keepclassmembers class * { @androidx.annotation.Keep *; }
# Gson @Since/@Until (versioned archive models) rely on runtime annotations.
-keepattributes *Annotation*
-dontwarn com.google.gson.**
