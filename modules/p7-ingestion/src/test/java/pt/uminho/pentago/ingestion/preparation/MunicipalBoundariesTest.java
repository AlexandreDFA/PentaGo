package pt.uminho.pentago.ingestion.preparation;

import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class MunicipalBoundariesTest {
    @Test void preservesPolygonHolesAndRejectsMissingMunicipalities() {
        var documents=new TreeMap<String,String>();int offset=0;
        for(String code:new java.util.TreeSet<>(pt.uminho.pentago.contracts.MunicipalityScope.configured().keySet())) {
            int x=offset++*4;
            documents.put(code,"""
                {"type":"FeatureCollection","features":[{"type":"Feature","properties":{"dtmn":"%s"},"geometry":{"type":"Polygon","coordinates":[
                  [[%d,0],[%d,0],[%d,3],[%d,3],[%d,0]],[[%d,1],[%d,1],[%d,2],[%d,2],[%d,1]]
                ]}}]}
                """.formatted(code,x,x+3,x+3,x,x,x+1,x+2,x+2,x+1,x+1));
        }
        var boundaries=new MunicipalBoundaries(documents);
        assertThat(boundaries.municipality(.5,.5)).isEqualTo("0302");
        assertThat(boundaries.municipality(1.5,1.5)).isNull();
        assertThat(boundaries.municipality(50,-8)).isNull();
        documents.remove("0302");
        assertThatThrownBy(()->new MunicipalBoundaries(documents)).isInstanceOf(IllegalArgumentException.class);
    }
}
