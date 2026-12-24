package ru.luna.bluetts;
import static ru.luna.bluetts.TtsValidation.Failure.*;
public class TtsValidationTest {
    private static int n;
    private static void check(TtsValidation.Failure expected,boolean ready,String language,boolean voiceValid,CharSequence text) {
        TtsValidation.Failure actual=TtsValidation.request(ready,language,voiceValid,text);
        if(expected!=actual)throw new AssertionError("case "+n+" mismatch");n++;
    }
    public static void main(String[] args) {
        check(null,true,"rus",true,"Тест");
        check(null,true,"RU",true,"Тест");
        check(null,true,"ru-RU",true,"Тест");
        check(null,true,"rus_RUS",true,"Тест");
        check(LANGUAGE_UNAVAILABLE,true,"ru-fake",true,"Тест");
        check(null,true,"",true,"Тест");
        check(null,true,null,true,"Тест");
        check(MODEL_NOT_READY,false,"rus",true,"Тест");
        check(LANGUAGE_UNAVAILABLE,true,"eng",true,"Тест");
        check(VOICE_UNAVAILABLE,true,"rus",false,"Тест");
        check(INVALID_TEXT,true,"rus",true,"  ");
        check(INVALID_TEXT,true,"rus",true,null);
        check(INVALID_TEXT,true,"rus",true,new String(new char[12001]).replace('\0','x'));
        check(null,true,"ru",true,new String(new char[12000]).replace('\0','x'));
        for(TtsValidation.Failure value:TtsValidation.Failure.values())if(value.label.length()>80)throw new AssertionError("safe label");
        System.out.println(n+" checks passed; diagnostic labels are fixed enum constants");
    }
}
