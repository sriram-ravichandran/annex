import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import Ajv from 'ajv';
import addFormats from 'ajv-formats';
const ajv=new Ajv({allErrors:true,strict:false}); addFormats(ajv);
const validate=ajv.compile(JSON.parse(fs.readFileSync('protocol/control.schema.json')));
test('settings control rejects undefined features, out-of-budget writes and arbitrary keys',()=>{
  const message={type:'SETTINGS_PATCH',payload:{requestId:'request-1',retentionDays:30,budgetMiB:100,quietEnabled:true,enabledMetrics:['steps']}};
  assert.ok(validate(message));
  for(const patch of [{budgetMiB:10000},{retentionDays:0},{enabledMetrics:['imaginary_metric']},{secret:'never a settings field'}]) assert.equal(validate({...message,payload:{...message.payload,...patch}}),false);
  assert.ok(validate({type:'SETTINGS_PATCH',payload:{requestId:'request-1',status:'applied'}}));
});
test('reverse summaries preserve exact units and do not accept unrelated health data',()=>{
  const message={type:'PROFILE_SUMMARY',payload:{kind:'apple_health_summary',createdAtUtc:'2026-10-14T06:00:00Z',values:[{metric:'weight',value:75,unit:'kg',observedAtUtc:'2026-10-13T06:00:00Z',providerLabel:'Synthetic test source'}]}};
  assert.ok(validate(message));
  assert.equal(validate({...message,payload:{...message.payload,values:[{...message.payload.values[0],unit:'mL'}]}}),false);
  assert.ok(validate({type:'PROFILE_SUMMARY',payload:{kind:'revoke_health_summary'}}));
});
test('BIA profile never fills absent height, weight, age or sex with defaults',()=>{
  const payload={kind:'bia_profile',profileId:'profile-1',observedAtUtc:'2026-10-14T06:00:00Z',heightCm:175,weightKg:75,age:35,sexCode:1};
  assert.ok(validate({type:'PROFILE_SUMMARY',payload}));
  for(const key of ['heightCm','weightKg','age','sexCode']) { const incomplete={...payload}; delete incomplete[key]; assert.equal(validate({type:'PROFILE_SUMMARY',payload:incomplete}),false); }
});
test('pairing accepts an optional boolean for accessory services and keeps existing peers compatible',()=>{
  const ready=payload=>validate({type:'SESSION_READY',payload});
  assert.ok(ready({deviceId:'phone'}));
  for(const value of [true,false]) assert.ok(ready({deviceId:'phone',accessoryServices:value}));
  for(const value of ['true',1,null]) assert.equal(ready({deviceId:'phone',accessoryServices:value}),false);
});
test('watch service evidence is optional, bounded and carries no private payload',()=>{
  const payload={deviceId:'watch',model:'test',osBuild:'test',features:[]};
  const message={type:'CAPABILITIES',payload};
  assert.ok(validate(message));
  const accessory={notifications:'subscribed',music:'received',alertsEnabled:true};
  payload.accessory=accessory;
  assert.ok(validate(message));
  for (const bad of [{notifications:'unknown'},{music:true},{alertsEnabled:'false'},{title:'no titles'},{body:'no contents'}]) {
    payload.accessory={...accessory,...bad};
    assert.equal(validate(message),false);
  }
});
