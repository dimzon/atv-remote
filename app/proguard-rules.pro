# Gson использует reflection: модели помечены @Keep + @SerializedName.
# Дополнительные правила не нужны; если появится модель без @Keep — сборка не считается готовой.
-dontwarn com.google.gson.**
