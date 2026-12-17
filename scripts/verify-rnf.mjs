import {readFileSync,writeFileSync,existsSync,readdirSync} from 'node:fs';
import {join} from 'node:path';
import {createHash} from 'node:crypto';
const args=process.argv.slice(2), option=(key, fallback)=>{const index=args.indexOf(key);return index<0?fallback:args[index+1];};
const directory=option('--directory');if(!directory)throw Error('Missing --directory');
const origin=new URL(option('--base-url','https://127.0.0.1:18080'));
if(!['http:','https:'].includes(origin.protocol)||origin.username||origin.password)throw Error('Invalid origin');
const read=(path,fallback)=>{try{return readFileSync(join(directory,path),'utf8');}catch{return fallback;}};
const json=(path,fallback)=>{try{return JSON.parse(read(path,''));}catch{return fallback;}};
const checks=read('checks.jsonl','').split('\n').filter(Boolean).map(line=>JSON.parse(line));
const catalogue=JSON.parse(readFileSync('tests/rnf/catalog.json','utf8'));
const evidence=[];
const result=catalogue.map(item=>({...item,status:'PENDENTE',conclusion:'A prova indicada ainda não foi reunida nesta execução.',proofs:[]}));
function set(id,status,conclusion,proofs=[]){Object.assign(result[id-1],{status,conclusion,proofs});}
const check=name=>checks.find(c=>c.name===name);
const junit=(existsSync(join(directory,'junit'))?readdirSync(join(directory,'junit')):[]).map(file=>{
 const root=/<testsuite\s[^>]*>/.exec(read('junit/'+file,''))?.[0]??'';
 const attr=key=>new RegExp('\\b'+key+'="([^"]*)"').exec(root)?.[1];
 return {file:'junit/'+file,name:attr('name')??'',tests:Number(attr('tests')),failures:Number(attr('failures')),errors:Number(attr('errors')),skipped:Number(attr('skipped')),seconds:Number(attr('time'))};
});
function verifiedClass(name){
 if(!['PASS','FAIL'].includes(check('java-tests')?.status))return false;
 return junit.some(s=>s.name.endsWith('.'+name)&&s.tests>0&&s.failures===0&&s.errors===0&&s.skipped===0);
}
function proofFor(name){return junit.find(s=>s.name.endsWith('.'+name))?.file??('junit/ (classe '+name+')');}
const tests=(id,names,conclusion,complete=false)=>{
 const failed=junit.filter(s=>names.some(name=>s.name.endsWith('.'+name))&&(s.failures>0||s.errors>0));
 if(failed.length){set(id,'FALHOU','Um teste associado ao requisito falhou nesta execução; consultar os casos e o cenário antes de concluir cumprimento.',['java-tests.log',...failed.map(s=>s.file)]);return;}
 const passed=names.every(verifiedClass);
 if(passed)set(id,complete?'VERIFICADO':'PARCIAL',conclusion,['java-tests.log',...names.map(proofFor)]);
};
tests(5,['TicketingFlowIT','TicketDeliveryTest'],'Geração, envio e reenvios verificados funcionalmente no ambiente isolado; falta a medição do percentil de 15 s.');
tests(6,['TicketingFlowIT'],'Aceitação do pedido verificada na API; o tempo desde pagamento até confirmação não foi medido especificamente.');
tests(10,['MobilityAdmissionTest'],'A admissão recusou imediatamente um pedido acima da capacidade no cenário isolado, em menos de 1 s. Não mede todas as formas de saturação da VM.');
tests(12,['SupplierFailureIT','TicketingFlowIT'],'Falhas de fornecedor/P1 não destruíram os dados válidos nem impediram consultas independentes nos cenários isolados. Falta a avaliação temporal de todas as dependências.');
tests(13,['SupplierFailureIT','ProgrammedRoutesTest'],'Aquisição persistente HTTP503: quatro execuções e falha terminal durável. Esperas configuráveis. RT periódico continua com a sua política de backoff.',true);
tests(15,['SupplierFailureIT','PublicationBatchesIT'],'Publicação anterior preservada em falhas e conflitos nos cenários isolados.',true);
tests(16,['TicketingFlowIT','PendingPaymentIT','TicketDeliveryTest'],'Pagamento/emissão idempotentes, reconciliação e três reenvios dentro de 15 min nos testes isolados.',true);
tests(20,['ServiceInformationTest','StopPredictionsTest'],'Programado, RT e ausência/expiração de previsões distinguidos nos cenários de teste.',true);
tests(21,['NetworkQueriesIT','MotisTripIdTest'],'Identidades de fontes e viagens verificadas sem colisões nos cenários isolados.',true);
tests(22,['EncryptedTransportIT','SpringTlsIT','MotisTlsProxyIT'],'TLS verificado em HTTPS Spring, MySQL, Kafka/Camel, SMTP e proxy/relay Nginx no ambiente isolado. Falta a confirmação dos saltos da instalação e da origem Cloudflare.');
tests(23,['AccountsFavoritesIT','AccountErasureTest','TicketingFlowIT'],'Consentimento e eliminação/anonimização coordenada testados tecnicamente. Não certifica conformidade jurídica integral.');
tests(24,['ConfigurableScopeTest'],'Outro município foi aceite por configuração, com corte CP/CAOP e rejeição de configurações inválidas. Aplica-se a formatos GTFS já suportados.',true);
tests(25,['PublicationBatchesIT'],'Publicação coordenada preserva a versão anterior nos cenários isolados. A migração de TLS requer manutenção; não é uma atualização de dados GTFS.');
tests(26,['SupplierFailureIT'],'Simulação sem pedidos aos operadores, com retries reais e falha auditada; teste HTTP503 isolado também executado.',true);
tests(28,['ConnectionsErrorsTest'],'Falha de BD devolve 503 e não é atribuída ao passageiro. Clareza de todos os ecrãs ainda requer avaliação humana.');
tests(29,['AccountsFavoritesIT'],'Guardar, listar e remover favoritos foi verificado no ambiente isolado. Mínimo de cliques não foi medido.');
tests(30,['PlanningServiceTest'],'Validações de pesquisa verificadas no backend. Completar com as provas frontend desta execução.');
tests(32,['NetworkQueriesIT','StopPredictionsTest'],'Correspondência de calendários, viagens, paragens e previsões verificada nos cenários isolados. Não equivale a certificar todos os dados externos.');
tests(34,['ArchitectureTest'],'Dependências entre as quatro aplicações respeitam a separação modular no teste ArchUnit.',true);
if(check('frontend-tests')?.status==='PASS'){
 if(result[29].status==='PARCIAL')set(30,'VERIFICADO','Validações backend e testes frontend de datas/localização passaram nos cenários executados.',['java-tests.log','frontend-tests.log']);
}
const sql=json('sql-observations.log',null);
if(sql?.ticket_integrity?.invalid_payment_links>0||sql?.ticket_integrity?.duplicates>0)set(16,'FALHOU','Foram encontrados bilhetes inconsistentes ou duplicados.',['sql-observations.log']);
if(sql?.consent?.without_record>0)set(23,'PARCIAL','Existem passageiros sem registo de consentimento; rever a origem dos registos, sem os alterar automaticamente.',['sql-observations.log']);
if(sql?.imports)set(7,'PARCIAL','Histórico individual recolhido. Não há identificação de um ensaio global do conjunto de referência; não somar nem confundir reuso com importação completa.',['sql-observations.log']);
if(sql?.publication_durations?.length){
 const completed=sql.publication_durations.filter(x=>x.state==='PUBLISHED'&&Number.isFinite(x.request_to_completed_seconds));
 if(completed.length)set(18,completed.every(x=>x.request_to_completed_seconds<=86400)?'VERIFICADO':'FALHOU',`Âmbito ajustado: ${completed.length} publicação(ões) concluída(s) medida(s) desde o pedido autorizado. Não prova o prazo original desde a disponibilização na fonte nem exclui operações ainda pendentes.`,['sql-observations.log']);
}
if(sql?.publications_overdue>0)set(18,'FALHOU',`${sql.publications_overdue} pedido(s) de publicação ultrapassaram 24 h sem conclusão. A verificação inclui operações pendentes/falhadas, sem as alterar.`,['sql-observations.log']);
if(check('backup')?.status==='PASS'&&check('backup-restore')?.status==='PASS')set(17,check('backup-export')?.status==='PASS'?'VERIFICADO':'PARCIAL',check('backup-export')?.status==='PASS'?'Cópia desta execução conservada fora da VM por SSH, checksums remotos confirmados e restauro SQL isolado aprovado. Não demonstra o RTO de recuperação total.':'Cópia e restauro SQL isolado aprovados; falta destino externo confirmado.',['backup.log','backup-restore.log',...(check('backup-export')?.status==='PASS'?['backup-export.log']:[])]);
const tlsPassed=check('transport-tls')?.status==='PASS';
if(tlsPassed)set(22,'PARCIAL','Handshakes reais com CA e identidade verificados nos serviços da instalação. Falta cruzar HTTPS público e integração completa.',['transport-tls.log','tls/results.jsonl']);
if(check('transport-tls')?.status==='FAIL')set(22,'FALHOU','Uma ou mais ligações TLS da instalação falharam; consultar os resultados por serviço.',['transport-tls.log','tls/results.jsonl']);
const observations=[];
let dataset;
async function request(name,path,params={},body){
 const url=new URL(path,origin);url.search=new URLSearchParams(params);const start=performance.now();
 let status=0,data,reason,engineMs;
 try{
  const response=await fetch(url,{signal:AbortSignal.timeout(15000),method:body?'POST':'GET',headers:{Accept:'application/json',...(body?{'Content-Type':'application/json'}:{})},body:body?JSON.stringify(body):undefined});
  status=response.status;
  if(status===429)throw Error('Fornecedor de acesso respondeu 429; não repetir o pedido.');
  const engine=/(?:^|,)\s*engine;dur=([0-9.]+)/.exec(response.headers.get('server-timing')??'');if(engine)engineMs=Number(engine[1]);
  if(!response.ok)throw Error(`HTTP ${status}`);
  data=await response.json();if(data.estado==='ERRO')throw Error('Erro de negócio');
  if(data.versao_dados&&dataset&&data.versao_dados!==dataset)throw Error('Publicação mudou durante a verificação');
 }catch(error){reason=error.message;}
 const row={name,status,ms:Math.round((performance.now()-start)*100)/100,engineMs,success:!reason,reason};observations.push(row);return reason?undefined:data;
}
if(!args.includes('--offline')){
 const date=new Date().toLocaleDateString('en-CA',{timeZone:'Europe/Lisbon'});
 const network=await request('catalogue','/api/p2/pesquisar-rede',{data:date,limite:'20'});
 dataset=network?.versao_dados;
 if(network&&!Array.isArray(network.dados?.resultados))observations.at(-1).success=false;
 const scope=await request('municipalities','/api/p2/municipios');
 if(scope&&!Array.isArray(scope.municipios))observations.at(-1).success=false;
 if(scope?.municipios?.length&&verifiedClass('ConfigurableScopeTest'))set(24,'VERIFICADO','Configuração municipal testada e catálogo correspondente disponível na API da instalação. Formatos novos continuam a exigir adaptador.',['java-tests.log','http-observations.json']);
 const notices=await request('service-notices','/api/p5/consultas',{}, {tipo_consulta:'AVISOS',...(dataset?{versao_dados:dataset}:{})});
 if(notices&&(!Array.isArray(notices.itens)||!('cobertura_completa' in notices)))observations.at(-1).success=false;
 const positions=await request('realtime','/api/p5/posicoes');
 if(positions&&!Array.isArray(positions.veiculos))observations.at(-1).success=false;
 const invalid=await request('invalid-past-date','/api/p1/pesquisar',{}, {origem:'41.55,-8.43',destino:'41.56,-8.42',data_viagem:'2000-01-01',hora_viagem:'10:00',max_transbordos:3,max_distancia_pe:1500});
 if(invalid)set(30,'FALHOU','A pesquisa pública aceitou uma data passada nesta verificação.',['http-observations.json']);
 const past=observations.at(-1);past.expectedStatus=400;past.success=past.status===400;
 // A known-invalid input refusal is expected, not a failed functional smoke.
 const line=network?.dados?.resultados?.find(item=>item.tipo==='LINHA');
 if(line&&dataset){
  const pinned={versao_dados:dataset};
  const variants=await request('variants','/api/p2/consultar-variantes',{id_linha:line.id,data:date,vista:'percursos',limite:'20',...pinned});
  const trip=variants?.dados?.variantes?.[0]?.id_viagem;
  if(trip){
   const pattern=await request('pattern','/api/p2/consultar-percurso',{id_linha:line.id,id_viagem:trip,...pinned});
   const stops=pattern?.dados?.paragens;
   if(Array.isArray(stops)&&stops.length>1){
    const first=stops[0],last=stops.at(-1);
    await request('stop','/api/p2/consultar-paragem',{id_paragem:first.id_paragem,...pinned});
    await request('timetable','/api/p2/consultar-horarios-data',{id_linha:line.id,id_variante:trip,id_paragem:first.id_paragem,data:date,limite:'20',...pinned});
    const input={origem:`${first.latitude},${first.longitude}`,destino:`${last.latitude},${last.longitude}`,data_viagem:date,hora_viagem:new Date().toLocaleTimeString('en-GB',{timeZone:'Europe/Lisbon',hour:'2-digit',minute:'2-digit'}),max_transbordos:3,max_distancia_pe:1500};
    const a=await request('planning','/api/p1/pesquisar',{},input);
    const b=await request('planning-repeat','/api/p1/pesquisar',{},input);
    if(a&&b&&a.versao_dados===b.versao_dados&&Array.isArray(a.percursos)&&Array.isArray(b.percursos)){
     const signature=data=>data.percursos.map(p=>({partida:p.hora_partida,chegada:p.hora_chegada,etapas:p.etapas?.map(e=>({modo:e.modo,viagem:e.id_viagem,partida:e.partida,chegada:e.chegada}))}));
     set(33,JSON.stringify(signature(a))===JSON.stringify(signature(b))?'PARCIAL':'PENDENTE','Duas pesquisas comparadas semanticamente; alterações RT podem justificar diferenças. Uma amostra não prova repetibilidade geral.',['http-observations.json']);
    }
   }
  }
 }
 if(notices&&Array.isArray(notices.itens)&&verifiedClass('ServiceInformationTest')&&verifiedClass('StopPredictionsTest')){
  const fresh=notices.expirado===false&&Array.isArray(notices.fontes_cobertas)&&notices.fontes_cobertas.includes('tub')&&Number.isFinite(Date.parse(notices.atualizado_em));
  set(19,fresh?'VERIFICADO':'PARCIAL',fresh?'Âmbito aprovado: avisos/previsões TUB, com validade testada e snapshot atual identificado. Um feed sem entidades não significa ausência de perturbações.':'A consulta responde e a política de validade passou nos testes isolados; não foi observado um snapshot TUB atual nesta execução.',['http-observations.json','java-tests.log']);
 }
 if(origin.protocol==='https:'){
  try{const response=await fetch(origin,{signal:AbortSignal.timeout(15000)});if(!response.ok)throw Error(`HTTP ${response.status}`);
   evidence.push({name:'public-https',success:true,origin:origin.origin});
   if(tlsPassed&&['EncryptedTransportIT','SpringTlsIT','MotisTlsProxyIT'].every(verifiedClass))set(22,'VERIFICADO','HTTPS público e handshakes internos com CA/identidade aprovados; integração isolada recusou CA não confiável e submissão sem TLS. Terminações locais usam apenas loopback.',['http-observations.json','transport-tls.log','tls/results.jsonl','java-tests.log']);
  }catch(error){evidence.push({name:'public-https',success:false,reason:error.message});set(22,'FALHOU','HTTPS público falhou nesta execução.',['http-observations.json']);}
 }
}
const load=json('load.json',null);
if(load){
 const stage=load.stages?.find(s=>s.users===100);
 if(stage&&load.reachedRequestedUsers&&stage.seconds>=180&&stage.errors===0&&stage.cancelled===0){
  const endpoints=stage.endpoints;
  const plan=endpoints?.['journey-planning'];
  if(plan?.requests>0)set(1,plan.p95Ms<=5000&&plan.p99Ms<=10000?'PARCIAL':'FALHOU',`Planeamento HTTP: p95=${plan.p95Ms} ms e p99=${plan.p99Ms} ms, ${plan.requests} respostas. Falta tempo até apresentação no browser.`,['load.json']);
  const queries=['catalogue','variants','pattern','timetable','stop'];
  const valid=queries.every(n=>endpoints[n]?.requests>0&&endpoints[n].errors===0&&endpoints[n].p95Ms<=3000);
  set(3,valid?'VERIFICADO':'FALHOU','Consultas selecionadas, com verificações de negócio e p95 por endpoint. Âmbito HTTP da amostra; não é garantia universal.',['load.json']);
  set(8,valid&&plan?.p95Ms<=5000&&plan?.p99Ms<=10000?'PARCIAL':'FALHOU','Patamar de 100 utilizadores HTTP concluído por 180 s com zero falhas. RNF01 exige ainda apresentação no browser e o ensaio não inclui 100 compras.',['load.json']);
  if(stage.engine?.samples>0)set(2,stage.engine.p95Ms<=3000?'VERIFICADO':'FALHOU',`Chamada ao motor local, incluindo transporte interno/descodificação: p95=${stage.engine.p95Ms} ms, ${stage.engine.samples} amostras. É um limite conservador para o cálculo, sem serviços externos síncronos.`,['load.json']);
 }else set(8,'FALHOU','O ensaio selecionado não completou o patamar de 100 por 180 s sem falhas/cancelamentos.',['load.json']);
}
// Completed UTC calendar month; gaps are never counted as successful observations.
const availability=read('availability.jsonl','').split('\n').filter(Boolean).map(line=>{try{return JSON.parse(line);}catch{return null;}}).filter(Boolean);
if(availability.length){
 const now=new Date(),end=Date.UTC(now.getUTCFullYear(),now.getUTCMonth(),1),start=Date.UTC(now.getUTCFullYear(),now.getUTCMonth()-1,1);
 const slots=new Map();
 for(const sample of availability){
  const at=Date.parse(sample.at);
  if(sample.origin===origin.origin&&at>=start&&at<end){
   const slot=Math.floor((at-start)/60000);
   slots.set(slot,(slots.get(slot)??true)&&sample.success===true);
  }
 }
 const expected=(end-start)/60000,success=[...slots.values()].filter(Boolean).length,coverage=slots.size/expected,ratio=success/expected;
 set(11,coverage>=.99?(ratio>=.99?'VERIFICADO':'FALHOU'):'PARCIAL',
  `Mês UTC anterior: cobertura ${(coverage*100).toFixed(3)}%, disponibilidade observada ${(ratio*100).toFixed(3)}%; lacunas não são sucesso. É amostragem por minuto, não deteção contínua de todas as falhas.`,['availability.jsonl']);
}
const files=['http-observations.json','relatorio-rnf.json','relatorio-rnf.html'];
writeFileSync(join(directory,files[0]),JSON.stringify({origin:origin.origin,dataset,observations,evidence},null,2)+'\n',{mode:0o600});
for(const c of checks.filter(c=>c.status==='FAIL'))evidence.push({name:c.name,status:'FAIL',proof:c.evidence});
const deployments=json('deployments.json',{items:[]});
const deployedImages=deployments.items.flatMap(d=>(d.spec?.template?.spec?.containers??[]).map(c=>({application:d.metadata.name,image:c.image}))).filter(d=>['ingestion','ingestion-workers','mobility-api','account-api','ticketing-api','frontend'].includes(d.application));
const report={schema:1,junit,deployedImages,generatedAt:new Date().toISOString(),revision:read('revision.txt','').trim(),sourceDiffSha256:createHash('sha256').update(read('source.diff','')).digest('hex'),sourceManifestSha256:createHash('sha256').update(read('source-files.sha256','')).digest('hex'),origin:origin.origin,dataset,scope:'Verificações limitadas e provas recolhidas nesta execução. Testes isolados não são ações sobre dados de produção. VERIFICADO aplica-se ao cenário descrito, nunca certificação universal.',checks,requirements:result};
writeFileSync(join(directory,files[1]),JSON.stringify(report,null,2)+'\n',{mode:0o600});
const escape=value=>String(value??'').replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const counts=result.reduce((a,r)=>(a[r.status]=(a[r.status]??0)+1,a),{});
const html=`<!doctype html><html lang="pt-PT"><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>PentaGo · Evidências dos RNF</title><style>body{font:16px/1.6 system-ui,sans-serif;color:#173b47;margin:0;background:#f3f6f7}main{max-width:1250px;margin:auto;padding:32px}h1{color:#006d80;line-height:1.2}p{max-width:95ch}.summary{padding:18px;background:white;border-left:5px solid #006d80;border-radius:8px}table{width:100%;border-collapse:collapse;background:white}td,th{padding:14px;text-align:left;vertical-align:top;border-bottom:1px solid #d5e0e4}th{background:#e2eef1}td:first-child{white-space:nowrap}strong{font-weight:650}.badge{display:inline-block;padding:3px 8px;border-radius:5px;font-size:12px;background:#e8edef;color:#314b55}.VERIFICADO{background:#d9f1e2;color:#125b31}.FALHOU{background:#fde0dc;color:#84271b}.PARCIAL{background:#fff0c7;color:#714f00}small{display:block;color:#52666e}details{margin-top:8px}code{overflow-wrap:anywhere}button{padding:8px 18px;font:inherit;border:1px solid #006d80;border-radius:6px;color:#006d80;background:white;cursor:pointer}@media(max-width:700px){main{padding:14px}td,th{padding:8px;font-size:14px}}@media print{body{background:white}main{padding:0}button{display:none}tr{break-inside:avoid}details{display:block}}</style><main><h1>PentaGo — Evidências dos requisitos não funcionais</h1><p>${escape(new Date(report.generatedAt).toLocaleString('pt-PT',{timeZone:'Europe/Lisbon'}))} · Revisão <code>${escape(report.revision)}</code> · ${escape(report.origin)}</p><div class="summary"><strong>${escape(Object.entries(counts).map(([k,v])=>`${v} ${k.toLowerCase()}`).join(' · '))}</strong><p>${escape(report.scope)}</p><p>O relatório não marca como cumprido um requisito apenas porque há código ou uma resposta HTTP 200. Pendências de medição, operação e avaliação humana são explícitas. As decisões de âmbito dos RNF18/19/24 estão indicadas; os originais académicos mantêm-se intactos.</p></div><p><button onclick="window.print()">Imprimir / guardar em PDF</button> · Dados estruturados em <a href="relatorio-rnf.json">JSON</a> · Integridade em <a href="SHA256SUMS">SHA256SUMS</a></p><table><thead><tr><th>RNF</th><th>Estado</th><th>Critério, resultado e evidências</th></tr></thead><tbody>${result.map(r=>`<tr><td><strong>${r.id}</strong></td><td><span class="badge ${r.status}">${r.status}</span></td><td><strong>${escape(r.name)}</strong><small>${escape(r.criterion)}</small><p>${escape(r.conclusion)}</p><details><summary>Provas e método</summary><p>${escape(r.evidence)}</p>${r.proofs.length?r.proofs.map(p=>`<a href="${escape(encodeURI(p))}">${escape(p)}</a>`).join(' · '):'Sem prova suficiente nesta execução.'}</details></td></tr>`).join('')}</tbody></table><h2>Resultados dos testes isolados</h2><table><thead><tr><th>Classe</th><th>Testes</th><th>Falhas/erros/omitidos</th></tr></thead><tbody>${junit.map(s=>`<tr><td>${escape(s.name)}</td><td>${escape(s.tests)}</td><td>${escape(s.failures)} / ${escape(s.errors)} / ${escape(s.skipped)}</td></tr>`).join('')}</tbody></table><h2>Execução e limites</h2><p>Identificador do dataset: <code>${escape(dataset??sql?.publication?.dataset??'não observado')}</code>. Não foram feitas aprovações, rejeições, importações GTFS ou construções MOTIS pelo verificador. O modo opcional de carga apenas consulta APIs públicas. Os testes de contas/bilhetes/falhas usam contentores isolados e dados sintéticos.</p><p>RNF04/27/31/35 requerem browser ou avaliação humana. RNF11 requer observação mensal. RNF14 requer recuperação cronometrada. RNF09 requer uma carga média definida. Não há percentagem global de conformidade, porque os requisitos têm âmbitos diferentes.</p><h2>Verificações executadas</h2><ul>${checks.map(c=>`<li>${escape(c.name)}: <strong>${escape(c.status)}</strong> — ${escape(c.evidence)}</li>`).join('')}</ul></main></html>`;
writeFileSync(join(directory,files[2]),html,{mode:0o600});
console.log(JSON.stringify({report:join(directory,files[2]),counts,failed:result.filter(r=>r.status==='FALHOU').map(r=>r.id)}));
if(observations.some(o=>!o.success)||result.some(r=>r.status==='FALHOU'))process.exitCode=1;
