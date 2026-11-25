import { DatabaseSync } from 'node:sqlite';
import { readFileSync } from 'node:fs';
export function database() {
  const db = new DatabaseSync(':memory:'); db.exec('PRAGMA foreign_keys=ON');
  for (const name of ['0001_phase0.sql', '0002_production.sql']) db.exec(readFileSync(new URL('../migrations/' + name, import.meta.url), 'utf8'));
  const prepare = sql => {
    let params = [];
    const query = { bind(...p) { params = p; return query; }, async first() { return db.prepare(sql).get(...params) || null; }, async all() { return { results: db.prepare(sql).all(...params) }; }, async run() { return { meta: db.prepare(sql).run(...params) }; } };
    return query;
  };
  return { prepare, async batch(statements) { db.exec('BEGIN'); try { const result = []; for (const s of statements) result.push(await s.run()); db.exec('COMMIT'); return result; } catch (e) { db.exec('ROLLBACK'); throw e; } } };
}
