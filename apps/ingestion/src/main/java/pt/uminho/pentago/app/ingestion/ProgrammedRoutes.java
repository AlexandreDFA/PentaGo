package pt.uminho.pentago.app.ingestion;

import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import org.apache.camel.*;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.component.kafka.KafkaConstants;
import org.apache.camel.component.kafka.consumer.KafkaManualCommit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import pt.uminho.pentago.ingestion.ProgrammedPipeline;
import pt.uminho.pentago.ingestion.acquisition.GtfsAcquisitionRoute;
import pt.uminho.pentago.ingestion.acquisition.GtfsFetcher;
import pt.uminho.pentago.ingestion.support.IngestionSettings;
import pt.uminho.pentago.ingestion.support.TransientFailures;
import pt.uminho.pentago.ingestion.validation.LocalValidationExecutor;
import pt.uminho.pentago.ingestion.validation.ValidationExecutor;

@org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "pentago.modules.enabled", havingValue = "true")
public class ProgrammedRoutes {
    @Bean IngestionRole ingestionRole(@Value("${pentago.ingestion.role:combined}") String role) {
        return IngestionRole.parse(role);
    }
    @Bean pt.uminho.pentago.ingestion.messaging.PipelineChannels pipelineChannels(org.springframework.core.env.Environment environment) {
        var overrides=new java.util.LinkedHashMap<String,String>();
        for(String logical:pt.uminho.pentago.ingestion.messaging.PipelineChannels.LOGICAL) {
            String value=environment.getProperty("pentago.pipeline.channels."+logical);
            if(value!=null)overrides.put(logical,value);
        }
        return new pt.uminho.pentago.ingestion.messaging.PipelineChannels(overrides);
    }
    static boolean transientFailure(Throwable error) {
        if (TransientFailures.isTransient(error)) return true;
        for (Throwable t = error; t != null && t != t.getCause(); t = t.getCause())
            if (t instanceof org.apache.kafka.common.errors.RetriableException) return true;
        return false;
    }

    static long supplierRetryDelay(int status,int redeliveryCounter,String hint,java.time.Instant now,long base,long maximum) {
        // Camel increments the counter before onExceptionOccurred: 1 is the first retry.
        int prior=Math.max(0,redeliveryCounter-1);
        long interval=Math.min(maximum,base*(1L<<Math.min(4,prior)));
        return RealtimePollPolicy.delay(status,prior+1,hint,now,Math.max(1,(interval+999)/1000))*1000;
    }

    private static void ensureTopics(org.apache.kafka.clients.admin.Admin admin, java.util.List<org.apache.kafka.clients.admin.NewTopic> topics) throws Exception {
        for (var future : admin.createTopics(topics).values().values()) try {
            future.get(30, java.util.concurrent.TimeUnit.SECONDS);
        } catch (java.util.concurrent.ExecutionException error) {
            if (!(error.getCause() instanceof org.apache.kafka.common.errors.TopicExistsException)) throw error;
        }
    }

