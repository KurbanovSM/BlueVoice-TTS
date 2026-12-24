package ru.luna.bluetts;

/** Request checks and a strictly bounded diagnostic vocabulary. Never saves client input. */
final class TtsValidation {
    enum Failure {
        MODEL_NOT_READY("не загружена модель"),
        LANGUAGE_UNAVAILABLE("язык клиента не поддерживается"),
        VOICE_UNAVAILABLE("голос клиента не поддерживается"),
        INVALID_TEXT("пустой или слишком длинный текст"),
        CALLBACK_START("клиент TTS не принял формат аудио"),
        CALLBACK_BUFFER("неподходящий размер буфера клиента TTS"),
        BEFORE_SYNTHESIS("сбой проверки параметров клиента TTS");
        final String label;
        Failure(String label){this.label=label;}
    }
    static boolean russian(String language) {
        if(language==null)return false;
        String locale=language.replace('_','-');
        return "rus".equalsIgnoreCase(locale)||"ru".equalsIgnoreCase(locale)
                ||"ru-RU".equalsIgnoreCase(locale)||"rus-RUS".equalsIgnoreCase(locale);
    }
    static Failure request(boolean modelReady,String language,boolean voiceValid,CharSequence text) {
        if(!modelReady)return Failure.MODEL_NOT_READY;
        if(language!=null&&!language.isEmpty()&&!russian(language))return Failure.LANGUAGE_UNAVAILABLE;
        if(!voiceValid)return Failure.VOICE_UNAVAILABLE;
        if(text==null||text.length()>12000||text.toString().trim().isEmpty())return Failure.INVALID_TEXT;
        return null;
    }
    private TtsValidation(){}
}
