-- Incremento 4 (P7): catálogo MAP/CKAN, revisão da fonte e agendamento.
-- A TUB mantém a fonte direta como prioridade 0; o recurso MAP é alternativa do
-- mesmo feed lógico, nunca uma duplicação. Os restantes operadores usam CKAN.

ALTER TABLE feed_source
  ADD COLUMN kind VARCHAR(16) NOT NULL DEFAULT 'DIRECT',
  ADD COLUMN package_id VARCHAR(200) NULL,
  ADD COLUMN resource_id VARCHAR(200) NULL,
  ADD COLUMN resource_name VARCHAR(300) NULL;

ALTER TABLE feed_version
  ADD COLUMN source_revision VARCHAR(200) NULL,
  ADD COLUMN source_url VARCHAR(1000) NULL;

ALTER TABLE feed
  ADD COLUMN schedule_minutes INT NOT NULL DEFAULT 1440,
  ADD COLUMN next_due_at TIMESTAMP(6) NULL;

-- A primeira execução após a migração trata os feeds como devidos. As execuções
-- seguintes só voltam a ocorrer depois do intervalo configurado, mesmo após reinício.
UPDATE feed SET next_due_at=CURRENT_TIMESTAMP(6) WHERE next_due_at IS NULL;

INSERT INTO feed(id,name,schedule_minutes,next_due_at) VALUES
 ('ave','CIM Ave',1440,CURRENT_TIMESTAMP(6)),
 ('bcl','Rede de Transporte de Barcelos',1440,CURRENT_TIMESTAMP(6)),
 ('cav-l1','CIM Cávado L1',1440,CURRENT_TIMESTAMP(6)),
 ('cav-l2','CIM Cávado L2',1440,CURRENT_TIMESTAMP(6)),
 ('fml','Rede de Transporte de Vila Nova de Famalicão',1440,CURRENT_TIMESTAMP(6)),
 ('gmr','Rede de Transporte de Guimarães (Guimabus)',1440,CURRENT_TIMESTAMP(6));

INSERT INTO feed_source(id,feed_id,url,priority,kind,package_id,resource_id,resource_name) VALUES
 ('tub-map','tub','https://minhoaccesspoint.eu/api/3/action/package_show',1,'CKAN',
  'operador-de-sptp-de-braga','bab18d53-d114-40aa-a390-01f576b7a065','GTFS Rede 2026'),
 ('ave-map','ave','https://minhoaccesspoint.eu/api/3/action/package_show',10,'CKAN',
  'transporte-publico-cim-ave','6c0214b5-cd48-40dd-b62e-47fcacce2af9','GTFS da CIM Ave 2026'),
 ('bcl-map','bcl','https://minhoaccesspoint.eu/api/3/action/package_show',10,'CKAN',
  'paragem-de-passageiros-de-barcelos','6221b66c-f160-45be-810d-0fb16aa7ab6f','GTFS Rede de Transportes 2026'),
 ('cav-l1-map','cav-l1','https://minhoaccesspoint.eu/api/3/action/package_show',10,'CKAN',
  'rede-de-transporte-publico-cim-cavado','b42515d8-f6c6-44dd-bba4-1756d675340a','GTFS da CIM Cávado 2026 L1'),
 ('cav-l2-map','cav-l2','https://minhoaccesspoint.eu/api/3/action/package_show',10,'CKAN',
  'rede-de-transporte-publico-cim-cavado','655b4bec-3a0b-45ee-9805-89c0d9cacaab','GTFS da CIM Cávado 2026 L2'),
 ('fml-map','fml','https://minhoaccesspoint.eu/api/3/action/package_show',10,'CKAN',
  'veiculo-de-transporte-de-passageiros-de-vila-nova-de-famalicao','f4c4f4c2-0397-41dc-98d3-6afd52bae32e','GTFS_Famalicao_2026'),
 ('gmr-map','gmr','https://minhoaccesspoint.eu/api/3/action/package_show',10,'CKAN',
  'operador-de-sptp-de-guimaraes','8ccbc875-55ac-4adb-85e2-88294cd7e39e','GTFS do Município de Guimarães 2026');