    @Bean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnExpression("'${pentago.ingestion.role:combined}' != 'worker'")
    org.apache.camel.spring.boot.CamelContextConfiguration topics(@Value("${pentago.integration.kafka.brokers}") String brokers,
            JdbcTemplate db,@Value("${pentago.pipeline.partitions:2}") int partitions,
            @Value("${pentago.pipeline.kafka-retention-seconds:604800}") long kafkaRetention,
            pt.uminho.pentago.ingestion.messaging.PipelineChannels channels) {
        return new org.apache.camel.spring.boot.CamelContextConfiguration() {
            public void beforeApplicationStart(org.apache.camel.CamelContext context) {
            try (var admin = org.apache.kafka.clients.admin.Admin.create(pt.uminho.pentago.contracts.TransportSecurity.kafkaProperties(brokers))) {
                var existing = admin.listTopics().names().get(30, java.util.concurrent.TimeUnit.SECONDS);
                var names = channels.names().values();
                var topics = names.stream().filter(n -> !existing.contains(n))
                    .map(n -> new org.apache.kafka.clients.admin.NewTopic(n, partitions, (short) 1)).toList();
                if (!topics.isEmpty()) ensureTopics(admin, topics);
                var descriptions=admin.describeTopics(names).allTopicNames().get(30,java.util.concurrent.TimeUnit.SECONDS);
                var increases=new java.util.HashMap<String,org.apache.kafka.clients.admin.NewPartitions>();
                descriptions.forEach((name,description)->{if(description.partitions().size()<partitions)increases.put(name,org.apache.kafka.clients.admin.NewPartitions.increaseTo(partitions));});
                if(!increases.isEmpty()) {
                    // Changing key partitioning is safe only when no import is in flight.
                    if(db.queryForObject("SELECT COUNT(*) FROM feed WHERE active_operation IS NOT NULL",Long.class)>0)
                        throw new IllegalStateException("Drenar importações antes de aumentar as partições Kafka");
                    admin.createPartitions(increases).all().get(30,java.util.concurrent.TimeUnit.SECONDS);
                }
                var retentionChanges=new java.util.HashMap<org.apache.kafka.common.config.ConfigResource,java.util.Collection<org.apache.kafka.clients.admin.AlterConfigOp>>();
                for(String name:names)retentionChanges.put(new org.apache.kafka.common.config.ConfigResource(org.apache.kafka.common.config.ConfigResource.Type.TOPIC,name),java.util.List.of(
                    new org.apache.kafka.clients.admin.AlterConfigOp(new org.apache.kafka.clients.admin.ConfigEntry("retention.ms",Long.toString(Math.multiplyExact(kafkaRetention,1000))),org.apache.kafka.clients.admin.AlterConfigOp.OpType.SET),
                    new org.apache.kafka.clients.admin.AlterConfigOp(new org.apache.kafka.clients.admin.ConfigEntry("segment.ms","3600000"),org.apache.kafka.clients.admin.AlterConfigOp.OpType.SET)));
                admin.incrementalAlterConfigs(retentionChanges).all().get(30,java.util.concurrent.TimeUnit.SECONDS);
                for (String type : java.util.List.of("trip_updates", "vehicle_positions")) {
                    String name = "pentago.dinamicos." + type;
                    if (!existing.contains(name)) ensureTopics(admin, java.util.List.of(
                        new org.apache.kafka.clients.admin.NewTopic(name, 1, (short) 1).configs(Map.of("cleanup.policy", "compact"))));
                }
            } catch(Exception error){throw new IllegalStateException("Não foi possível preparar os canais Kafka",error);}
            }
            public void afterApplicationStart(org.apache.camel.CamelContext context) {}
        };
    }

    @Bean GtfsAcquisitionRoute acquisitionRoute() { return new GtfsAcquisitionRoute(); }

    @Bean pt.uminho.pentago.ingestion.messaging.TransportRetention transportRetention(JdbcTemplate db,
            @Value("${pentago.artifacts:/artifacts}") String root,
            @Value("${pentago.pipeline.abandoned-retention-seconds:86400}") long abandoned,
            @Value("${pentago.pipeline.inbox-retention-seconds:777600}") long inbox,
            @Value("${pentago.pipeline.outbox-retention-minutes:60}") long outbox,
            @Value("${pentago.pipeline.kafka-retention-seconds:604800}") long kafka) {
        return new pt.uminho.pentago.ingestion.messaging.TransportRetention(db,Path.of(root),abandoned,inbox,Math.multiplyExact(outbox,60),kafka);
    }

    @Bean KafkaOffsetGuard kafkaOffsetGuard() { return new KafkaOffsetGuard(); }

    @Bean pt.uminho.pentago.ingestion.publication.PublicationBatches publicationBatches(JdbcTemplate db,PlatformTransactionManager manager) {
        return new pt.uminho.pentago.ingestion.publication.PublicationBatches(db,new TransactionTemplate(manager));
    }

