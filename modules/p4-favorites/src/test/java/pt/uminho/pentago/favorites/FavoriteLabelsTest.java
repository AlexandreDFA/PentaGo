package pt.uminho.pentago.favorites;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import static org.mockito.Mockito.mock;
import static org.assertj.core.api.Assertions.assertThat;
class FavoriteLabelsTest {
    @Test void preservesReadableLabelsInExistingPreferences(){
        var service=new FavoriteRoutes(null,mock(PlatformTransactionManager.class),"unused",false);
        var result=service.validate(Map.of("tipo_favorito","PERCURSO","designacao","Casa","origem","41.5,-8.4","destino","41.6,-8.5","preferencias",Map.of("origem_nome","Estação","destino_nome","Universidade","max_transbordos",3)));
        assertThat(((Map<?,?>)result.get("preferencias")).get("origem_nome")).isEqualTo("Estação");
        assertThat(((Map<?,?>)result.get("preferencias")).get("destino_nome")).isEqualTo("Universidade");
    }
}
