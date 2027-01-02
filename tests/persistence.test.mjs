import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import { DatabaseSync } from 'node:sqlite';
// Execute the actual iPhone migration SQL. These tests never access an owner's database or HealthKit.
const source = fs.readFileSync('apps/ios/Annex/Persistence/MeasurementRepository.swift','utf8');
const migrations = [...source.matchAll(/try Self\.exec\(db,"""\s*([\s\S]*?)\s*"""\)/g)].map(x=>x[1]);
function database() { const db=new DatabaseSync(':memory:'); db.exec('PRAGMA foreign_keys=ON'); for(const migration of migrations) db.exec(migration); return db; }
function insert(db,id='r1',revision=1) { db.prepare('INSERT INTO measurement VALUES(?,?,?,?,?)').run('test-watch',id,revision,'{}',0); }
test('iPhone transactional migration and foreign keys',()=>{
  const db=database(); assert.equal(db.prepare('PRAGMA user_version').get().user_version,4);
  assert.throws(()=>db.prepare('INSERT INTO healthkit_export_job VALUES(?,?,?,?,?)').run('test-watch','absent',1,'pending',null)); db.close();
});
test('rollback before durable commit leaves no accepted data or receipt',()=>{
  const db=database(); db.exec('BEGIN IMMEDIATE'); insert(db); db.prepare('INSERT INTO ingestion_receipt VALUES(?,?,?,?)').run('test-watch','r1',1,'{}'); db.exec('ROLLBACK');
  assert.equal(db.prepare('SELECT count(*) n FROM measurement').get().n,0); assert.equal(db.prepare('SELECT count(*) n FROM ingestion_receipt').get().n,0); db.close();
});
test('durable receipts remain unique after ACK loss and retransmission',()=>{
  const db=database(); db.exec('BEGIN IMMEDIATE'); insert(db); db.prepare('INSERT INTO ingestion_receipt VALUES(?,?,?,?)').run('test-watch','r1',1,'{}'); db.exec('COMMIT');
  assert.throws(()=>db.prepare('INSERT INTO ingestion_receipt VALUES(?,?,?,?)').run('test-watch','r1',1,'{}'));
  assert.equal(db.prepare('SELECT count(*) n FROM ingestion_receipt').get().n,1); db.close();
});
test('owner deletion removes local jobs and retains receipt and suppression',()=>{
  const db=database(); insert(db); db.prepare('INSERT INTO ingestion_receipt VALUES(?,?,?,?)').run('test-watch','r1',1,'{}'); db.prepare('INSERT INTO healthkit_export_job VALUES(?,?,?,?,?)').run('test-watch','r1',1,'pending',null);
  const deletion=source.match(/try Self\.exec\(db,"(BEGIN IMMEDIATE; INSERT OR REPLACE INTO deletion_tombstone[^"\n]+)"\)/)[1]; db.exec(deletion);
  assert.equal(db.prepare('SELECT count(*) n FROM measurement').get().n,0); assert.equal(db.prepare('SELECT count(*) n FROM healthkit_export_job').get().n,0); assert.equal(db.prepare('SELECT count(*) n FROM ingestion_receipt').get().n,1); assert.equal(db.prepare('SELECT count(*) n FROM deletion_tombstone').get().n,1); db.close();
});
test('local deletion scrubs receipt health payloads instead of retaining a hidden health copy',()=>{
  const db=database(); insert(db); db.prepare('INSERT INTO ingestion_receipt VALUES(?,?,?,?)').run('test-watch','r1',1,'{"value":72,"metric":"heart_rate"}');
  const deletion=source.match(/try Self\.exec\(db,"(BEGIN IMMEDIATE; INSERT OR REPLACE INTO deletion_tombstone[^"\n]+)"\)/)[1]; db.exec(deletion);
  assert.equal(db.prepare('SELECT json FROM ingestion_receipt').get().json,'owner_deleted'); db.close();
});
test('save-success/receipt-crash jobs preserve the same revision during recovery',()=>{
  const db=database(); insert(db); db.prepare('INSERT INTO healthkit_export_job VALUES(?,?,?,?,?)').run('test-watch','r1',3,'saving',null);
  const recovery=source.match(/try Self\.exec\(db,"(UPDATE healthkit_export_job SET state='pending'[^"\n]+)"\)/)[1]; db.exec(recovery);
  const row=db.prepare('SELECT revision,state FROM healthkit_export_job').get(); assert.equal(row.revision,3); assert.equal(row.state,'pending'); db.close();
});
test('attempt UUIDs survive save-success/receipt-crash; old correction deletion cannot suppress current revision',()=>{
  const db=database(); insert(db); db.prepare('INSERT INTO healthkit_export_attempt VALUES(?,?,?,?)').run('old-uuid','test-watch','r1',1);
  const query=source.match(/try row\("(SELECT a\.device,a\.id FROM healthkit_export_attempt[^"\n]+)"/)[1];
  assert.equal(db.prepare(query).get('old-uuid').id,'r1');
  db.prepare('UPDATE measurement SET revision=2').run();
  assert.equal(db.prepare(query).get('old-uuid'),undefined);
  db.prepare('INSERT INTO healthkit_export_attempt VALUES(?,?,?,?)').run('new-uuid','test-watch','r1',2);
  assert.equal(db.prepare(query).get('new-uuid').id,'r1'); db.close();
});
test('selected HealthKit deletion intent survives local history removal and forbids automatic export',()=>{
  const db=database(); insert(db);
  db.prepare('INSERT INTO healthkit_deletion_request VALUES(?,?,?,?)').run('test-watch','r1','quantity-type','own-sync-id');
  db.prepare('INSERT INTO deletion_tombstone VALUES(?,?,?)').run('test-watch','r1','owner_selected_health_deletion');
  const deletion=source.match(/try Self\.exec\(db,"(BEGIN IMMEDIATE; INSERT OR REPLACE INTO deletion_tombstone[^"\n]+)"\)/)[1]; db.exec(deletion);
  assert.equal(db.prepare('SELECT count(*) n FROM healthkit_deletion_request').get().n,1);
  assert.equal(db.prepare('SELECT reason FROM deletion_tombstone').get().reason,'deleted_locally'); db.close();
});
test('route finish receipt window recovers to reconciliation instead of blindly resaving',()=>{
  const db=database(); insert(db); db.prepare('INSERT INTO healthkit_export_job VALUES(?,?,?,?,?)').run('test-watch','r1',1,'route_saving',null);
  const sql=source.match(/try Self\.exec\(db,"(UPDATE healthkit_export_job SET state='waiting_reconciliation'[^"\n]+)"\)/)[1]; db.exec(sql);
  assert.equal(db.prepare('SELECT state FROM healthkit_export_job').get().state,'waiting_reconciliation'); db.close();
});
test('unknown own HealthKit deletion observations remain available when a builder UUID arrives later',()=>{
  const db=database(); const sql=source.match(/try execute\("(INSERT OR IGNORE INTO healthkit_deleted_observation[^"\n]+)"/)[1];
  db.prepare(sql).run('route-uuid'); db.prepare(sql).run('route-uuid');
  assert.equal(db.prepare('SELECT count(*) n FROM healthkit_deleted_observation').get().n,1); db.close();
});
