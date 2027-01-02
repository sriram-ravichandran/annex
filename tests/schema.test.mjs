import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import Ajv from 'ajv';
import addFormats from 'ajv-formats';
import crypto from 'node:crypto';
const ajv = new Ajv({allErrors:true,strict:false}); addFormats(ajv);
const schema = JSON.parse(fs.readFileSync('protocol/measurement.schema.json'));
const validate = ajv.compile(schema);
const fixture = JSON.parse(fs.readFileSync('tests/fixtures/measurement.json'));
test('shared synthetic fixture and string counter above 2^53',()=>{
  assert.equal(validate(fixture),true,JSON.stringify(validate.errors));
  assert.equal(BigInt(fixture.sourceMonotonicNanos),18446744073709551615n);
  assert.equal(validate({...fixture,sourceMonotonicNanos:null}),true);
  const noSourceMonotonic={...fixture}; delete noSourceMonotonic.sourceMonotonicNanos; assert.equal(validate(noSourceMonotonic),true);
});
test('unknown schemas, units, non-string counters and unexpected fields fail',()=>{
  for (const patch of [{schemaVersion:2},{revision:0},{metric:'invented_metric'},{unit:'%'},{sourceMonotonicNanos:123456789},{sourceMonotonicNanos:'-1'},{startUtc:'yesterday'},{extra:'not allowed'},{origin:'guessed'},{sourceDeviceId:''}]) assert.equal(validate({...fixture,...patch}),false,JSON.stringify(patch));
});
test('every registered metric has exactly one unit in the schema',()=>{
  const registry = JSON.parse(fs.readFileSync('protocol/metrics.json'));
  for(const [metric,unit] of Object.entries(registry)) {
    const base=unit==='structured'?{...fixture,value:null,details:metric==='route'?{points:[{latitude:0,longitude:0,atUtc:fixture.endUtc}]}:metric.startsWith('raw_')?JSON.parse(fs.readFileSync('tests/fixtures/raw-chunk.json')):{},workoutId:metric==='route'?'synthetic-workout':null}:fixture;
    assert.equal(validate({...base,metric,unit}),true,metric);
    assert.equal(validate({...fixture,metric,unit:unit==='m'?'bpm':'m'}),false,metric);
  }
});
test('raw chunk contract bounds base64, offsets and SHA-256 identities',()=>{
  const details=JSON.parse(fs.readFileSync('tests/fixtures/raw-chunk.json'));
  const r={...fixture,metric:'raw_ppg',unit:'structured',value:null,details};
  assert.equal(validate(r),true,JSON.stringify(validate.errors));
  assert.equal(crypto.createHash('sha256').update(Buffer.from(details.base64,'base64')).digest('hex'),details.sha256);
  for(const patch of [{byteCount:2049},{index:2048},{offset:123},{sha256:'short'},{base64:'a'.repeat(2733)},{sessionId:'not-a-session'},{encoding:'unbounded-array'}]) assert.equal(validate({...r,details:{...details,...patch}}),false);
});
test('derived measurements require a named algorithm',()=>{
  assert.equal(validate({...fixture,origin:'derived'}),false);
  assert.equal(validate({...fixture,origin:'derived',algorithmVersion:'synthetic-algorithm-v1'}),true);
});
test('Unicode and abnormal finite readings are represented without fabricated normalization',()=>{
  assert.equal(validate({...fixture,recordId:'synthetic-🙂',value:250}),true);
});
test('Noise fixture is the selected protocol with separate directional transport messages',()=>{
  const v=JSON.parse(fs.readFileSync('tests/fixtures/noise-nnpsk0.json'));
  assert.equal(v.protocol_name,'Noise_NNpsk0_25519_AESGCM_SHA256');
  assert.equal(Buffer.from(v.init_psks[0],'hex').length,32); assert.ok(v.messages.length>=4);
});
test('structured route bounds and invalid contacts are rejected',()=>{
  const route={...fixture,metric:'route',unit:'structured',value:null,workoutId:'test-workout',details:{points:[{latitude:41,longitude:-87,atUtc:fixture.endUtc}]}};
  assert.equal(validate(route),true);
  assert.equal(validate({...route,details:{points:[{latitude:100,longitude:0,atUtc:fixture.endUtc}]}}),false);
  assert.equal(validate({...fixture,quality:'invalid_contact'}),false);
  assert.equal(validate({...fixture,value:null}),false);
});
