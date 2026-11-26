import { DatabaseSync } from "node:sqlite";

/**
 * Minimal Cloudflare D1-compatible adapter backed by Node's built-in node:sqlite
 * so Worker handlers run against real SQLite SQL semantics in local TDD tests.
 */
export function createSqliteD1Adapter(schemaSql) {
  const db = new DatabaseSync(":memory:");
  db.exec("PRAGMA foreign_keys = ON;");
  if (schemaSql) {
    db.exec(schemaSql);
  }

  function makeStatement(sql, params = []) {
    return {
      bind(...boundParams) {
        return makeStatement(sql, boundParams);
      },
      async first(colName) {
        const stmt = db.prepare(sql);
        const row = stmt.get(...params) ?? null;
        if (row && colName) {
          return row[colName] ?? null;
        }
        return row;
      },
      async all() {
        const stmt = db.prepare(sql);
        const results = stmt.all(...params);
        return { results, success: true, meta: {} };
      },
      async run() {
        const stmt = db.prepare(sql);
        const info = stmt.run(...params);
        return {
          success: true,
          meta: {
            last_row_id: Number(info.lastInsertRowid ?? 0),
            changes: Number(info.changes ?? 0)
          }
        };
      }
    };
  }

  return {
    prepare(sql) {
      return makeStatement(sql);
    },
    async batch(statements) {
      db.exec("BEGIN");
      try {
        const out = [];
        for (const stmt of statements) {
          out.push(await stmt.run());
        }
        db.exec("COMMIT");
        return out;
      } catch (err) {
        db.exec("ROLLBACK");
        throw err;
      }
    },
    close() {
      db.close();
    }
  };
}
