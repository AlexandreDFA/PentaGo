package pt.uminho.pentago.contracts;

import java.util.*;

/** Installation scope, shared by CAOP, regional rail and the public municipality selector. */
public final class MunicipalityScope {
    public static final String DEFAULT = "0303=Braga;0302=Barcelos;0308=Guimarães;0312=Vila Nova de Famalicão;1609=Viana do Castelo";
    private MunicipalityScope() {}
    public static Map<String,String> configured() {
        return parse(System.getProperty("pentago.municipalities", System.getenv().getOrDefault("PENTAGO_MUNICIPALITIES",DEFAULT)));
    }
    public static Map<String,String> parse(String value) {
        var result=new LinkedHashMap<String,String>();
        for(String item:value.split(";",-1)) {
            String[] pair=item.split("=",2);
            if(pair.length!=2||!pair[0].matches("[0-9]{4}")||pair[1].isBlank()||pair[1].length()>120||pair[1].chars().anyMatch(Character::isISOControl))
                throw new IllegalArgumentException("Municípios: usar código DTMN de quatro dígitos=nome, separados por ponto e vírgula");
            if(result.putIfAbsent(pair[0],pair[1].strip())!=null)throw new IllegalArgumentException("Município repetido: "+pair[0]);
        }
        if(result.size()>308)throw new IllegalArgumentException("Demasiados municípios configurados");
        return Collections.unmodifiableMap(result);
    }
}
