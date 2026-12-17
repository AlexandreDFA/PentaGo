package pt.uminho.pentago.ingestion.preparation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.locationtech.jts.geom.*;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** CAOP GeoJSON in CRS84 (longitude/latitude), with polygon holes preserved. */
public final class MunicipalBoundaries {
    private final Map<String,Geometry> regions;
    private static final GeometryFactory GEOMETRY = new GeometryFactory(new PrecisionModel(),4326);
    public MunicipalBoundaries(Map<String,String> documents) {
        this(documents,pt.uminho.pentago.contracts.MunicipalityScope.configured().keySet());
    }
    public MunicipalBoundaries(Map<String,String> documents, java.util.Set<String> expectedCodes) {
        var parsed = new LinkedHashMap<String,Geometry>();
        var json = new ObjectMapper();
        documents.forEach((expected,document) -> {
            var root=json.readValue(document,new TypeReference<Map<String,Object>>(){});
            @SuppressWarnings("unchecked") var features=(List<Map<String,Object>>) root.get("features");
            if(features==null || features.size()!=1)throw new IllegalArgumentException("CAOP: esperado um município por documento");
            var feature=features.getFirst();
            @SuppressWarnings("unchecked") var properties=(Map<String,Object>)feature.get("properties");
            String code=String.format("%04d",Integer.parseInt(properties.get("dtmn").toString()));
            if(!expected.equals(code))throw new IllegalArgumentException("CAOP: município diferente do pedido");
            @SuppressWarnings("unchecked") var shape=(Map<String,Object>)feature.get("geometry");
            Geometry geometry=parse(shape);
            if(!geometry.isValid() || geometry.isEmpty())throw new IllegalArgumentException("CAOP: geometria inválida");
            parsed.put(code,geometry);
        });
        if(!parsed.keySet().equals(expectedCodes))throw new IllegalArgumentException("CAOP: municípios incompletos");
        regions=Map.copyOf(parsed);
    }
    public Envelope envelope() {
        var envelope=new Envelope();regions.values().forEach(g->envelope.expandToInclude(g.getEnvelopeInternal()));return envelope;
    }
    public String municipality(double latitude,double longitude) {
        if(!Double.isFinite(latitude) || !Double.isFinite(longitude) || Math.abs(latitude)>90 || Math.abs(longitude)>180)
            throw new IllegalArgumentException("Coordenadas inválidas");
        var point=GEOMETRY.createPoint(new Coordinate(longitude,latitude));
        String match=null;
        for(var region:regions.entrySet())if(region.getValue().covers(point)) {
            if(match!=null)throw new IllegalArgumentException("Paragem na fronteira de dois municípios; associação requer revisão");
            match=region.getKey();
        }
        return match;
    }
    @SuppressWarnings("unchecked") private static Geometry parse(Map<String,Object> geometry) {
        var coordinates=(List<Object>)geometry.get("coordinates");
        return switch(geometry.get("type").toString()) {
            case "Polygon" -> polygon(coordinates);
            case "MultiPolygon" -> GEOMETRY.createMultiPolygon(coordinates.stream().map(p->polygon((List<Object>)p)).toArray(Polygon[]::new));
            default -> throw new IllegalArgumentException("CAOP: esperado Polygon ou MultiPolygon");
        };
    }
    @SuppressWarnings("unchecked") private static Polygon polygon(List<Object> rings) {
        var parsed=new ArrayList<LinearRing>();
        for(Object ring:rings) {
            var coordinates=((List<List<Number>>)ring).stream().map(p->new Coordinate(p.get(0).doubleValue(),p.get(1).doubleValue())).toArray(Coordinate[]::new);
            for(var c:coordinates)if(!Double.isFinite(c.x)||!Double.isFinite(c.y)||Math.abs(c.x)>180||Math.abs(c.y)>90)
                throw new IllegalArgumentException("CAOP: coordenadas fora de CRS84");
            parsed.add(GEOMETRY.createLinearRing(coordinates));
        }
        return GEOMETRY.createPolygon(parsed.getFirst(),parsed.subList(1,parsed.size()).toArray(LinearRing[]::new));
    }
}