    @Bean ValidationExecutor validationExecutor(JdbcTemplate db, KubernetesRuntime runtime,
            @Value("${pentago.validation.executor:local}") String mode,
            @Value("${pentago.validation.image:pentago/ingestion:build-required}") String image,
            @Value("${pentago.validation.max-concurrent:1}") int maxConcurrent,
            @Value("${pentago.validation.timeout-seconds:900}") long timeoutSeconds,
            @Value("${pentago.artifacts:/artifacts}") String artifacts) {
        Path root = Path.of(artifacts).resolve("validation");
        if ("kubernetes".equalsIgnoreCase(mode))
            return new KubernetesValidationExecutor(db, runtime, root, image, maxConcurrent, timeoutSeconds);
        return new LocalValidationExecutor(root);
    }

    @Bean ProgrammedPipeline programmedPipeline(JdbcTemplate db, PlatformTransactionManager manager, ProducerTemplate producer,
            ValidationExecutor validationExecutor,
            @Value("${pentago.artifacts:/artifacts}") String artifacts,
            @Value("${pentago.pipeline.background:1}") int background,
            @Value("${pentago.pipeline.downloads:2}") int downloads,
            @Value("${pentago.pipeline.change-page-size:20000}") int changePageSize,
            @Value("${pentago.geography.enabled:true}") boolean geographyEnabled,
            @Value("${pentago.osm.path:${pentago.artifacts:/artifacts}/osm/minho.osm.pbf}") String osmPath,
            @Value("${pentago.osm.automatic:false}") boolean automaticOsm,
            @Value("${pentago.pipeline.artifact-block-bytes:131072}") int blockBytes,
            pt.uminho.pentago.ingestion.messaging.PipelineChannels channels) {
        return new ProgrammedPipeline(db, new TransactionTemplate(manager), producer, Path.of(artifacts), background,
            validationExecutor, new GtfsFetcher(producer), new IngestionSettings(changePageSize,geographyEnabled,Path.of(osmPath),automaticOsm,downloads),channels,blockBytes);
    }

