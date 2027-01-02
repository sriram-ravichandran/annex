import fs from 'node:fs';
import assert from 'node:assert/strict';
const manifest=JSON.parse(fs.readFileSync('protocol/manifest.json'));
const kotlin=fs.readFileSync('apps/wear/app/src/main/kotlin/app/annex/wear/ble/BridgeService.kt','utf8');
const swift=fs.readFileSync('apps/ios/Annex/Bluetooth/TransportSession.swift','utf8');
for(const key of ['service','protocolInfo','clientToHost','hostToClient']) { assert.ok(kotlin.includes(manifest[key])); assert.ok(swift.includes(manifest[key])); }
const android=fs.readFileSync('apps/wear/app/src/main/AndroidManifest.xml','utf8');
assert.match(android,/android.permission.INTERNET" tools:node="remove"/);
assert.match(android,/android:allowBackup="false"/);
assert.ok(fs.existsSync('Cargo.lock'));
assert.ok(fs.existsSync('package-lock.json'));
assert.ok(fs.existsSync('apps/wear/gradle/wrapper/gradle-wrapper.jar'));
for(const version of [1,2,3]) assert.ok(fs.existsSync(`apps/wear/app/schemas/app.annex.wear.data.AnnexDatabase/${version}.json`));
assert.ok(fs.existsSync('protocol/control.schema.json'));
assert.ok(fs.existsSync('tests/fixtures/raw-chunk.json'));
const ledger=JSON.parse(fs.readFileSync('docs/capabilities.json'));
const units=JSON.parse(fs.readFileSync('protocol/metrics.json'));
for(const key of Object.keys(units)) assert.ok(ledger.features.some(f=>f.featureId===key),`Missing capability ${key}`);
for(const f of ledger.features) { assert.ok(typeof f.verifiedWorking==='boolean'); if(f.verifiedWorking) assert.ok(f.evidenceFile && f.testedAt); }
assert.deepEqual(JSON.parse(fs.readFileSync('apps/ios/Annex/Resources/capabilities.json')),ledger);
console.log('UUIDs, offline manifest, lockfiles, Room schema and capability coverage verified.');
