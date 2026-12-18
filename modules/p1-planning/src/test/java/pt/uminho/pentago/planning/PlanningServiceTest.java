package pt.uminho.pentago.planning;

import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class PlanningServiceTest {
    @Test void attachesThePublishedOperatorWebsiteToEachTransitStageWithoutExtraLookupsPerAlternative(){
        var db=mock(JdbcTemplate.class);var motis=mock(MotisClient.class);
        when(db.queryForList(startsWith("SELECT p.id,p.dataset_id"))).thenReturn(List.of(Map.of("id",1,"dataset_id","dataset","instance_url","http://engine")));
        when(db.queryForList(startsWith("SELECT f.feed_id AS fonte"),eq("dataset"))).thenReturn(List.of(Map.of("fonte","tub")));
        when(db.queryForList(startsWith("SELECT r.identity_id AS id_linha"),eq("dataset"),eq("tub"),eq("43")))
            .thenReturn(List.of(Map.of("id_linha","stable-line","website_operador","https://www.tub.pt/")));
        var service=new PlanningService(db,motis);
        var search=service.begin(Map.of("origem","41.5,-8.4","destino","41.6,-8.5","data_viagem",LocalDate.now(ZoneId.of("Europe/Lisbon")).plusDays(1).toString(),"hora_viagem","08:00"));
        service.validateLocations(search);service.validateDateTime(search);service.loadTransport(search);
        var journey=new HashMap<>(itinerary("BUS",0,false));
        @SuppressWarnings("unchecked")var leg=new HashMap<>(((List<Map<String,Object>>)journey.get("legs")).getFirst());
        leg.put("routeId","tub_43");leg.put("agencyName","Transportes Urbanos de Braga");journey.put("legs",List.of(leg));
        when(motis.get(anyString(),eq("/api/v6/plan"),anyMap())).thenReturn(Map.of("itineraries",List.of(journey,journey)));
        @SuppressWarnings("unchecked")var alternatives=(List<Map<String,Object>>)service.determine(search).get("percursos");
        assertThat(alternatives).hasSize(2);
        for(var alternative:alternatives){
            @SuppressWarnings("unchecked")var stages=(List<Map<String,Object>>)alternative.get("etapas");
            assertThat(stages.getFirst()).containsEntry("website_operador","https://www.tub.pt/").containsEntry("nome_operador","Transportes Urbanos de Braga");
        }
        verify(db,times(1)).queryForList(startsWith("SELECT r.identity_id AS id_linha"),eq("dataset"),eq("tub"),eq("43"));
    }
    @Test void mapStopsRejectsLargeAreasBeforeDatabaseAccess(){
        var db=mock(JdbcTemplate.class);
        var service=new PlanningService(db,mock(MotisClient.class));
        assertThatThrownBy(()->service.mapStops("dataset",41,-9,42,-8)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(db);
    }
    @Test void mapStopsUsesPublishedDatasetAndReportsTruncation(){
        String dataset="dc9bc72b-2c9c-33ee-aa50-1abb5c13a22c";
        var db=mock(JdbcTemplate.class);
        when(db.queryForList(startsWith("SELECT b.instance_url"),eq(String.class),eq(dataset))).thenReturn(List.of("http://engine"));
        var row=Map.<String,Object>of("id","tub_1","nome","Paragem","latitude",41.5,"longitude",-8.4,"fonte","tub");
        when(db.queryForList(startsWith("SELECT CONCAT(f.feed_id"),eq(dataset),eq(41.4),eq(41.6),eq(-8.5),eq(-8.3))).thenReturn(Collections.nCopies(501,row));
        var result=new PlanningService(db,mock(MotisClient.class)).mapStops(dataset,41.4,-8.5,41.6,-8.3);
        assertThat(result.get("versao_dados")).isEqualTo(dataset);
        assertThat(result.get("limitado")).isEqualTo(true);
        assertThat((List<?>)result.get("paragens")).hasSize(500);
    }
    @Test void refreshWithoutFaresUsesExactTripAndBoardingMargin(){
        String dataset="dc9bc72b-2c9c-33ee-aa50-1abb5c13a22c";
        var db=mock(JdbcTemplate.class);var motis=mock(MotisClient.class);
        when(db.queryForList(startsWith("SELECT b.instance_url"),eq(String.class),eq(dataset))).thenReturn(List.of("http://engine"));
        var leg=Map.<String,Object>of("mode","BUS","routeId","tub_7","tripId","trip-exact","startTime","2026-12-12T09:09:00Z","endTime","2026-12-12T09:10:00Z",
            "from",Map.of("stopId","tub_477"),"to",Map.of("stopId","tub_479"));
        var exact=Map.<String,Object>of("legs",List.of(leg),"fareTransfers",List.of(Map.of("amount",1.55)));
        var other=new HashMap<>(leg);other.put("tripId","later-trip");
        when(motis.get(anyString(),eq("/api/v6/refresh-itinerary"),anyMap())).thenReturn(Map.of("legs",List.of(leg)));
        when(motis.get(anyString(),eq("/api/v6/plan"),anyMap())).thenReturn(Map.of("itineraries",List.of(Map.of("legs",List.of(other)),exact)));
        assertThat(new PlanningService(db,motis).reconfirm(Map.of("versao_dados",dataset,"id_itinerario","native-id")).get("itinerario")).isEqualTo(exact);
        verify(motis).get(eq("http://engine"),eq("/api/v6/plan"),argThat(q->"tub_477".equals(q.get("fromPlace"))&&"2026-12-12T09:08:00Z".equals(q.get("time"))));
    }
    @Test void reconfirmsCapturedDatasetAndIgnoresClientFares(){
        String dataset="dc9bc72b-2c9c-33ee-aa50-1abb5c13a22c";
        var db=mock(JdbcTemplate.class);var motis=mock(MotisClient.class);
        when(db.queryForList(startsWith("SELECT b.instance_url"),eq(String.class),eq(dataset))).thenReturn(List.of("http://captured-engine"));
        var nativeJourney=Map.<String,Object>of("legs",List.of(Map.of("mode","BUS","tripId","actual-trip")),
            "fareTransfers",List.of(Map.of("amount",2)));
        when(motis.get(eq("http://captured-engine"),eq("/api/v6/refresh-itinerary"),anyMap())).thenReturn(nativeJourney);
        var result=new PlanningService(db,motis).reconfirm(Map.of("versao_dados",dataset,"id_itinerario","native-id","tarifas",Map.of("amount",0.01)));
        assertThat(result.get("versao_dados")).isEqualTo(dataset);
        assertThat(result.get("itinerario")).isEqualTo(nativeJourney);
        verify(motis).get(eq("http://captured-engine"),eq("/api/v6/refresh-itinerary"),eq(Map.of("itineraryId","native-id","withFares","true","requireDisplayNameMatch","true")));
    }
    @Test void pinsPublicationFiltersWalkingAndNeverFabricatesFareTotals(){
        var db=mock(JdbcTemplate.class);var motis=mock(MotisClient.class);
        when(db.queryForList(startsWith("SELECT p.id,p.dataset_id"))).thenReturn(List.of(Map.of("id",2L,"dataset_id","dataset","instance_url","http://captured-engine")));
        when(db.queryForList(startsWith("SELECT f.feed_id AS fonte"),eq("dataset"))).thenReturn(List.of(Map.of("fonte","tub","versao","feed-snapshot")));
        var service=new PlanningService(db,motis);
        var search=service.begin(Map.of("origem","41.5,-8.4","destino","41.6,-8.5","data_viagem",LocalDate.now(ZoneId.of("Europe/Lisbon")).plusDays(1).toString(),"hora_viagem","08:00","max_distancia_pe",200));
        service.validateLocations(search);service.validateDateTime(search);service.loadTransport(search);
        when(motis.get(eq("http://captured-engine"),eq("/api/v6/plan"),anyMap())).thenReturn(Map.of("itineraries",List.of(itinerary("BUS",0,false)),"direct",List.of(itinerary("WALK",500,false))));
        var result=service.determine(search);
        assertThat(result.get("publicacao")).isEqualTo(2L);assertThat(result.get("resultado")).isEqualTo("sucesso");
        assertThat(result.get("estado")).isEqualTo("OK");
        @SuppressWarnings("unchecked")var journeys=(List<Map<String,Object>>)result.get("percursos");assertThat(journeys).hasSize(1);
        assertThat(journeys.getFirst()).doesNotContainKeys("preco_total","preco");
        verify(db,times(1)).queryForList(startsWith("SELECT p.id,p.dataset_id"));
        verify(motis,times(1)).get(eq("http://captured-engine"),eq("/api/v6/plan"),argThat(q->"10".equals(q.get("numItineraries"))));
    }
    @Test void invalidDateAndCoordinatesNeverReachTheEngine(){
        var db=mock(JdbcTemplate.class);var motis=mock(MotisClient.class);
        when(db.queryForList(startsWith("SELECT p.id,p.dataset_id"))).thenReturn(List.of(Map.of("id",2,"dataset_id","dataset","instance_url","http://engine")));
        var service=new PlanningService(db,motis);
        var invalid=service.begin(Map.of("origem","95,-8","destino","41,-8"));
        assertThatThrownBy(()->service.validateLocations(invalid)).isInstanceOf(IllegalArgumentException.class);
        var date=service.begin(Map.of("data_viagem","2026-02-31","hora_viagem","25:90"));
        assertThatThrownBy(()->service.validateDateTime(date)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(motis);
    }
    @Test void unknownWalkingDistanceIsNotTreatedAsZeroWhenFiltering(){
        var service=new PlanningService(mock(JdbcTemplate.class),mock(MotisClient.class));
        var unknown=new HashMap<String,Object>();unknown.put("numero_transbordos",0);unknown.put("distancia_pe",null);
        var original=Map.<String,Object>of("id_pesquisa","same-search","percursos",List.of(unknown));
        assertThat((List<?>)service.filter(original,Map.of()).get("percursos")).hasSize(1);
        assertThat((List<?>)service.filter(original,Map.of("max_distancia_pe",100)).get("percursos")).isEmpty();
        assertThat(service.filter(original,Map.of("max_distancia_pe",100)))
            .containsEntry("estado","OK").containsEntry("resultado","sem_percursos_filtrados");
    }
    @Test void removesOnlyTheExactCancelledNativeTripInstance(){
        var db=mock(JdbcTemplate.class);var motis=mock(MotisClient.class);
        when(db.queryForList(startsWith("SELECT p.id,p.dataset_id"))).thenReturn(List.of(Map.of("id",1,"dataset_id","dataset","instance_url","http://engine")));
        when(db.queryForList(startsWith("SELECT f.feed_id AS fonte"),eq("dataset"))).thenReturn(List.of(Map.of("fonte","tub")));
        var service=new PlanningService(db,motis);
        var search=service.begin(Map.of("origem","41.5,-8.4","destino","41.6,-8.5","data_viagem",LocalDate.now(ZoneId.of("Europe/Lisbon")).plusDays(1).toString(),"hora_viagem","08:00"));
        service.validateLocations(search);service.validateDateTime(search);service.loadTransport(search);
        service.attachService(search,Map.of("estado","OK","itens",List.of(Map.of("feed_id","tub","route_id","43","id_viagem","43_337","data_servico","20261215","horario_fixo",true,"efeito","interrupcao_total"))));
        var cancelled=new HashMap<String,Object>(itinerary("BUS",0,false));
        @SuppressWarnings("unchecked")var legs=(List<Map<String,Object>>)cancelled.get("legs");
        var leg=new HashMap<>(legs.getFirst());leg.put("tripId","20261215_09:05_tub_43_337");leg.put("routeId","tub_43");cancelled.put("legs",List.of(leg));
        var other=new HashMap<>(cancelled);var different=new HashMap<>(leg);different.put("tripId","20261216_09:05_tub_43_337");other.put("legs",List.of(different));
        when(motis.get(anyString(),eq("/api/v6/plan"),anyMap())).thenReturn(Map.of("itineraries",List.of(cancelled,other)));
        @SuppressWarnings("unchecked")var result=(List<Map<String,Object>>)service.determine(search).get("percursos");
        assertThat(result).hasSize(1);assertThat(result.getFirst().get("etapas").toString()).contains("20261216_09:05_tub_43_337");
    }
    private Map<String,Object> itinerary(String mode,int distance,boolean cancelled){
        var leg=Map.of("mode",mode,"distance",distance,"cancelled",cancelled,"startTime","2026-12-11T08:00:00Z","endTime","2026-12-11T08:10:00Z","from",Map.of("name","Origin"),"to",Map.of("name","Destination"));
        return Map.of("startTime","2026-12-11T08:00:00Z","endTime","2026-12-11T08:10:00Z","duration",600,"transfers",0,"legs",List.of(leg),"fareTransfers",List.of());
    }
}
