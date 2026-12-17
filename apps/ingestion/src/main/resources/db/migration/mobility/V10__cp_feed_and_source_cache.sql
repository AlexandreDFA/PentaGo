-- Incremento 4 (P7): CP como oitavo feed lógico e verificação de seis em seis horas.
--
-- A CP é uma extensão académica aprovada. Usa o mecanismo DIRECT genérico, tal
-- como a fonte oficial da TUB; não existe pipeline específica. A filtragem
-- territorial do feed nacional pertence ao Incremento 6 (CAOP), reutilizando as
-- experiências do Routing Lab. Nesta fase o feed é adquirido integralmente.
--
-- ETag/Last-Modified permitem pedidos condicionais por fonte quando o servidor os
-- anuncia. A deteção de alterações continua a assentar no SHA-256 do ZIP: uma
-- resposta 304 só evita o download, nunca substitui a verificação de conteúdo.

ALTER TABLE feed_source
  ADD COLUMN etag VARCHAR(300) NULL,
  ADD COLUMN last_modified VARCHAR(100) NULL;

INSERT INTO feed(id,name,schedule_minutes,next_due_at) VALUES
 ('cp','Comboios de Portugal',360,CURRENT_TIMESTAMP(6));

INSERT INTO feed_source(id,feed_id,url,priority,kind) VALUES
 ('cp-direct','cp','https://publico.cp.pt/gtfs/gtfs.zip',0,'DIRECT');

-- RNF07 e decisão de 2026-12-10: verificação programada inicial de 6 em 6 horas.
UPDATE feed SET schedule_minutes=360;
