/**
 * P7 functional ingestion. Each subpackage owns one filter responsibility:
 * acquisition (F1), comparison (F2), validation and classification (F3/F4),
 * proposals (F5), corrections, canonical staging and projection. Kafka and HTTP
 * are coordinated by Camel in the executable application; this module holds no
 * transport configuration.
 */
package pt.uminho.pentago.ingestion;
