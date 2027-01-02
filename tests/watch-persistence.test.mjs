import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import { DatabaseSync } from 'node:sqlite';
const dao=fs.readFileSync('apps/wear/app/src/main/kotlin/app/annex/wear/data/AnnexDatabase.kt','utf8');
function database(version=3) {
  const db=new DatabaseSync(':memory:'); db.exec('PRAGMA foreign_keys=ON');
  const schema=JSON.parse(fs.readFileSync(`apps/wear/app/schemas/app.annex.wear.data.AnnexDatabase/${version}.json`)).database;
  for(const entity of schema.entities) {
    db.exec(entity.createSql.replaceAll('${TABLE_NAME}',entity.tableName));
    for(const index of entity.indices ?? entity.indexes ?? []) db.exec(index.createSql.replaceAll('${TABLE_NAME}',entity.tableName));
  } return db;
}
function record(db,id,metric='heart_rate',state='pending',created=1) {
  db.prepare('INSERT INTO measurement VALUES(?,?,?,?,?,?)').run('watch',id,1,JSON.stringify({metric}),id,created);
  db.prepare('INSERT INTO outbox VALUES(?,?,?,?,?,?,?)').run('watch',id,1,state,null,0,0);
}
test('actual Room migrations retain pending outbox and add a recoverable workout journal',()=>{
  const db=database(1);
  db.prepare('INSERT INTO measurement VALUES(?,?,?,?,?,?)').run('watch','r1',1,'{}','dedup',1);
  db.prepare('INSERT INTO outbox VALUES(?,?,?,?,?)').run('watch','r1',1,'pending',null);
  db.prepare('INSERT INTO workout VALUES(?,?,?,?,?,?)').run('w1','walking','2026-10-14T06:00:00Z',null,'active',0);
  for(const sql of [...dao.matchAll(/db\.execSQL\("([^"\n]+)"\)/g)].map(m=>m[1])) db.exec(sql);
  const outbox=db.prepare('SELECT * FROM outbox').get(); assert.equal(outbox.state,'pending'); assert.equal(outbox.attempts,0);
  assert.equal(db.prepare('SELECT journal FROM workout').get().journal,null); db.close();
});
test('workout finalization rollback preserves recovery state and leaves no partial outbox',()=>{
  const db=database(); db.prepare('INSERT INTO workout VALUES(?,?,?,?,?,?,?)').run('w1','walking','2026-10-14T06:00:00Z',null,'active',0,'{"activeDurationSeconds":300}');
  db.exec('BEGIN IMMEDIATE'); record(db,'w1','workout'); db.prepare("UPDATE workout SET state='ended' WHERE id='w1'").run(); db.exec('ROLLBACK');
  assert.equal(db.prepare('SELECT state FROM workout').get().state,'active'); assert.equal(db.prepare('SELECT count(*) n FROM outbox').get().n,0); db.close();
});
test('raw backlog cannot displace baseline health in the next watch batch',()=>{
  const db=database(); record(db,'raw','raw_ppg','pending',1); record(db,'heart','heart_rate','pending',2);
  const sql=dao.match(/@Query\("(SELECT measurement\.\*[^"\n]+)"\)/)[1];
  assert.equal(db.prepare(sql).all({now:100})[0].recordId,'heart'); db.close();
});
test('raw retention prunes only acknowledged chunks and preserves pending data',()=>{
  const db=database(); record(db,'raw-pending','raw_ppg'); record(db,'raw-ack','raw_ppg','acknowledged'); record(db,'heart-ack','heart_rate','acknowledged');
  const sql=[...dao.matchAll(/@Query\("(DELETE FROM measurement[^"\n]+)"\)/g)].map(m=>m[1]).find(sql=>sql.includes('raw_ecg'));
  db.prepare(sql).run({before:100}); assert.deepEqual(db.prepare('SELECT recordId FROM measurement ORDER BY recordId').all().map(x=>x.recordId),['heart-ack','raw-pending']); db.close();
});
