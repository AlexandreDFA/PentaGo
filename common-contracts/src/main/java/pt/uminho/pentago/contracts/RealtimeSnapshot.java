package pt.uminho.pentago.contracts;
/** Full source/type snapshot, protobuf as base64 in JSON. No user or account data. */
public record RealtimeSnapshot(int versao_esquema,String fonte,String tipo,long timestamp,String checksum,byte[] protobuf) {}