    @Bean RouteBuilder programmedRouteBuilder(ProgrammedPipeline pipeline, JdbcTemplate db, ProducerTemplate producer, IngestionRole role,
            KafkaOffsetGuard guard, @Value("${pentago.integration.kafka.brokers}") String brokers,
            @Value("${pentago.kafka.recovery-interval:5000}") long recoveryInterval,
            @Value("${pentago.pipeline.outbox-batch-size:1000}") int outboxBatchSize,
            @Value("${pentago.pipeline.outbox-max-batches:20}") int outboxMaxBatches,
            @Value("${pentago.pipeline.max-active-feeds:1}") int maxActiveFeeds,
            @Value("${pentago.pipeline.consumers:2}") int consumers,
            @Value("${pentago.schedule.enabled:true}") boolean scheduleEnabled,
            @Value("${pentago.pipeline.retry-delay-ms:5000}") long retryDelay,
            @Value("${pentago.pipeline.retry-max-delay-ms:60000}") long retryMaxDelay,
            @Value("${pentago.pipeline.outbox-period-ms:250}") long outboxPeriod,
            @Value("${pentago.pipeline.schedule-period-ms:60000}") long schedulePeriod,
            @Value("${pentago.pipeline.max-poll-records:250}") int maxPollRecords,
            @Value("${pentago.pipeline.poll-timeout-ms:250}") int pollTimeout,
            @Value("${pentago.pipeline.max-poll-interval-ms:1800000}") int maxPollInterval,
            pt.uminho.pentago.ingestion.messaging.PipelineChannels channels,
            pt.uminho.pentago.ingestion.messaging.TransportRetention retention) {
        return new RouteBuilder() {
            public void configure() {
                var log = org.slf4j.LoggerFactory.getLogger(ProgrammedRoutes.class);
                onException(Exception.class).maximumRedeliveries(3).redeliveryDelay(retryDelay)
                    .useExponentialBackOff().backOffMultiplier(2).maximumRedeliveryDelay(retryMaxDelay)
                    .onExceptionOccurred(e -> {
                        e.getIn().removeHeader(Exchange.REDELIVERY_DELAY);
                        for(Throwable cause=e.getProperty(Exchange.EXCEPTION_CAUGHT,Throwable.class);cause!=null;cause=cause.getCause()) {
                            if(cause instanceof org.apache.camel.http.base.HttpOperationFailedException http) {
                                String hint=http.getResponseHeaders()==null?null:http.getResponseHeaders().entrySet().stream()
                                    .filter(h->h.getKey().equalsIgnoreCase("Retry-After")).map(Map.Entry::getValue).findFirst().orElse(null);
                                int attempt=e.getIn().getHeader(Exchange.REDELIVERY_COUNTER,1,Integer.class);
                                long delay=supplierRetryDelay(http.getStatusCode(),attempt,hint,java.time.Instant.now(),retryDelay,retryMaxDelay);
                                e.getIn().setHeader(Exchange.REDELIVERY_DELAY,delay);
                                e.setProperty("retryNotBefore",java.time.Instant.now().plusMillis(delay));
                                break;
                            }
                        }
                    }).handled(true)
                    .process(e -> {
                        if (!e.getFromRouteId().startsWith("p7-consume-")) throw e.getProperty(Exchange.EXCEPTION_CAUGHT, Exception.class);
                        Exception cause = e.getProperty(Exchange.EXCEPTION_CAUGHT, Exception.class);
                        String routeId = e.getFromRouteId(), stage = routeId.substring("p7-consume-".length());
                        boolean supplierExhausted = "receber-map".equals(stage)
                            && pt.uminho.pentago.ingestion.acquisition.SupplierFailures.unavailable(cause);
                        boolean transientFailure = !supplierExhausted && transientFailure(cause);
                        try {
                            if (transientFailure) {
                                // Record a barrier at the first failed offset. Later
                                // records must never advance the committed position.
                                String topic = e.getIn().getHeader(KafkaConstants.TOPIC, String.class);
                                Integer partition = e.getIn().getHeader(KafkaConstants.PARTITION, Integer.class);
                                Long offset = e.getIn().getHeader(KafkaConstants.OFFSET, Long.class);
                                guard.suspend(routeId, topic == null ? "" : topic,
                                    partition == null ? -1 : partition,
                                    offset == null ? Long.MAX_VALUE : offset, stage,
                                    e.getProperty("retryNotBefore",java.time.Instant.now(),java.time.Instant.class));
                            } else {
                                String original=e.getIn().getBody(String.class);
                                java.util.Map<String,Object> body;
                                try { body=pipeline.parse(original); }
                                catch(RuntimeException invalid) { body=java.util.Map.of(); }
                                if(body.get("id_lote")==null) pipeline.rejectMalformed(original,cause,e.getIn().getHeader(KafkaConstants.TOPIC,String.class),stage);
                                else pipeline.fail(Objects.toString(body.get("id_lote"),""), cause,Objects.toString(body.get("id_mensagem"),""),
                                    e.getIn().getHeader(KafkaConstants.TOPIC,String.class),stage,original);
                                var c = e.getIn().getHeader(KafkaConstants.MANUAL_COMMIT, KafkaManualCommit.class);
                                if (c != null) c.commit();
                            }
                        } catch (Exception nested) {
                            String topic=e.getIn().getHeader(KafkaConstants.TOPIC,String.class);
                            Integer partition=e.getIn().getHeader(KafkaConstants.PARTITION,Integer.class);
                            Long offset=e.getIn().getHeader(KafkaConstants.OFFSET,Long.class);
                            guard.suspend(routeId,Objects.toString(topic,""),partition==null?-1:partition,offset==null?Long.MAX_VALUE:offset,stage);
                            log.warn("P7 error handler fallback (DB indisponível?): {}", ProgrammedPipeline.brief(nested));
                        }
                        log.warn("P7 {}: {}", transientFailure ? "falha transitória; offset retido"
                            : supplierExhausted ? "tentativas ao fornecedor esgotadas" : "falha permanente",
                            ProgrammedPipeline.brief(cause));
                    });
                if (role.coordinates()) {
                var outboxBusy = new java.util.concurrent.atomic.AtomicBoolean(false);
                from("timer:p7-outbox?period="+outboxPeriod+"&delay=3000").routeId("p7-outbox")
                    .process(e -> {
                        if (!outboxBusy.compareAndSet(false, true)) return;
                        try {
                            for (int batch = 0; batch < outboxMaxBatches; batch++) {
                                var rows = db.queryForList(
                                    "SELECT id,topic,message_key,payload FROM pipeline_outbox WHERE sent=FALSE "
                                        + "ORDER BY sequence_id LIMIT " + outboxBatchSize);
                                if (rows.isEmpty()) break;
                                var byTopic = new java.util.LinkedHashMap<String, java.util.List<org.apache.camel.Message>>();
                                for (var row : rows) {
                                    var message = new org.apache.camel.support.DefaultMessage(producer.getCamelContext());
                                    message.setBody(row.get("payload").toString());
                                    message.setHeader(KafkaConstants.KEY, row.get("message_key"));
                                    byTopic.computeIfAbsent(row.get("topic").toString(), k -> new java.util.ArrayList<>()).add(message);
                                }
                                for (var entry : byTopic.entrySet())
                                    producer.sendBody("kafka:" + entry.getKey() + "?brokers=" + brokers + "&requestRequiredAcks=all&batchWithIndividualHeaders=true", entry.getValue());
                                db.update("UPDATE pipeline_outbox SET sent=TRUE WHERE id IN (" + String.join(",", java.util.Collections.nCopies(rows.size(), "?")) + ")",
                                    rows.stream().map(r -> r.get("id")).toArray());
                                if (rows.size() < outboxBatchSize) break;
                            }
                        } finally { outboxBusy.set(false); }
                    });
                from("timer:p7-transport-retention?period=60000&delay=60000").routeId("p7-transport-retention")
                    .process(e -> {
                        try {
                            for(String expired:db.queryForList("SELECT id FROM import_operation WHERE state IN ('REQUESTED','RECEIVED','VALIDATING') AND deadline<TIMESTAMPADD(DAY,-1,CURRENT_TIMESTAMP(6)) LIMIT 100",String.class))
                                pipeline.fail(expired,new IllegalStateException("LOTE_EXPIRADO"));
                            retention.clean();
                        } catch(Exception cleanup) { log.warn("P7 limpeza de transporte adiada: {}",ProgrammedPipeline.brief(cleanup)); }
                    });
                }
                if (role.processes()) {
                for (var entry : Map.of("pedidos", "receber-map", "recebidos", "comparar-dados", "diferencas", "verificar-dados",
                        "verificados", "classificar-validacao", "aptos", "preparar-propostas").entrySet()) {
                    String stage = entry.getValue();
                    String routeId = "p7-consume-" + stage;
                    from("kafka:" + channels.topic(entry.getKey()) + "?brokers=" + brokers + "&groupId=pentago-p7-" + stage
                        + "-v4&autoOffsetReset=earliest&autoCommitEnable=false&allowManualCommit=true&maxPollIntervalMs="+maxPollInterval
                        + "&consumersCount="+consumers
                        + "&maxPollRecords="+maxPollRecords+"&pollTimeoutMs="+pollTimeout)
                        .routeId(routeId).process(e -> {
                            // While a barrier exists nothing is processed or committed;
                            // the recovery timer restarts the route from the committed offset.
                            if (guard.suspended(routeId)) return;
                            log.info("P7 receive stage={} topic={} partition={} offset={}",stage,
                                e.getIn().getHeader(KafkaConstants.TOPIC),e.getIn().getHeader(KafkaConstants.PARTITION),e.getIn().getHeader(KafkaConstants.OFFSET));
                            pipeline.consume(stage, e.getIn().getBody(String.class));
                            e.getIn().getHeader(KafkaConstants.MANUAL_COMMIT, KafkaManualCommit.class).commit();
                            retention.acknowledged(stage,pt.uminho.pentago.ingestion.messaging.PipelineMessage.from(pipeline.parse(e.getIn().getBody(String.class))));
                        });
                }
                // F2's second input learns certificates by message. It has its
                // own group and never reads the verification repository.
                from("kafka:"+channels.topic("verificados")+"?brokers="+brokers
                    +"&groupId=pentago-p7-preparation-cache-v4&autoOffsetReset=earliest&autoCommitEnable=false&allowManualCommit=true&maxPollRecords=1")
                    .routeId("p7-consume-recordar-validacao").process(e -> {
                        if(guard.suspended("p7-consume-recordar-validacao"))return;
                        pipeline.consume("recordar-validacao",e.getIn().getBody(String.class));
                        e.getIn().getHeader(KafkaConstants.MANUAL_COMMIT,KafkaManualCommit.class).commit();
                    });
                from("kafka:"+channels.topic("rejeitados")+"?brokers="+brokers
                    +"&groupId=pentago-p7-operation-errors-v4&autoOffsetReset=earliest&autoCommitEnable=false&allowManualCommit=true&maxPollRecords=1")
                    .routeId("p7-consume-registar-rejeicao").process(e -> {
                        if(guard.suspended("p7-consume-registar-rejeicao"))return;
                        pipeline.consume("registar-rejeicao",e.getIn().getBody(String.class));
                        e.getIn().getHeader(KafkaConstants.MANUAL_COMMIT,KafkaManualCommit.class).commit();
                    });
                // Replays the failed batch only after the dependency is available.
                from("timer:p7-recovery?period=" + recoveryInterval + "&delay=1000").routeId("p7-recovery")
                    .process(e -> {
                        if (guard.barriers().isEmpty()) return;
                        try {
                            db.queryForObject("SELECT 1", Integer.class);
                        } catch (Exception unavailable) {
                            log.warn("P7 recuperação adiada: {}", ProgrammedPipeline.brief(unavailable));
                            return;
                        }
                        var controller = getContext().getRouteController();
                        for (var barrier : guard.barriers().values()) {
                            if(barrier.retryAt().isAfter(java.time.Instant.now()))continue;
                            String routeId = barrier.routeId();
                            try {
                                if (controller.getRouteStatus(routeId).isStarted())
                                    controller.stopRoute(routeId, 10, java.util.concurrent.TimeUnit.SECONDS);
                                guard.clear(routeId);
                                controller.startRoute(routeId);
                                log.info("P7 offset recuperado: {} {}:{}@{}", routeId, barrier.topic(), barrier.partition(), barrier.offset());
                            } catch (Exception failure) {
                                log.warn("P7 recuperação falhou em {}: {}", routeId, ProgrammedPipeline.brief(failure));
                            }
                        }
                    });
                }
                if (role.coordinates() && scheduleEnabled)
                    // Admission is separate from stage limits; pending decisions hold no worker.
                    from("timer:p7-schedule?period="+schedulePeriod+"&delay="+schedulePeriod).routeId("p7-schedule")
                        .process(e -> {
                            long active=db.queryForObject("SELECT COUNT(*) FROM feed WHERE active_operation IS NOT NULL", Long.class);
                            if (active >= maxActiveFeeds) return;
                            var due = db.queryForList("SELECT id FROM feed WHERE enabled=TRUE "
                                + "AND (next_due_at IS NULL OR next_due_at<=CURRENT_TIMESTAMP(6)) "
                                + "AND NOT EXISTS(SELECT 1 FROM import_operation o WHERE o.feed_id=feed.id "
                                + "AND o.state IN ('PENDING','APPROVED','CONSOLIDATING','BUILDING','CANDIDATE','BUILD_FAILED')) "
                                + "ORDER BY next_due_at, id LIMIT "+(maxActiveFeeds-active), String.class);
                            for(String feed:due)pipeline.request(feed,"Agendado");
                        });
            }
        };
    }
}
