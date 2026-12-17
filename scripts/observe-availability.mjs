// One bounded sample, suitable for a user-owned cron job. Never sends supplier/admin requests.
import {appendFileSync,mkdirSync} from 'node:fs';
import {dirname} from 'node:path';
const args=process.argv.slice(2),get=(key,fallback)=>{const i=args.indexOf(key);return i<0?fallback:args[i+1];};
const origin=new URL(get('--base-url','https://127.0.0.1:18080'));
if(!['http:','https:'].includes(origin.protocol)||origin.username||origin.password)throw Error('Invalid origin');
const file=get('--output','.local/rnf/availability.jsonl');
const date=new Date().toLocaleDateString('en-CA',{timeZone:'Europe/Lisbon'});
const time=new Date().toLocaleTimeString('en-GB',{timeZone:'Europe/Lisbon',hour:'2-digit',minute:'2-digit'});
const row={at:new Date().toISOString(),origin:origin.origin,periodSeconds:60,success:false};
try{
 const network=await fetch(new URL('/api/p2/pesquisar-rede?limite=1&data='+date,origin),{signal:AbortSignal.timeout(10000)});
 const data=await network.json();if(!network.ok||!data.versao_dados||!Array.isArray(data.dados?.resultados))throw Error('Network unavailable');
 const plan=await fetch(new URL('/api/p1/pesquisar',origin),{signal:AbortSignal.timeout(15000),method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({origem:'41.5503,-8.4201',destino:'41.5580,-8.4250',data_viagem:date,hora_viagem:time,max_transbordos:3,max_distancia_pe:1500})});
 const journey=await plan.json();if(!plan.ok||!Array.isArray(journey.percursos))throw Error('Planning unavailable');row.success=true;
}catch(error){row.reason=error.message;}
mkdirSync(dirname(file),{recursive:true,mode:0o700});appendFileSync(file,JSON.stringify(row)+'\n',{mode:0o600});
console.log(JSON.stringify(row));if(!row.success)process.exitCode=1;
