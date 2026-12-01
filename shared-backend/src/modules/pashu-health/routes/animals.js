import { randomUUID } from 'node:crypto';
import { Router } from 'express';
import { db } from '../../../db/client.js';
import { requireRole, verifySession } from '../../../core/middleware/verifySession.js';

const router = Router();

function str(value) {
  if (value === undefined || value === null) return null;
  const text = String(value).trim();
  if (text === '' || text.toLowerCase() === 'null' || text.toLowerCase() === 'undefined') {
    return null;
  }
  return text;
}

function num(value, fallback = null) {
  if (value === undefined || value === null || value === '') return fallback;
  const parsed = Number(value);
  return Number.isFinite(parsed) ? parsed : fallback;
}

function isUniqueViolation(error) {
  return /UNIQUE constraint failed/i.test(error?.message ?? '');
}

/** POST /api/v1/pashu-health/animals — create or upsert by id. */
router.post('/', verifySession, requireRole('farmer', 'vet'), async (req, res) => {
  const body = req.body ?? {};
  const id = str(body.id) ?? randomUUID();
  const bodyOwnerId = str(body.ownerFarmerId) ?? str(body.owner_farmer_id);
  const ownerFarmerId = req.role === 'vet' ? bodyOwnerId : req.userId;
  const species = str(body.species);
  const name = str(body.name);
  const qrCodeId = str(body.qrCodeId) ?? str(body.qr_code_id);
  const createdAt = num(body.createdAt ?? body.created_at, Date.now());

  if (!ownerFarmerId || !species || !name || !qrCodeId) {
    return res.status(400).json({
      error: 'invalid_body',
      message: 'Fields "ownerFarmerId", "species", "name", and "qrCodeId" are required.',
    });
  }

  if (!ownerFarmerId) {
    return res.status(400).json({
      error: 'invalid_body',
      message: 'A vet session must provide "ownerFarmerId".',
    });
  }

  try {
    const existing = await db.execute({
      sql: 'SELECT owner_farmer_id FROM pashu_animals WHERE id = ?',
      args: [id],
    });
    if (
      existing.rows.length > 0 &&
      req.role !== 'vet' &&
      existing.rows[0].owner_farmer_id !== req.userId
    ) {
      return res.status(403).json({
        error: 'forbidden_animal',
        message: 'This animal belongs to another farmer.',
      });
    }
    const now = Date.now();
    await db.execute({
      sql: `INSERT INTO pashu_animals (id, owner_farmer_id, species, name, qr_code_id, created_at, updated_at)
        VALUES (?, ?, ?, ?, ?, ?, ?)
        ON CONFLICT(id) DO UPDATE SET
          owner_farmer_id = excluded.owner_farmer_id,
          species = excluded.species,
          name = excluded.name,
          qr_code_id = excluded.qr_code_id,
          created_at = excluded.created_at,
          updated_at = excluded.updated_at`,
      args: [id, ownerFarmerId, species, name, qrCodeId, createdAt, now],
    });
    const created = await db.execute({
      sql: 'SELECT * FROM pashu_animals WHERE id = ?',
      args: [id],
    });
    return res.status(200).json({ success: true, animal: created.rows[0] });
  } catch (error) {
    if (isUniqueViolation(error)) {
      return res.status(409).json({
        error: 'qr_code_taken',
        message: 'An animal with this qrCodeId already exists.',
      });
    }
    console.error('[pashu-health/animals] save failed:', error);
    return res.status(500).json({ error: 'save_failed', message: 'Could not save the animal.' });
  }
});

/** GET /api/v1/pashu-health/animals — farmers see own, vets see all.
 *  Optional `?since=<ms>` returns only rows written after that timestamp. */
router.get('/', verifySession, requireRole('farmer', 'vet'), async (req, res) => {
  try {
    const since = num(req.query.since, 0);
    const serverTime = Date.now();
    let result;
    if (req.role === 'vet') {
      result = since > 0
        ? await db.execute({
          sql: 'SELECT * FROM pashu_animals WHERE updated_at > ? ORDER BY created_at DESC',
          args: [since],
        })
        : await db.execute('SELECT * FROM pashu_animals ORDER BY created_at DESC');
    } else {
      result = since > 0
        ? await db.execute({
          sql: 'SELECT * FROM pashu_animals WHERE owner_farmer_id = ? AND updated_at > ? ORDER BY created_at DESC',
          args: [req.userId, since],
        })
        : await db.execute({
          sql: 'SELECT * FROM pashu_animals WHERE owner_farmer_id = ? ORDER BY created_at DESC',
          args: [req.userId],
        });
    }
    return res.status(200).json({ animals: result.rows, serverTime });
  } catch (error) {
    console.error('[pashu-health/animals] list failed:', error);
    return res.status(500).json({ error: 'list_failed', message: 'Could not list animals.' });
  }
});

