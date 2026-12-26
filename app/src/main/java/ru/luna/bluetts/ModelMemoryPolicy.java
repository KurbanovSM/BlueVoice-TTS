package ru.luna.bluetts;

import android.content.SharedPreferences;

enum ModelMemoryPolicy {
    AUTO("Автоматически · 3 минуты", "Модель прогревается заранее. После трёх минут простоя она выгрузится до следующей озвучки."),
    KEEP("Держать в памяти", "Прогрев включён. Модель остаётся в памяти до ручной выгрузки или завершения процесса."),
    DEMAND("По запросу", "Модель загружается при озвучке и выгружается через три минуты простоя.");

    static final String KEY = "model_memory_policy";
    final String title, description;
    ModelMemoryPolicy(String title, String description) {
        this.title = title;
        this.description = description;
    }

    static ModelMemoryPolicy read(SharedPreferences prefs) {
        String saved = prefs.getString(KEY, "");
        for (ModelMemoryPolicy policy : values()) if (policy.name().equals(saved)) return policy;
        return prefs.getBoolean("auto_warm", true) ? AUTO : DEMAND;
    }
}
