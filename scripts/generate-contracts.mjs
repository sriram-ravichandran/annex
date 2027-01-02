import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
const write = (file, value) => { fs.mkdirSync(path.dirname(file),{recursive:true}); fs.writeFileSync(file,JSON.stringify(value,null,2)+'\n'); };
const rust = fs.readFileSync('protocol/core/src/health.rs','utf8');
const units = Object.fromEntries([...rust.matchAll(/\("([a-z0-9_]+)", "([^"]+)"\)/g)].map(m=>[m[1],m[2]]));
if (Object.keys(units).length < 50) throw Error('Metric registry not found');
const identifier = {type:'string',minLength:1,maxLength:128,pattern:'^[^\\u0000-\\u001f\\u007f]+$'};
const schema = {
  $schema:'http://json-schema.org/draft-07/schema#', $id:'https://annex.local/protocol/measurement.schema.json',title:'Annex measurement v1',type:'object',additionalProperties:false,
  required:['schemaVersion','recordId','revision','sourceDeviceId','sourceProvider','metric','startUtc','endUtc','unit','quality','origin','timezoneId','sourceBootId','sourceMonotonicNanos'],
  properties:{schemaVersion:{const:1},recordId:identifier,revision:{type:'integer',minimum:1,maximum:2147483647},sourceDeviceId:identifier,sourceProvider:{enum:['wear_health_services','samsung_sensor','manual','android_history','annex_derived']},metric:{enum:Object.keys(units)},startUtc:{type:'string',format:'date-time',pattern:'Z$'},endUtc:{type:'string',format:'date-time',pattern:'Z$'},value:{type:['number','null']},unit:{enum:[...new Set(Object.values(units))]},quality:{enum:['valid','uncertain','estimated','invalid_contact','unavailable']},origin:{enum:['measured','entered','imported','derived']},timezoneId:identifier,sourceBootId:identifier,sourceMonotonicNanos:{type:'string',pattern:'^[0-9]{1,20}$'},workoutId:{type:['string','null'],minLength:1,maxLength:128},algorithmVersion:{type:['string','null'],maxLength:64},timestampUncertaintyMs:{type:'integer',minimum:0,maximum:4294967295},deleted:{type:'boolean'},details:{type:['object','null']}},
  allOf:Object.entries(units).map(([metric,unit])=>({if:{properties:{metric:{const:metric}},required:['metric']},then:{properties:{unit:{const:unit}}}}))
};
schema.allOf.push({if:{properties:{origin:{const:'derived'}},required:['origin']},then:{required:['algorithmVersion'],properties:{algorithmVersion:{type:'string',minLength:1,maxLength:64}}}});
schema.required=schema.required.filter(key=>key!=='sourceMonotonicNanos');
schema.properties.sourceMonotonicNanos={type:['string','null'],pattern:'^[0-9]{1,20}$'};
schema.allOf.push({if:{not:{required:['deleted'],properties:{deleted:{const:true}}}},then:{properties:{quality:{enum:['valid','uncertain','estimated']}},if:{properties:{unit:{const:'structured'}}},then:{required:['details'],properties:{details:{type:'object'},value:{type:'null'}}},else:{required:['value'],properties:{value:{type:'number'}}}}});
for(const [provider,origin] of [['manual','entered'],['android_history','imported']]) schema.allOf.push({if:{properties:{sourceProvider:{const:provider}}},then:{properties:{origin:{const:origin}}}});
schema.allOf.push({if:{properties:{metric:{const:'route'},deleted:{const:false}},required:['metric']},then:{required:['workoutId','details'],properties:{workoutId:{type:'string',minLength:1},details:{type:'object',required:['points'],properties:{points:{type:'array',minItems:1,maxItems:20,items:{type:'object',required:['latitude','longitude','atUtc'],properties:{latitude:{type:'number',minimum:-90,maximum:90},longitude:{type:'number',minimum:-180,maximum:180},atUtc:{type:'string',format:'date-time',pattern:'Z$'}}}}}}}}});
const rawChunk={type:'object',additionalProperties:false,required:['kind','sessionId','index','offset','byteCount','sha256','base64','encoding'],properties:{kind:{const:'chunk'},sessionId:{type:'string',format:'uuid'},index:{type:'integer',minimum:0,maximum:2047},offset:{type:'string',pattern:'^[0-9]{1,7}$'},byteCount:{type:'integer',minimum:1,maximum:2048},sha256:{type:'string',pattern:'^[0-9a-f]{64}$'},base64:{type:'string',maxLength:2732,pattern:'^[A-Za-z0-9+/]+={0,2}$'},encoding:{const:'jsonl-v1'}}};
const rawManifest={type:'object',additionalProperties:false,required:['kind','sessionId','chunks','totalBytes','sha256','endReason'],properties:{kind:{const:'manifest'},sessionId:{type:'string',format:'uuid'},chunks:{type:'integer',minimum:1,maximum:2048},totalBytes:{type:'string',pattern:'^[0-9]{1,7}$'},sha256:{type:'string',pattern:'^[0-9a-f]{64}$'},endReason:{type:'string',minLength:1,maxLength:64}}};
schema.allOf.push({if:{properties:{metric:{enum:['raw_ecg','raw_ppg','raw_accelerometer']},deleted:{const:false}},required:['metric']},then:{properties:{details:{oneOf:[rawChunk,rawManifest]}}}});
write('protocol/measurement.schema.json',schema); write('protocol/metrics.json',units);
const rawBytes=Buffer.from('{"atUtc":"2026-10-14T06:00:00Z","greenAdc":42,"status":0}\n');
write('tests/fixtures/raw-chunk.json',{kind:'chunk',sessionId:'11111111-2222-4333-8444-555555555555',index:0,offset:'0',byteCount:rawBytes.length,sha256:crypto.createHash('sha256').update(rawBytes).digest('hex'),base64:rawBytes.toString('base64'),encoding:'jsonl-v1'});
const sample = {schemaVersion:1,recordId:'synthetic-heart-1',revision:1,sourceDeviceId:'synthetic-watch',sourceProvider:'wear_health_services',metric:'heart_rate',startUtc:'2026-10-14T06:00:00.000Z',endUtc:'2026-10-14T06:00:00.000Z',value:72,unit:'bpm',quality:'valid',origin:'measured',timezoneId:'America/Chicago',sourceBootId:'synthetic-boot',sourceMonotonicNanos:'18446744073709551615',workoutId:null,algorithmVersion:null,timestampUncertaintyMs:1000,deleted:false,details:null};
write('tests/fixtures/measurement.json',sample);
write('tests/fixtures/framing.json',[{number:4660,attBytes:20,bodyHex:'616263',fragmentsHex:['01341200000100616263']},{number:65535,attBytes:8,bodyHex:'f09f9982',fragmentsHex:['01ffff00000400f0','01ffff010004009f','01ffff0200040099','01ffff0300040082']}]);
console.log(`Generated contract for ${Object.keys(units).length} metrics.`);
await import('./generate-control-contracts.mjs');
