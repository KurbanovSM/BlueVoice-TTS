package ru.luna.bluetts;

/** Strict native measurement schema: no arbitrary or user-provided strings enter logs. */
final class StageTimings {
    private static final String[] KEYS={"voice_us","norm_us","g2p_us","dp_us","encoder_us","ve_us","vocoder_us","first_voice_us","first_norm_us","first_g2p_us","first_dp_us","first_encoder_us","first_ve_us","first_vocoder_us","first_total_us","total_us","first_tokens","first_samples","chunks"};
    final String encoded;
    private StageTimings(String encoded){this.encoded=encoded;}
    String summary(){
        java.util.HashMap<String,Long> values=new java.util.HashMap<>();
        for(String p:encoded.split(";")){int i=p.indexOf('=');values.put(p.substring(0,i),Long.parseLong(p.substring(i+1)));}
        String[] keys={"voice_us","norm_us","g2p_us","dp_us","encoder_us","ve_us","vocoder_us"};
        String[] names={"Профиль","Нормализация","G2P","DP","Энкодер","VE","Вокодер"};
        StringBuilder b=new StringBuilder("Нативно до первого PCM: ").append(ms(values.get("first_total_us")));
        for(int i=0;i<keys.length;i++)b.append(i==0?"\n":" | ").append(names[i]).append(": ").append(ms(values.get("first_"+keys[i])));
        b.append("\nНативно всего: ").append(ms(values.get("total_us")));
        for(int i=0;i<keys.length;i++)b.append(i==0?"\n":" | ").append(names[i]).append(": ").append(ms(values.get(keys[i])));
        return b.append("\nПервый фрагмент: токены ").append(count(values.get("first_tokens"))).append(", сэмплы ").append(count(values.get("first_samples"))).append(" | PCM chunks: ").append(count(values.get("chunks"))).toString();
    }
    private static String ms(Long n){return n==null||n<0?"н/д":String.format(java.util.Locale.ROOT,"%.1f мс",n/1000.0);}
    private static String count(Long n){return n==null||n<0?"н/д":String.valueOf(n);}
    static StageTimings parse(String raw){
        if(raw==null||raw.length()>1024)return null;
        String[] parts=raw.split(";",-1);if(parts.length!=KEYS.length+1||!"v=1".equals(parts[0]))return null;
        java.util.HashMap<String,String> values=new java.util.HashMap<>();
        for(int i=1;i<parts.length;i++){
            int eq=parts[i].indexOf('=');if(eq<1)return null;
            String key=parts[i].substring(0,eq),n=parts[i].substring(eq+1);
            if(!n.matches("-1|[0-9]{1,15}")||values.put(key,n)!=null)return null;
        }
        StringBuilder normalized=new StringBuilder("v=1");
        for(String key:KEYS){String value=values.get(key);if(value==null)return null;normalized.append(';').append(key).append('=').append(value);}
        return new StageTimings(normalized.toString());
    }
}
