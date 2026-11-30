/**
 * Sync cursors for delta pulls.
 *
 * Every pashu-health row gets an `updated_at` timestamp that is refreshed on
 * each write. GET endpoints accept `?since=<ms>` so a device that already has
 * the data only downloads what changed since its last successful pull.
 *
 * Existing rows are backfilled from created_at so the first delta pull after
 * this migration still returns everything (the app's cursor starts at 0).
 */
export default {
  version: 17,
  name: '016_sync_cursors',
  async up(db) {
    await db.batch(
      [
        'ALTER TABLE pashu_animals ADD COLUMN updated_at INTEGER NOT NULL DEFAULT 0',
        'ALTER TABLE pashu_vaccinations ADD COLUMN updated_at INTEGER NOT NULL DEFAULT 0',
        'ALTER TABLE pashu_symptom_reports ADD COLUMN updated_at INTEGER NOT NULL DEFAULT 0',
        'ALTER TABLE pashu_alerts ADD COLUMN updated_at INTEGER NOT NULL DEFAULT 0',
        'UPDATE pashu_animals SET updated_at = created_at WHERE updated_at = 0',
        'UPDATE pashu_vaccinations SET updated_at = date_given WHERE updated_at = 0',
        'UPDATE pashu_symptom_reports SET updated_at = created_at WHERE updated_at = 0',
        'UPDATE pashu_alerts SET updated_at = created_at WHERE updated_at = 0',
        'CREATE INDEX IF NOT EXISTS idx_animals_updated ON pashu_animals(updated_at)',
        'CREATE INDEX IF NOT EXISTS idx_vaccinations_updated ON pashu_vaccinations(updated_at)',
        'CREATE INDEX IF NOT EXISTS idx_reports_updated ON pashu_symptom_reports(updated_at)',
        'CREATE INDEX IF NOT EXISTS idx_alerts_updated ON pashu_alerts(updated_at)',
      ],
      'write',
    );
  },
};