/** GET /api/v1/pashu-health/animals/:id */
router.get('/:id', verifySession, requireRole('farmer', 'vet'), async (req, res) => {
  try {
    const result = await db.execute({
      sql: 'SELECT * FROM pashu_animals WHERE id = ?',
      args: [req.params.id],
    });
    const row = result.rows[0];
    if (
      !row ||
      (req.role !== 'vet' && row.owner_farmer_id !== req.userId)
    ) {
      return res.status(404).json({ error: 'not_found', message: 'Animal not found.' });
    }
    return res.status(200).json({ animal: row });
  } catch (error) {
    console.error('[pashu-health/animals] get failed:', error);
    return res.status(500).json({ error: 'get_failed', message: 'Could not load the animal.' });
  }
});

/** PUT /api/v1/pashu-health/animals/:id */
router.put('/:id', verifySession, requireRole('farmer', 'vet'), async (req, res) => {
  const body = req.body ?? {};
  const id = req.params.id;
  const bodyOwnerId = str(body.ownerFarmerId) ?? str(body.owner_farmer_id);
  const ownerFarmerId = req.role === 'vet' ? bodyOwnerId : req.userId;
  const species = str(body.species);
  const name = str(body.name);
  const qrCodeId = str(body.qrCodeId) ?? str(body.qr_code_id);
  const createdAt = num(body.createdAt ?? body.created_at);

  if (!ownerFarmerId || !species || !name || !qrCodeId) {
    return res.status(400).json({
      error: 'invalid_body',
      message: 'Fields "ownerFarmerId", "species", "name", and "qrCodeId" are required.',
    });
  }

  try {
    const existing = await db.execute({
      sql: 'SELECT id, owner_farmer_id FROM pashu_animals WHERE id = ?',
      args: [id],
    });
    if (
      existing.rows.length === 0 ||
      (req.role !== 'vet' && existing.rows[0].owner_farmer_id !== req.userId)
    ) {
      return res.status(404).json({ error: 'not_found', message: 'Animal not found.' });
    }

    await db.execute({
      sql: `UPDATE pashu_animals SET
          owner_farmer_id = ?, species = ?, name = ?, qr_code_id = ?,
          created_at = COALESCE(?, created_at),
          updated_at = ?
        WHERE id = ?`,
      args: [ownerFarmerId, species, name, qrCodeId, createdAt, Date.now(), id],
    });
    const updated = await db.execute({
      sql: 'SELECT * FROM pashu_animals WHERE id = ?',
      args: [id],
    });
    return res.status(200).json({ success: true, animal: updated.rows[0] });
  } catch (error) {
    if (isUniqueViolation(error)) {
      return res.status(409).json({
        error: 'qr_code_taken',
        message: 'An animal with this qrCodeId already exists.',
      });
    }
    console.error('[pashu-health/animals] update failed:', error);
    return res.status(500).json({ error: 'update_failed', message: 'Could not update the animal.' });
  }
});

/**
 * DELETE /api/v1/pashu-health/animals/:id
 *
 * Vaccinations and symptom reports reference the animal with a plain foreign
 * key (no ON DELETE CASCADE), and reports are referenced by visit
 * verifications, government alerts and AI tables. Deleting the animal row on
 * its own therefore fails with a constraint error as soon as the animal has any
 * history, which left the app's queued delete retrying forever. Remove the
 * whole dependency tree in one write transaction so the delete is atomic and
 * the same id can never be re-pulled afterwards.
 */
router.delete('/:id', verifySession, requireRole('farmer'), async (req, res) => {
  const id = req.params.id;
  try {
    const owned = await db.execute({
      sql: 'SELECT id FROM pashu_animals WHERE id = ? AND owner_farmer_id = ?',
      args: [id, req.userId],
    });
    if (owned.rows.length === 0) {
      return res.status(404).json({ error: 'not_found', message: 'Animal not found.' });
    }

    const reportIds = 'SELECT id FROM pashu_symptom_reports WHERE animal_id = ?';
    await db.batch(
      [
        { sql: `DELETE FROM pashu_gov_alerts WHERE report_id IN (${reportIds})`, args: [id] },
        {
          sql: `DELETE FROM pashu_visit_verifications WHERE report_id IN (${reportIds})`,
          args: [id],
        },
        { sql: `DELETE FROM pashu_ai_responses WHERE report_id IN (${reportIds})`, args: [id] },
        { sql: `DELETE FROM pashu_ai_conversations WHERE report_id IN (${reportIds})`, args: [id] },
        { sql: 'DELETE FROM pashu_symptom_reports WHERE animal_id = ?', args: [id] },
        { sql: 'DELETE FROM pashu_vaccinations WHERE animal_id = ?', args: [id] },
        {
          sql: 'DELETE FROM pashu_animals WHERE id = ? AND owner_farmer_id = ?',
          args: [id, req.userId],
        },
      ],
      'write',
    );
    return res.status(200).json({ success: true });
  } catch (error) {
    console.error('[pashu-health/animals] delete failed:', error);
    return res.status(500).json({ error: 'delete_failed', message: 'Could not delete the animal.' });
  }
});

export default router;
